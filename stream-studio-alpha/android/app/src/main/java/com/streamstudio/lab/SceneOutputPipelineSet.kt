package com.streamstudio.lab

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.Debug
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.sources.video.NoVideoSource
import com.pedro.library.base.StreamBase
import com.pedro.library.rtmp.RtmpStream
import com.pedro.library.util.FpsListener
import com.pedro.library.util.streamclient.RtmpStreamClient
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

internal data class ScenePipelineVideoInput(
    val sourceId: String,
    val displayName: String,
    val streamUrl: String,
    val layout: SceneCanvasLayerLayout
)

/**
 * Owns one independent GL compositor and encoder for each requested canvas.
 *
 * RTSP inputs are decoded separately per canvas because RootEncoder 2.8.2
 * owns one EGL composition per StreamBase and does not expose a safe shared
 * SurfaceTexture path across independent encoders. PCM is shared: one mix is
 * fanned out to one AudioSource callback per encoder.
 */
@UnstableApi
internal class SceneOutputPipelineSet(
    context: Context,
    private val groups: List<SceneOutputGroup>,
    private val videosByProfile: Map<SceneCanvasProfile, List<ScenePipelineVideoInput>>,
    private val audioBus: PcmMixAudioBus,
    private val onStatus: (String) -> Unit
) : Closeable {

    private class InputMetrics(val createdAtElapsedMs: Long) {
        val droppedFrames = AtomicLong(0L)
        val droppedFramesSinceSnapshot = AtomicLong(0L)
        val processingOffsetTotalUs = AtomicLong(0L)
        val processingOffsetFrameCount = AtomicLong(0L)
        val codecErrors = AtomicInteger(0)

        @Volatile var decoderName: String? = null
        @Volatile var decoderInitMs: Long? = null
        @Volatile var firstFrameMs: Long? = null
        @Volatile var width: Int = 0
        @Volatile var height: Int = 0
        @Volatile var lastPlayerError: String? = null

        fun snapshot(displayName: String): SceneInputPerformanceSample {
            val count = processingOffsetFrameCount.get()
            val averageOffset = if (count > 0L) {
                processingOffsetTotalUs.get().toDouble() / count.toDouble() / 1_000.0
            } else {
                null
            }
            return SceneInputPerformanceSample(
                displayName = displayName,
                decoderName = decoderName,
                width = width,
                height = height,
                droppedFrames = droppedFrames.get(),
                droppedFramesLastWindow = droppedFramesSinceSnapshot.getAndSet(0L),
                decoderInitMs = decoderInitMs,
                firstFrameMs = firstFrameMs,
                averageProcessingOffsetMs = averageOffset,
                codecErrors = codecErrors.get(),
                lastPlayerError = lastPlayerError
            )
        }
    }

    private class Runtime(
        val group: SceneOutputGroup,
        val profile: RtmpVideoProfile,
        val stream: StreamBase,
        val audioSource: PcmFanOutAudioSource,
        val rtmpStream: RtmpStream?,
        val multiDestinationAdapter: RootEncoderMultiDestinationAdapter?
    ) {
        val videoPlayers = mutableListOf<ExoPlayer>()
        val surfaceFilters = mutableListOf<SceneSurfaceLayer>()
        val surfaceFiltersBySource = mutableMapOf<String, SceneSurfaceLayer>()
        val cropTransformationsBySource = mutableMapOf<String, SceneCanvasCropTransformation>()
        val layoutsBySource = mutableMapOf<String, SceneCanvasLayerLayout>()
        val inputMetricsBySource = ConcurrentHashMap<String, InputMetrics>()
        val outputBitratesByDestination = ConcurrentHashMap<String, Long>()
        @Volatile var lastOutputBitrateKbps: Long? = null
        @Volatile var actualOutputFps: Int? = null
        @Volatile var outputFpsUpdatedAtElapsedMs: Long? = null
        var streamClient: RtmpStreamClient? = null
        var retryAttempts = 0
        var isLive = false
        var isConnecting = false
        var isFailed = false
        var isClosing = false
        var isStarted = false
    }

    private val appContext = context.applicationContext
    private val processCpuLock = Any()
    private var previousProcessCpuMs: Long? = null
    private var previousProcessElapsedMs: Long? = null

    private companion object {
        const val OUTPUT_FPS_STALE_AFTER_MS = 5_000L
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val runtimes = linkedMapOf<SceneCanvasProfile, Runtime>()

    @Volatile
    private var closed = false

    val previewProfile: SceneCanvasProfile
        get() = groups.first().profile

    val previewStream: StreamBase?
        get() = runtimes[previewProfile]?.stream
            ?: runtimes.values.firstOrNull()?.stream

    val allFailed: Boolean
        get() = runtimes.isNotEmpty() && runtimes.values.all { runtime ->
            runtime.isFailed || runtime.isClosing ||
                (runtime.multiDestinationAdapter?.snapshot()?.none { status ->
                    status.state == DestinationState.CONNECTING ||
                        status.state == DestinationState.LIVE ||
                        status.state == DestinationState.RETRYING
                } == true && runtime.isStarted)
        }

    val hasHealthyOutput: Boolean
        get() = runtimes.values.any { runtime ->
            if (runtime.isFailed || runtime.isClosing || !runtime.isStarted) {
                false
            } else {
                runtime.multiDestinationAdapter?.snapshot()?.any { status ->
                    status.state == DestinationState.CONNECTING ||
                        status.state == DestinationState.LIVE ||
                        status.state == DestinationState.RETRYING
                } ?: (runtime.isConnecting || runtime.isLive)
            }
        }

    init {
        require(groups.isNotEmpty() && groups.size <= SceneOutputRoutingPolicy.MAX_CANVAS_OUTPUTS) {
            "The output pipeline set requires one or two canvas groups."
        }
        require(groups.map { it.profile }.distinct().size == groups.size) {
            "A canvas can only have one independent output group."
        }
        require(groups.all { videosByProfile[it.profile].orEmpty().isNotEmpty() }) {
            "Every output canvas must have at least one video source."
        }
    }

    /**
     * Prepares every canvas at one coordinated resource tier. If the device
     * cannot prepare both encoders at that tier, all partial resources are
     * released before trying the next, lower tier.
     */
    fun prepare() {
        check(!closed) { "Output pipelines are closed." }
        check(runtimes.isEmpty()) { "Output pipelines have already been prepared." }

        val tierCount = groups.minOf { RtmpVideoProfilePolicy.candidates(it.profile).size }
        var lastFailure: Throwable? = null

        for (tier in 0 until tierCount) {
            val prepared = mutableListOf<Runtime>()
            try {
                groups.forEach { group ->
                    val profile = RtmpVideoProfilePolicy.candidates(group.profile)[tier]
                    prepared += createRuntime(group, profile)
                }
                prepared.forEach { runtime ->
                    runtimes[runtime.group.profile] = runtime
                }
                prepared.forEach(::addVideoInputs)
                publishAggregateStatus()
                return
            } catch (error: Throwable) {
                lastFailure = error
                prepared.asReversed().forEach(::releaseRuntime)
                runtimes.clear()
            }
        }

        throw IllegalStateException(
            "No compatible encoder tier could prepare all requested canvases.",
            lastFailure
        )
    }

    /** Starts each canvas independently; an asynchronous destination failure does not stop its sibling. */
    fun start() {
        check(!closed && runtimes.isNotEmpty()) { "Output pipelines must be prepared before starting." }

        runtimes.values.forEach { runtime ->
            runtime.isStarted = true
            runtime.isConnecting = true
            try {
                val adapter = runtime.multiDestinationAdapter
                if (adapter != null) {
                    runtime.group.destinations.forEach { destination ->
                        runCatching { adapter.startDestination(destination.id) }
                    }
                    val active = adapter.snapshot().any { status ->
                        status.state == DestinationState.CONNECTING ||
                            status.state == DestinationState.LIVE ||
                            status.state == DestinationState.RETRYING
                    }
                    if (!active) {
                        failRuntime(runtime, "No se pudo iniciar ningún destino de ${runtime.group.profile.label}.")
                    }
                } else {
                    val endpoint = runtime.group.destinations.single().endpoint
                    runtime.rtmpStream?.startStream(endpoint)
                        ?: throw IllegalStateException("RTMP output is unavailable.")
                }
            } catch (_: Exception) {
                failRuntime(runtime, "No se pudo iniciar el lienzo ${runtime.group.profile.label}.")
            }
        }

        publishAggregateStatus()
        check(hasHealthyOutput) { "No output canvas could be started." }
    }

    private fun sampleProcessCpuPercent(): Double? = synchronized(processCpuLock) {
        val elapsedNow = SystemClock.elapsedRealtime()
        val cpuNow = Process.getElapsedCpuTime()
        val elapsedBefore = previousProcessElapsedMs
        val cpuBefore = previousProcessCpuMs
        previousProcessElapsedMs = elapsedNow
        previousProcessCpuMs = cpuNow

        if (elapsedBefore == null || cpuBefore == null) return@synchronized null
        val elapsedDelta = elapsedNow - elapsedBefore
        val cpuDelta = cpuNow - cpuBefore
        if (elapsedDelta <= 0L || cpuDelta < 0L) return@synchronized null

        val processorCount = java.lang.Runtime.getRuntime().availableProcessors()
        SceneProcessCpuPolicy.percent(cpuDelta, elapsedDelta, processorCount)
    }

    fun diagnosticsSnapshot(): String {
        val activityManager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memoryInfo = ActivityManager.MemoryInfo()
        val deviceMemory = activityManager?.let {
            runCatching {
                it.getMemoryInfo(memoryInfo)
                memoryInfo
            }.getOrNull()
        }
        val thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                appContext.getSystemService(PowerManager::class.java)?.currentThermalStatus
            }.getOrNull()
        } else {
            null
        }

        val canvasSamples = runtimes.values.map { runtime ->
            val bitrateSamples = runtime.outputBitratesByDestination.values.toList()
            val currentBitrate = if (runtime.multiDestinationAdapter != null) {
                bitrateSamples.takeIf { it.isNotEmpty() }?.average()?.toLong()
            } else {
                runtime.lastOutputBitrateKbps
            }
            val inputs = videosByProfile[runtime.group.profile].orEmpty().map { input ->
                runtime.inputMetricsBySource[input.sourceId]?.snapshot(input.displayName)
                    ?: SceneInputPerformanceSample(
                        displayName = input.displayName,
                        decoderName = null,
                        width = 0,
                        height = 0,
                        droppedFrames = 0L,
                        droppedFramesLastWindow = 0L,
                        decoderInitMs = null,
                        firstFrameMs = null,
                        averageProcessingOffsetMs = null,
                        codecErrors = 0,
                        lastPlayerError = null
                    )
            }
            SceneCanvasPerformanceSample(
                label = runtime.group.profile.label,
                width = runtime.profile.width,
                height = runtime.profile.height,
                targetFps = runtime.profile.fps,
                targetBitrateKbps = runtime.profile.videoBitrate / 1_000,
                currentOutputBitrateKbps = currentBitrate,
                rtspPlayerCount = runtime.videoPlayers.size,
                inputs = inputs,
                actualOutputFps = runtime.actualOutputFps?.takeIf {
                    val updatedAt = runtime.outputFpsUpdatedAtElapsedMs ?: return@takeIf false
                    SystemClock.elapsedRealtime() - updatedAt <= OUTPUT_FPS_STALE_AFTER_MS
                }
            )
        }
        return ScenePipelineDiagnosticsFormatter.format(
            SceneDevicePerformanceSample(
                availableMemoryMb = deviceMemory?.availMem?.div(1024L * 1024L),
                lowMemory = deviceMemory?.lowMemory,
                thermalStatus = thermalStatus,
                appPssMb = runCatching { (Debug.getPss() / 1024L).coerceAtLeast(0L) }.getOrNull(),
                appCpuPercent = sampleProcessCpuPercent()
            ),
            canvasSamples
        )
    }

    fun updateLayer(
        sourceId: String,
        layout: SceneLayerLayout,
        profile: SceneCanvasProfile? = null
    ) {
        val targets = if (profile == null) runtimes.values.toList()
        else listOfNotNull(runtimes[profile])

        targets.forEach { runtime ->
            val current = runtime.layoutsBySource[sourceId] ?: return@forEach
            val updated = SceneCanvasCompositionPolicy.clamp(
                SceneCanvasComposition(
                    runtime.group.profile,
                    listOf(
                        current.copy(
                            x = layout.x,
                            y = layout.y,
                            width = layout.width,
                            visible = layout.visible,
                            opacity = layout.opacity,
                            rotationDegrees = layout.rotationDegrees,
                            crop = layout.crop
                        )
                    )
                )
            ).layers.single()
            updateCanvasLayer(runtime, updated)
        }
    }

    fun updateCanvasLayer(profile: SceneCanvasProfile, layout: SceneCanvasLayerLayout) {
        val runtime = runtimes[profile] ?: return
        val existing = runtime.layoutsBySource[layout.sourceId] ?: return
        val updated = SceneCanvasCompositionPolicy.clamp(
            SceneCanvasComposition(profile, listOf(existing.copy(
                x = layout.x,
                y = layout.y,
                width = layout.width,
                height = layout.height,
                z = layout.z,
                locked = layout.locked,
                visible = layout.visible,
                opacity = layout.opacity,
                rotationDegrees = layout.rotationDegrees,
                crop = layout.crop
            )))
        ).layers.single()
        updateCanvasLayer(runtime, updated)
    }

    private fun updateCanvasLayer(runtime: Runtime, layout: SceneCanvasLayerLayout) {
        runtime.layoutsBySource[layout.sourceId] = layout
        val filter = runtime.surfaceFiltersBySource[layout.sourceId] ?: return
        filter.setScale(layout.width * 100f, layout.height * 100f)
        filter.setPosition(layout.x * 100f, layout.y * 100f)
        filter.setRotation(layout.rotationDegrees)
        filter.setAlpha(SceneLayerVisibilityPolicy.alpha(layout.visible, layout.opacity))
        runtime.cropTransformationsBySource[layout.sourceId]?.update(layout)
    }

    private fun attachRuntimeFpsListener(runtime: Runtime): Runtime {
        runtime.stream.setFpsListener(FpsListener.Callback { fps ->
            runtime.actualOutputFps = fps.coerceAtLeast(0)
            runtime.outputFpsUpdatedAtElapsedMs = SystemClock.elapsedRealtime()
        })
        return runtime
    }

    private fun createRuntime(group: SceneOutputGroup, profile: RtmpVideoProfile): Runtime {
        val audioSource = PcmFanOutAudioSource(audioBus)
        if (group.destinations.size > 1) {
            val adapter = RootEncoderMultiDestinationAdapter(
                appContext,
                group.destinations,
                NoVideoSource(),
                audioSource,
                object : RootEncoderMultiDestinationAdapter.Listener {
                    override fun onDestinationStatus(status: DestinationStatus) {
                        mainHandler.post {
                            if (closed) return@post
                            val runtime = runtimes[group.profile]
                            if (runtime != null && runtime.isStarted) {
                                val states = adapterSnapshot(runtime)
                                if (states.isNotEmpty() && states.all {
                                        it.state == DestinationState.FAILED ||
                                            it.state == DestinationState.STOPPED
                                    }) {
                                    failRuntime(runtime, "Fallaron todos los destinos del lienzo ${group.profile.label}.")
                                } else {
                                    publishAggregateStatus()
                                }
                            }
                        }
                    }

                    override fun onDestinationBitrate(destinationId: String, bitrateKbps: Long) {
                        runtimes[group.profile]?.outputBitratesByDestination?.set(
                            destinationId,
                            bitrateKbps.coerceAtLeast(0L)
                        )
                    }
                }
            )
            try {
                check(adapter.prepareVideo(profile.width, profile.height, profile.videoBitrate, profile.fps)) {
                    "Video encoder rejected ${group.profile.label}."
                }
                check(adapter.prepareAudio(48_000, true, 128_000, false, false)) {
                    "Audio encoder rejected ${group.profile.label}."
                }
                adapter.streamBase.getGlInterface().setForceRender(true, profile.fps)
                return attachRuntimeFpsListener(
                    Runtime(group, profile, adapter.streamBase, audioSource, null, adapter)
                )
            } catch (error: Throwable) {
                runCatching { adapter.release() }
                throw error
            }
        }

        val checker = PipelineConnectChecker(group.profile)
        val candidate = RtmpStream(appContext, checker, NoVideoSource(), audioSource)
        try {
            check(candidate.prepareVideo(profile.width, profile.height, profile.videoBitrate, profile.fps)) {
                "Video encoder rejected ${group.profile.label}."
            }
            check(candidate.prepareAudio(48_000, true, 128_000, false, false)) {
                "Audio encoder rejected ${group.profile.label}."
            }
            val client = candidate.getStreamClient() as? RtmpStreamClient
                ?: throw IllegalStateException("RTMP client unavailable.")
            client.setReTries(RtmpRetryPolicy.MAX_ATTEMPTS)
            client.setLogs(false)
            client.shouldFailOnRead(true)
            client.shouldSendPings(true)
            client.setSocketTimeout(5_000)
            candidate.getGlInterface().setForceRender(true, profile.fps)
            return attachRuntimeFpsListener(
                Runtime(group, profile, candidate, audioSource, candidate, null)
                    .also { it.streamClient = client }
            )
        } catch (error: Throwable) {
            runCatching { candidate.release() }
            throw error
        }
    }

    private fun addVideoInputs(runtime: Runtime) {
        val inputs = videosByProfile[runtime.group.profile].orEmpty()
            .sortedBy { it.layout.z }

        inputs.forEach { input ->
            val inputMetrics = InputMetrics(SystemClock.elapsedRealtime())
            runtime.inputMetricsBySource[input.sourceId] = inputMetrics
            val transformation = SceneCanvasCropTransformation(runtime.group.profile, input.layout)
            runtime.cropTransformationsBySource[input.sourceId] = transformation
            runtime.layoutsBySource[input.sourceId] = input.layout

            lateinit var filter: SceneSurfaceLayer
            filter = SceneSurfaceLayer {
                mainHandler.post {
                    if (closed || runtime.isClosing || runtime.isFailed) return@post
                    runCatching {
                        filter.setDefaultBufferSize(runtime.profile.width, runtime.profile.height)
                        val surface = filter.surface ?: return@runCatching
                        val player = ExoPlayer.Builder(appContext)
                            .setLoadControl(
                                DefaultLoadControl.Builder()
                                    .setBufferDurationsMs(300, 1_000, 100, 250)
                                    .build()
                            )
                            .build()
                        // Register ownership before touching the player; setup can fail at any step.
                        runtime.videoPlayers += player
                        player.volume = 0f
                        player.addAnalyticsListener(object : AnalyticsListener {
                            override fun onVideoDecoderInitialized(
                                eventTime: AnalyticsListener.EventTime,
                                decoderName: String,
                                initializedTimestampMs: Long,
                                initializationDurationMs: Long
                            ) {
                                inputMetrics.decoderName = decoderName
                                inputMetrics.decoderInitMs = initializationDurationMs.coerceAtLeast(0L)
                            }

                            override fun onDroppedVideoFrames(
                                eventTime: AnalyticsListener.EventTime,
                                droppedFrames: Int,
                                elapsedMs: Long
                            ) {
                                if (droppedFrames > 0) {
                                    inputMetrics.droppedFrames.addAndGet(droppedFrames.toLong())
                                    inputMetrics.droppedFramesSinceSnapshot.addAndGet(droppedFrames.toLong())
                                }
                            }

                            override fun onRenderedFirstFrame(
                                eventTime: AnalyticsListener.EventTime,
                                output: Any,
                                renderTimeMs: Long
                            ) {
                                if (inputMetrics.firstFrameMs == null) {
                                    inputMetrics.firstFrameMs =
                                        (renderTimeMs - inputMetrics.createdAtElapsedMs).coerceAtLeast(0L)
                                }
                            }

                            override fun onVideoFrameProcessingOffset(
                                eventTime: AnalyticsListener.EventTime,
                                totalProcessingOffsetUs: Long,
                                frameCount: Int
                            ) {
                                if (frameCount > 0) {
                                    inputMetrics.processingOffsetTotalUs.addAndGet(totalProcessingOffsetUs)
                                    inputMetrics.processingOffsetFrameCount.addAndGet(frameCount.toLong())
                                }
                            }

                            override fun onVideoCodecError(
                                eventTime: AnalyticsListener.EventTime,
                                videoCodecError: Exception
                            ) {
                                inputMetrics.codecErrors.incrementAndGet()
                                inputMetrics.lastPlayerError = videoCodecError.javaClass.simpleName.take(40)
                            }
                        })
                        player.trackSelectionParameters = player.trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                            .build()
                        player.setVideoEffects(listOf(transformation))
                        player.setVideoSurface(surface)
                        signalVideoOutputResolution(player, runtime.profile.width, runtime.profile.height)
                        val rtspSource = RtspMediaSource.Factory()
                            .setForceUseRtpTcp(true)
                            .createMediaSource(MediaItem.fromUri(input.streamUrl))
                        player.setMediaSource(rtspSource)
                        player.addListener(object : Player.Listener {
                            override fun onVideoSizeChanged(videoSize: VideoSize) {
                                inputMetrics.width = videoSize.width.coerceAtLeast(0)
                                inputMetrics.height = videoSize.height.coerceAtLeast(0)
                            }

                            override fun onPlayerError(error: PlaybackException) {
                                inputMetrics.lastPlayerError = error.errorCodeName.take(40)
                                onStatus("Se perdió la señal de ${input.displayName.take(48)} en ${runtime.group.profile.label}.")
                            }
                        })
                        player.prepare()
                        player.playWhenReady = true
                    }.onFailure {
                        onStatus("No se pudo abrir ${input.displayName.take(48)} en ${runtime.group.profile.label}.")
                    }
                }
            }

            filter.setScale(input.layout.width * 100f, input.layout.height * 100f)
            filter.setPosition(input.layout.x * 100f, input.layout.y * 100f)
            filter.setRotation(input.layout.rotationDegrees)
            filter.setAlpha(SceneLayerVisibilityPolicy.alpha(input.layout.visible, input.layout.opacity))
            runtime.surfaceFilters += filter
            runtime.surfaceFiltersBySource[input.sourceId] = filter
            runtime.stream.getGlInterface().addFilter(filter.render)
        }
    }

    private fun signalVideoOutputResolution(player: ExoPlayer, width: Int, height: Int) {
        val outputSize = Size(width.coerceAtLeast(1), height.coerceAtLeast(1))
        for (index in 0 until player.rendererCount) {
            if (player.getRendererType(index) == C.TRACK_TYPE_VIDEO) {
                player.createMessage(player.getRenderer(index))
                    .setType(Renderer.MSG_SET_VIDEO_OUTPUT_RESOLUTION)
                    .setPayload(outputSize)
                    .send()
            }
        }
    }

    private inner class PipelineConnectChecker(
        private val profile: SceneCanvasProfile
    ) : ConnectChecker {
        override fun onConnectionStarted(url: String) {
            mainHandler.post {
                runtimes[profile]?.let {
                    if (!it.isClosing && !it.isFailed) {
                        it.isConnecting = true
                        publishAggregateStatus()
                    }
                }
            }
        }

        override fun onConnectionSuccess() {
            mainHandler.post {
                runtimes[profile]?.let { runtime ->
                    if (!runtime.isClosing && !runtime.isFailed) {
                        runtime.retryAttempts = 0
                        runtime.isLive = true
                        runtime.isConnecting = false
                        runtime.streamClient?.setReTries(RtmpRetryPolicy.MAX_ATTEMPTS)
                        publishAggregateStatus()
                    }
                }
            }
        }

        override fun onConnectionFailed(reason: String) {
            mainHandler.post {
                val runtime = runtimes[profile] ?: return@post
                if (runtime.isClosing || runtime.isFailed) return@post
                val retry = RtmpRetryPolicy.isRetryable(reason) &&
                    runtime.retryAttempts < RtmpRetryPolicy.MAX_ATTEMPTS
                val delay = RtmpRetryPolicy.delayMs(runtime.retryAttempts)
                val scheduled = retry && runCatching {
                    runtime.streamClient?.reTry(delay, reason) == true
                }.getOrDefault(false)
                if (scheduled) {
                    runtime.retryAttempts += 1
                    runtime.isConnecting = true
                    runtime.isLive = false
                    publishAggregateStatus(
                        "Reconectando ${profile.label} · intento ${runtime.retryAttempts}/${RtmpRetryPolicy.MAX_ATTEMPTS}."
                    )
                } else {
                    failRuntime(runtime, "No se pudo conectar el lienzo ${profile.label}.")
                }
            }
        }

        override fun onDisconnect() {
            mainHandler.post {
                val runtime = runtimes[profile] ?: return@post
                if (!runtime.isClosing && !runtime.isFailed) {
                    failRuntime(runtime, "Se desconectó el lienzo ${profile.label}.")
                }
            }
        }

        override fun onAuthError() {
            mainHandler.post {
                runtimes[profile]?.let {
                    if (!it.isClosing) failRuntime(it, "El servidor rechazó la clave del lienzo ${profile.label}.")
                }
            }
        }

        override fun onAuthSuccess() {
            mainHandler.post {
                runtimes[profile]?.let {
                    if (!it.isClosing && !it.isFailed) {
                        publishAggregateStatus("Autenticación aceptada para ${profile.label}.")
                    }
                }
            }
        }

        override fun onNewBitrate(bitrate: Long) {
            mainHandler.post {
                val runtime = runtimes[profile] ?: return@post
                if (runtime.isClosing) return@post
                runtime.lastOutputBitrateKbps = (bitrate / 1_000L).coerceAtLeast(0L)
                if (runtime.isLive) publishAggregateStatus()
            }
        }
    }

    private fun failRuntime(runtime: Runtime, message: String) {
        if (runtime.isFailed || runtime.isClosing) return
        runtime.isFailed = true
        runtime.isLive = false
        runtime.isConnecting = false
        releaseRuntime(runtime)
        publishAggregateStatus(message)
    }

    private fun adapterSnapshot(runtime: Runtime): List<DestinationStatus> =
        runtime.multiDestinationAdapter?.snapshot().orEmpty()

    private fun publishAggregateStatus(overrideMessage: String? = null) {
        if (closed || runtimes.isEmpty()) return
        val total = runtimes.values.sumOf { it.group.destinations.size }
        var live = 0
        var failed = 0
        var connecting = 0

        runtimes.values.forEach { runtime ->
            val adapter = runtime.multiDestinationAdapter
            if (adapter != null) {
                val statuses = adapter.snapshot()
                live += statuses.count { it.state == DestinationState.LIVE }
                failed += statuses.count { it.state == DestinationState.FAILED || it.state == DestinationState.STOPPED }
                connecting += statuses.count {
                    it.state == DestinationState.CONNECTING || it.state == DestinationState.RETRYING ||
                        it.state == DestinationState.IDLE
                }
            } else {
                when {
                    runtime.isLive -> live += 1
                    runtime.isFailed -> failed += 1
                    runtime.isConnecting || runtime.isStarted -> connecting += 1
                }
            }
        }

        val message = overrideMessage ?: when {
            live == total -> "EN DIRECTO · $live/$total destinos activos"
            live > 0 -> "EN DIRECTO · $live/$total destinos · $failed con error · $connecting conectando"
            failed == total -> "Todos los destinos de emisión han fallado."
            else -> "Conectando lienzos · $connecting pendientes · $failed con error"
        }
        onStatus(message)
    }

    private fun releaseRuntime(runtime: Runtime) {
        if (runtime.isClosing) return
        runtime.isClosing = true
        runtime.isStarted = false
        runtime.isConnecting = false
        runtime.isLive = false
        runtime.videoPlayers.forEach { player ->
            runCatching { player.stop() }
            runCatching { player.release() }
        }
        runtime.videoPlayers.clear()
        runtime.surfaceFilters.clear()
        runtime.surfaceFiltersBySource.clear()
        runtime.cropTransformationsBySource.clear()
        runtime.layoutsBySource.clear()
        runtime.inputMetricsBySource.clear()
        runtime.outputBitratesByDestination.clear()
        runtime.lastOutputBitrateKbps = null
        runtime.actualOutputFps = null
        runtime.outputFpsUpdatedAtElapsedMs = null

        val adapter = runtime.multiDestinationAdapter
        if (adapter != null) {
            runCatching { adapter.release() }
        } else {
            runCatching { runtime.rtmpStream?.stopStream() }
            runCatching { runtime.rtmpStream?.release() }
        }
        runCatching { runtime.audioSource.release() }
    }

    override fun close() {
        if (closed) return
        closed = true
        runtimes.values.toList().asReversed().forEach(::releaseRuntime)
        runtimes.clear()
    }
}