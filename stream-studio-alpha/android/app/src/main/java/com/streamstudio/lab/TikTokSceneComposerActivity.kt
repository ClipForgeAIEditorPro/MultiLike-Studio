package com.streamstudio.lab

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.roundToInt

@UnstableApi
class TikTokSceneComposerActivity : Activity() {
    private data class PreviewLayer(
        val source: PcActiveStream,
        val frame: FrameLayout,
        val playerView: PlayerView,
        val player: ExoPlayer,
        val crop: SceneCanvasCropTransformation
    )

    private val worker = Executors.newSingleThreadExecutor()
    private val previews = linkedMapOf<String, PreviewLayer>()
    private val firstFrames = mutableSetOf<String>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val reconnectAttempts = mutableMapOf<String, Int>()
    private val reconnectCallbacks = mutableMapOf<String, Runnable>()
    private val firstFrameWatchdog = Runnable {
        if (composition.layers.isEmpty() || firstFrames.size >= composition.layers.size) return@Runnable
        val missingIds = composition.layers.map { it.sourceId }.filterNot { firstFrames.contains(it) }
        worker.execute {
            val latest = runCatching { PcAgentClient.fetchStreams() }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed || firstFrames.size >= composition.layers.size) return@runOnUiThread
                val latestById = latest?.associateBy { it.sourceId }.orEmpty()
                val details = missingIds.mapNotNull { id ->
                    val source = latestById[id] ?: videoSources.firstOrNull { it.sourceId == id }
                    source?.let { it.displayName + ": " + TikTokOutputDiagnostics.describe(it) }
                }.joinToString(" · ")
                status.text = "Sin primer fotograma visible en la vista previa. " +
                    details.ifBlank { "Comprueba el publisher de Windows, MediaMTX y el lector RTSP del Motorola." }
            }
        }
    }
    private val prefs by lazy { getSharedPreferences("scene-layout", MODE_PRIVATE) }
    private val presetLibraryKey = "scene_presets_v1"
    private val presetActiveIdKey = "active_scene_preset_id"
    private val canvasCompositionsKey = "scene_canvas_compositions_v2"

    private lateinit var root: LinearLayout
    private lateinit var canvas: FrameLayout
    private lateinit var status: TextView
    private lateinit var layerPicker: Spinner
    private lateinit var selectedLabel: TextView
    private lateinit var widthSeek: SeekBar
    private lateinit var xSeek: SeekBar
    private lateinit var ySeek: SeekBar
    private lateinit var cropSeek: SeekBar
    private lateinit var opacitySeek: SeekBar
    private lateinit var visibilityButton: Button
    private lateinit var lockButton: Button
    private lateinit var raiseButton: Button
    private lateinit var lowerButton: Button
    private lateinit var refreshButton: Button
    private lateinit var loadButton: Button
    private lateinit var saveButton: Button
    private lateinit var outputButton: Button
    private lateinit var microphoneSeek: SeekBar
    private lateinit var systemAudioSeek: SeekBar

    private var videoSources: List<PcActiveStream> = emptyList()
    private var audioSources: List<PcActiveStream> = emptyList()
    private var composition = SceneCanvasComposition(SceneCanvasProfile.PORTRAIT_9_16, emptyList())
    private var compositions: List<SceneCanvasComposition> = emptyList()
    private var activePresetId: String? = null
    private var selectedSourceId: String? = null
    private var bindingControls = false
    private var loading = false
    private var refreshAfterSourcePicker = false

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()

    private fun label(value: String, size: Float, color: Int = COLOR_TEXT, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildInterface()
        refreshSources()
    }

    private fun buildInterface() {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setBackgroundColor(COLOR_BACKGROUND)
        }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(18))
            setBackgroundColor(COLOR_BACKGROUND)
        }
        root.addView(label("MULTILIKE · COMPOSITOR TIKTOK", 12f, COLOR_ACCENT, true))
        root.addView(label("Escena vertical 9:16", 24f, COLOR_TEXT, true).apply {
            setPadding(0, dp(3), 0, dp(2))
        })
        root.addView(label(
            "Arrastra las capas para moverlas y pellizca para cambiar su tamaño. Esta vista muestra el encuadre que verá TikTok.",
            12f, COLOR_MUTED
        ).apply { setPadding(0, 0, 0, dp(7)) })

        status = label("Conectando con las fuentes de Windows…", 12f, COLOR_WARNING)
        root.addView(status)

        val holder = FrameLayout(this).apply { setBackgroundColor(Color.rgb(7, 9, 13)) }
        canvas = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            clipChildren = true
            clipToPadding = true
            contentDescription = "Lienzo vertical 9:16"
        }
        holder.addView(canvas, FrameLayout.LayoutParams(dp(264), dp(469), Gravity.CENTER))
        root.addView(holder, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(485)
        ).apply { topMargin = dp(5); bottomMargin = dp(8) })

        selectedLabel = label("Selecciona una capa para editarla", 12f, COLOR_ACCENT, true)
        root.addView(selectedLabel)
        layerPicker = Spinner(this).apply {
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?, view: View?, position: Int, id: Long
                ) {
                    composition.layers.sortedBy { it.z }.getOrNull(position)?.let {
                        selectedSourceId = it.sourceId
                        updateSelectedControls()
                    }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        root.addView(layerPicker, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(42)
        ))

        val layerActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        visibilityButton = actionButton("Ocultar") { toggleVisibility() }
        lockButton = actionButton("Bloquear") { toggleLock() }
        raiseButton = actionButton("Subir") { moveLayer(1) }
        lowerButton = actionButton("Bajar") { moveLayer(-1) }
        listOf(visibilityButton, lockButton, raiseButton, lowerButton).forEachIndexed { index, button ->
            layerActions.addView(button, LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                if (index > 0) marginStart = dp(4)
            })
        }
        root.addView(layerActions, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(40)
        ).apply { topMargin = dp(4); bottomMargin = dp(6) })

        widthSeek = addSlider("Tamaño", 6, 100, 38)
        xSeek = addSlider("Posición X", 0, 100, 58)
        ySeek = addSlider("Posición Y", 0, 100, 4)
        cropSeek = addSlider("Zoom / recorte", 0, 100, 0)
        opacitySeek = addSlider("Opacidad", 0, 100, 100)

        root.addView(label("AUDIO DE LA LAPTOP", 11f, COLOR_ACCENT, true).apply {
            setPadding(0, dp(9), 0, dp(2))
        })
        microphoneSeek = addSlider("Micrófono", 0, 100, 100)
        systemAudioSeek = addSlider("Audio del PC / juego", 0, 100, 100)

        val firstRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        refreshButton = actionButton("Actualizar fuentes") { refreshSources() }
        loadButton = actionButton("Cargar escena") { showSavedScenes() }
        firstRow.addView(refreshButton, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
            marginEnd = dp(4)
        })
        firstRow.addView(loadButton, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
            marginStart = dp(4)
        })
        root.addView(firstRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(44)
        ).apply { topMargin = dp(7) })

        val secondRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        saveButton = actionButton("Guardar escena") { showSaveSceneDialog() }
        outputButton = actionButton("SALIDA TIKTOK") { openTikTokOutput() }.apply {
            setTextColor(Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(COLOR_ACCENT_DARK)
        }
        secondRow.addView(saveButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginEnd = dp(4)
        })
        secondRow.addView(outputButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginStart = dp(4)
        })
        root.addView(secondRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
        ).apply { topMargin = dp(5) })

        root.addView(actionButton("Abrir fuentes de la laptop") {
            refreshAfterSourcePicker = true
            startActivity(Intent(this, PcSourcesActivity::class.java))
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(42)
        ).apply { topMargin = dp(6) })

        scroll.addView(root)
        setContentView(scroll)
    }

    private fun actionButton(caption: String, action: () -> Unit) = Button(this).apply {
        text = caption
        isAllCaps = false
        textSize = 11f
        setTextColor(COLOR_TEXT)
        backgroundTintList = android.content.res.ColorStateList.valueOf(COLOR_PANEL)
        setOnClickListener { action() }
    }

    private fun addSlider(caption: String, min: Int, max: Int, initial: Int): SeekBar {
        val group = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val valueLabel = label("$caption · $initial", 11f, COLOR_MUTED)
        group.addView(valueLabel)
        val seek = SeekBar(this).apply {
            this.max = max - min
            progress = (initial - min).coerceIn(0, this.max)
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                val value = progress + min
                valueLabel.text = "$caption · $value"
                if (fromUser && !bindingControls) onSliderChanged(seekBar, value)
            }
            override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
        })
        group.addView(seek)
        root.addView(group, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(49)
        ).apply { bottomMargin = dp(1) })
        return seek
    }

    private fun refreshSources() {
        if (loading) return
        loading = true
        refreshButton.isEnabled = false
        status.text = "Comprobando captura, MediaMTX y conexión USB…"
        worker.execute {
            val result = runCatching {
                val activeStreams = PcAgentClient.fetchStreams()
                val rawCompositions = prefs.getString(canvasCompositionsKey, null)
                    ?.let { runCatching { ScenePresetStore.decodeCanvasCompositionsJson(it) }.getOrNull() }
                val presets = readPresets()
                val presetId = prefs.getString(presetActiveIdKey, "").orEmpty()
                val activePreset = presets.firstOrNull { it.id == presetId }
                val mic = prefs.getInt("volume_microphone", activePreset?.microphoneVolumePercent ?: 100)
                val system = prefs.getInt("volume_system_audio", activePreset?.systemAudioVolumePercent ?: 100)
                val plan = TikTokOutputPolicy.buildPlan(
                    activeStreams, rawCompositions ?: activePreset?.canvasCompositions,
                    activePreset, mic, system
                )
                Triple(activeStreams, plan, activePreset)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                loading = false
                refreshButton.isEnabled = true
                val value = result.getOrNull()
                if (value == null) {
                    status.text = "No se pudo consultar Windows: " +
                        (result.exceptionOrNull()?.message ?: "error desconocido")
                    renderEmpty()
                    return@runOnUiThread
                }
                val plan = value.second
                activePresetId = value.third?.id
                if (plan == null) {
                    status.text = "No hay vídeo activo. Activa el juego o webcam en Fuentes de la laptop."
                    renderEmpty()
                    return@runOnUiThread
                }
                videoSources = plan.videoLayers.map { it.stream }
                audioSources = plan.audioSources
                composition = SceneCanvasComposition(
                    SceneCanvasProfile.PORTRAIT_9_16, plan.videoLayers.map { it.layout }
                )
                loadCompositions(value.third)
                buildPreview()
                bindAudioControls(
                    prefs.getInt("volume_microphone", value.third?.microphoneVolumePercent ?: 100),
                    prefs.getInt("volume_system_audio", value.third?.systemAudioVolumePercent ?: 100)
                )
                status.text = "USB conectado · " + videoSources.size +
                    " vídeo(s) · " + audioSources.size + " pista(s) de audio"
            }
        }
    }

    private fun loadCompositions(activePreset: ScenePreset?) {
        val raw = prefs.getString(canvasCompositionsKey, null)
        val stored = raw?.let {
            runCatching { ScenePresetStore.decodeCanvasCompositionsJson(it) }.getOrNull()
        } ?: activePreset?.canvasCompositions
        val base = stored ?: SceneCanvasCompositionPolicy.defaultCompositions(
            videoSources.mapIndexed { index, source ->
                ScenePresetLayer(
                    source.sourceId, source.kind, source.displayName,
                    SceneLayoutPolicy.defaultFor(source.kind, index)
                )
            }
        )
        val candidate = ScenePreset(
            id = activePreset?.id ?: "active-composition",
            name = activePreset?.name ?: "Composición activa",
            updatedAtEpochMillis = System.currentTimeMillis(),
            layers = videoSources.mapIndexed { index, source ->
                ScenePresetLayer(
                    source.sourceId, source.kind, source.displayName,
                    SceneLayoutPolicy.defaultFor(source.kind, index)
                )
            },
            canvasCompositions = base
        )
        compositions = ScenePresetStore.completeCanvasCompositions(candidate, activePreset)
            .canvasCompositions
        val portrait = compositions.first { it.profile == SceneCanvasProfile.PORTRAIT_9_16 }
        val resolved = ScenePresetStore.resolveCanvasLayouts(
            portrait,
            videoSources.map { ScenePresetActiveLayer(it.sourceId, it.kind) }
        )
        val matched = videoSources.mapNotNull { resolved[it.sourceId] }
        composition = SceneCanvasComposition(
            SceneCanvasProfile.PORTRAIT_9_16,
            matched.ifEmpty { composition.layers }
        )
        compositions = compositions.map {
            if (it.profile == SceneCanvasProfile.PORTRAIT_9_16) composition else it
        }
    }

    private fun renderEmpty() {
        releasePreviews()
        videoSources = emptyList()
        audioSources = emptyList()
        canvas.removeAllViews()
        composition = SceneCanvasComposition(SceneCanvasProfile.PORTRAIT_9_16, emptyList())
        selectedSourceId = null
        updateLayerPicker()
        outputButton.isEnabled = false
        saveButton.isEnabled = false
        canvas.addView(label(
            "ACTIVA EL JUEGO / VENTANA O LA WEBCAM",
            12f, COLOR_MUTED, true
        ).apply {
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
        }, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
    }

    private fun buildPreview() {
        releasePreviews()
        canvas.removeAllViews()
        firstFrames.clear()
        selectedSourceId = composition.layers.firstOrNull { it.kind == "window" }?.sourceId
            ?: composition.layers.firstOrNull()?.sourceId
        composition.layers.sortedBy { it.z }.forEach { item ->
            val source = videoSources.firstOrNull { it.sourceId == item.sourceId } ?: return@forEach
            val frame = FrameLayout(this).apply {
                setBackgroundColor(Color.BLACK)
                clipChildren = true
                clipToPadding = true
                alpha = item.opacity
                visibility = if (item.visible) View.VISIBLE else View.INVISIBLE
                rotation = item.rotationDegrees.toFloat()
                contentDescription = source.displayName
            }
            val playerView = layoutInflater.inflate(
                R.layout.view_tiktok_output_player, frame, false
            ) as PlayerView
            playerView.useController = false
            playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            playerView.setShutterBackgroundColor(Color.BLACK)
            playerView.setBackgroundColor(Color.BLACK)
            frame.addView(playerView, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
            val player = ExoPlayer.Builder(this)
                .setLoadControl(DefaultLoadControl.Builder()
                    .setBufferDurationsMs(300, 1_000, 100, 250).build())
                .build()
            val crop = SceneCanvasCropTransformation(SceneCanvasProfile.PORTRAIT_9_16, item)
            player.setVideoEffects(listOf(crop))
            player.volume = 0f
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
            player.addAnalyticsListener(object : AnalyticsListener {
                override fun onRenderedFirstFrame(
                    eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long
                ) {
                    firstFrames.add(source.sourceId)
                    reconnectCallbacks.remove(source.sourceId)?.let(mainHandler::removeCallbacks)
                    reconnectAttempts.remove(source.sourceId)
                    if (firstFrames.size >= composition.layers.size) {
                        mainHandler.removeCallbacks(firstFrameWatchdog)
                        status.text = "Todas las capas están llegando al Motorola."
                    }
                }
            })
            player.addListener(object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (videoSize.width > 0 && videoSize.height > 0) {
                        crop.updateSourceAspectRatio(
                            videoSize.width.toFloat() * videoSize.pixelWidthHeightRatio /
                                videoSize.height.toFloat()
                        )
                    }
                }
                override fun onPlayerError(error: PlaybackException) {
                    val diagnostic = TikTokOutputDiagnostics.describe(source)
                    status.text = "Fallo recibiendo " + source.displayName + ": " +
                        error.errorCodeName + " · " +
                        (error.message ?: "sin detalle").take(100) +
                        ". " + diagnostic + " · reconectando…"
                    schedulePreviewReconnect(source, player)
                }
            })
            playerView.player = player
            player.setMediaSource(
                RtspMediaSource.Factory().setForceUseRtpTcp(true)
                    .createMediaSource(MediaItem.fromUri(source.streamUrl))
            )
            player.prepare()
            player.playWhenReady = true

            val preview = PreviewLayer(source, frame, playerView, player, crop)
            previews[source.sourceId] = preview
            canvas.addView(frame)
            applyLayer(item)
            attachGestures(preview)
        }
        updateLayerPicker()
        updateSelectedControls()
        mainHandler.removeCallbacks(firstFrameWatchdog)
        mainHandler.postDelayed(firstFrameWatchdog, 10_000L)
        outputButton.isEnabled = true
        saveButton.isEnabled = true
    }

    private fun attachGestures(preview: PreviewLayer) {
        var initial: SceneCanvasLayerLayout? = null
        var startX = 0f
        var startY = 0f
        var locked = false
        val scaleDetector = ScaleGestureDetector(this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    if (locked) return false
                    val current = currentLayer(preview.source.sourceId) ?: return false
                    val centerX = current.x + current.width / 2f
                    val centerY = current.y + current.height / 2f
                    val width = (current.width * detector.scaleFactor).coerceIn(0.06f, 1f)
                    val scale = width / current.width
                    updateLayer(current.copy(
                        x = centerX - width / 2f,
                        y = centerY - current.height * scale / 2f,
                        width = width,
                        height = (current.height * scale).coerceIn(0.06f, 1f)
                    ))
                    return true
                }
            })
        preview.frame.setOnTouchListener { view, event ->
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    initial = currentLayer(preview.source.sourceId)
                    val current = initial ?: return@setOnTouchListener false
                    locked = current.locked
                    selectedSourceId = current.sourceId
                    startX = event.rawX
                    startY = event.rawY
                    updateLayerPicker()
                    updateSelectedControls()
                }
                MotionEvent.ACTION_MOVE -> {
                    val start = initial
                    if (!locked && start != null && !scaleDetector.isInProgress &&
                        canvas.width > 0 && canvas.height > 0
                    ) {
                        updateLayer(start.copy(
                            x = start.x + (event.rawX - startX) / canvas.width,
                            y = start.y + (event.rawY - startY) / canvas.height
                        ))
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    initial = null
                }
            }
            true
        }
    }

    private fun schedulePreviewReconnect(source: PcActiveStream, player: ExoPlayer) {
        val sourceId = source.sourceId
        if (isFinishing || isDestroyed || previews[sourceId]?.player !== player) return
        reconnectCallbacks.remove(sourceId)?.let(mainHandler::removeCallbacks)
        val attempt = ((reconnectAttempts[sourceId] ?: 0) + 1).coerceAtMost(8)
        reconnectAttempts[sourceId] = attempt
        val delayMs = minOf(15_000L, 1_000L shl (attempt - 1).coerceAtMost(4))
        val retry = Runnable {
            if (isFinishing || isDestroyed || previews[sourceId]?.player !== player) return@Runnable
            runCatching {
                player.stop()
                player.setMediaSource(
                    RtspMediaSource.Factory().setForceUseRtpTcp(true)
                        .createMediaSource(MediaItem.fromUri(source.streamUrl))
                )
                player.prepare()
                player.playWhenReady = true
            }.onFailure {
                schedulePreviewReconnect(source, player)
            }
        }
        reconnectCallbacks[sourceId] = retry
        mainHandler.postDelayed(retry, delayMs)
        status.text = "Reconectando " + source.displayName + " en " +
            (delayMs / 1000L) + "s (intento " + attempt + ")."
    }

    private fun currentLayer(sourceId: String): SceneCanvasLayerLayout? =
        composition.layers.firstOrNull { it.sourceId == sourceId }

    private fun updateLayer(next: SceneCanvasLayerLayout) {
        composition = SceneCanvasCompositionPolicy.clamp(
            composition.copy(layers = composition.layers.map {
                if (it.sourceId == next.sourceId) next else it
            })
        )
        composition.layers.firstOrNull { it.sourceId == next.sourceId }?.let(::applyLayer)
        updateSelectedControls()
    }

    private fun applyLayer(item: SceneCanvasLayerLayout) {
        val preview = previews[item.sourceId] ?: return
        val canvasWidth = canvas.width.takeIf { it > 0 } ?: dp(264)
        val canvasHeight = canvas.height.takeIf { it > 0 } ?: dp(469)
        val width = (canvasWidth * item.width).roundToInt().coerceAtLeast(1)
        val height = (canvasHeight * item.height).roundToInt().coerceAtLeast(1)
        val params = FrameLayout.LayoutParams(width, height)
        params.leftMargin = (canvasWidth * item.x).roundToInt()
        params.topMargin = (canvasHeight * item.y).roundToInt()
        preview.frame.layoutParams = params
        preview.frame.alpha = item.opacity
        preview.frame.visibility = if (item.visible) View.VISIBLE else View.INVISIBLE
        preview.frame.rotation = item.rotationDegrees.toFloat()
        preview.frame.elevation = (item.z + 1) * dp(3).toFloat()
        preview.crop.update(item)
        preview.frame.foreground = if (item.sourceId == selectedSourceId) {
            GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(dp(2), COLOR_ACCENT)
            }
        } else null
    }

    private fun updateLayerPicker() {
        val ordered = composition.layers.sortedBy { it.z }
        layerPicker.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, ordered.map { it.displayName }
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        val index = ordered.indexOfFirst { it.sourceId == selectedSourceId }
        if (index >= 0) layerPicker.setSelection(index, false)
    }

    private fun updateSelectedControls() {
        if (!::selectedLabel.isInitialized) return
        val selected = selectedSourceId?.let(::currentLayer)
        if (selected == null) {
            selectedLabel.text = "No hay una capa seleccionada."
            return
        }
        selectedLabel.text = "Editando: " + selected.displayName
        bindingControls = true
        widthSeek.progress = ((selected.width * 100).roundToInt() - 6).coerceIn(0, 94)
        xSeek.progress = (selected.x * 100).roundToInt().coerceIn(0, 100)
        ySeek.progress = (selected.y * 100).roundToInt().coerceIn(0, 100)
        cropSeek.progress = (((selected.crop.zoom - 1f) / 2f) * 100f).roundToInt().coerceIn(0, 100)
        opacitySeek.progress = (selected.opacity * 100).roundToInt().coerceIn(0, 100)
        visibilityButton.text = if (selected.visible) "Ocultar" else "Mostrar"
        lockButton.text = if (selected.locked) "Desbloquear" else "Bloquear"
        val editable = !selected.locked
        widthSeek.isEnabled = editable
        xSeek.isEnabled = editable
        ySeek.isEnabled = editable
        cropSeek.isEnabled = editable
        opacitySeek.isEnabled = editable
        visibilityButton.isEnabled = editable
        raiseButton.isEnabled = editable
        lowerButton.isEnabled = editable
        composition.layers.forEach(::applyLayer)
        bindingControls = false
    }

    private fun onSliderChanged(seek: SeekBar, value: Int) {
        if (seek === microphoneSeek) {
            prefs.edit().putInt("volume_microphone", value).apply()
            return
        }
        if (seek === systemAudioSeek) {
            prefs.edit().putInt("volume_system_audio", value).apply()
            return
        }
        val selected = selectedSourceId?.let(::currentLayer) ?: return
        if (selected.locked) return
        val updated = when (seek) {
            widthSeek -> resizeLayer(selected, value / 100f)
            xSeek -> selected.copy(x = value / 100f)
            ySeek -> selected.copy(y = value / 100f)
            cropSeek -> selected.copy(crop = SceneCropPolicy.clamp(
                selected.crop.copy(zoom = 1f + value / 50f)
            ))
            opacitySeek -> selected.copy(opacity = value / 100f)
            else -> return
        }
        updateLayer(updated)
    }

    private fun resizeLayer(current: SceneCanvasLayerLayout, requestedWidth: Float): SceneCanvasLayerLayout {
        val width = requestedWidth.coerceIn(0.06f, 1f)
        val scale = width / current.width
        val centerX = current.x + current.width / 2f
        val centerY = current.y + current.height / 2f
        return current.copy(
            x = centerX - width / 2f,
            y = centerY - current.height * scale / 2f,
            width = width,
            height = (current.height * scale).coerceIn(0.06f, 1f)
        )
    }

    private fun toggleVisibility() {
        val selected = selectedSourceId?.let(::currentLayer) ?: return
        if (!selected.locked) updateLayer(selected.copy(visible = !selected.visible))
    }

    private fun toggleLock() {
        val selected = selectedSourceId?.let(::currentLayer) ?: return
        updateLayer(selected.copy(locked = !selected.locked))
    }

    private fun moveLayer(direction: Int) {
        val selected = selectedSourceId?.let(::currentLayer) ?: return
        val ordered = composition.layers.sortedBy { it.z }.toMutableList()
        val from = ordered.indexOfFirst { it.sourceId == selected.sourceId }
        val to = (from + direction).coerceIn(0, ordered.lastIndex)
        if (from == to) return
        val moved = ordered.removeAt(from)
        ordered.add(to, moved)
        composition = composition.copy(layers = ordered.mapIndexed { index, item ->
            item.copy(z = index)
        })
        composition.layers.forEach(::applyLayer)
        updateLayerPicker()
    }

    private fun bindAudioControls(microphone: Int, systemAudio: Int) {
        bindingControls = true
        microphoneSeek.progress = microphone.coerceIn(0, 100)
        systemAudioSeek.progress = systemAudio.coerceIn(0, 100)
        bindingControls = false
    }

    private fun persistComposition(updatePreset: Boolean = true) {
        if (composition.layers.isEmpty()) return
        val portrait = SceneCanvasCompositionPolicy.clamp(composition)
        val completed = ScenePresetStore.completeCanvasCompositions(
            ScenePreset(
                id = activePresetId ?: "active-composition",
                name = "Composición activa",
                updatedAtEpochMillis = System.currentTimeMillis(),
                layers = videoSources.mapIndexed { index, source ->
                    ScenePresetLayer(
                        source.sourceId, source.kind, source.displayName,
                        SceneLayoutPolicy.defaultFor(source.kind, index)
                    )
                },
                microphoneVolumePercent = prefs.getInt("volume_microphone", 100),
                systemAudioVolumePercent = prefs.getInt("volume_system_audio", 100),
                canvasCompositions = compositions.map {
                    if (it.profile == SceneCanvasProfile.PORTRAIT_9_16) portrait else it
                }
            )
        )
        compositions = completed.canvasCompositions
        prefs.edit()
            .putString(canvasCompositionsKey, ScenePresetStore.encodeCanvasCompositionsJson(compositions))
            .apply()

        if (updatePreset && activePresetId != null) {
            val existing = readPresets()
            val active = existing.firstOrNull { it.id == activePresetId }
            if (active != null) {
                val updated = ScenePresetStore.upsert(existing, active.copy(
                    updatedAtEpochMillis = System.currentTimeMillis(),
                    layers = videoSources.mapIndexed { index, source ->
                        ScenePresetLayer(
                            source.sourceId, source.kind, source.displayName,
                            SceneLayoutPolicy.defaultFor(source.kind, index)
                        )
                    },
                    microphoneVolumePercent = prefs.getInt("volume_microphone", 100),
                    systemAudioVolumePercent = prefs.getInt("volume_system_audio", 100),
                    canvasCompositions = compositions
                ))
                prefs.edit().putString(presetLibraryKey, ScenePresetStore.encode(updated)).apply()
            }
        }
    }

    private fun showSaveSceneDialog() {
        val input = EditText(this).apply {
            hint = "Nombre de la escena"
            setSingleLine(true)
            setText("TikTok")
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Guardar escena")
            .setMessage("Se guardarán el encuadre vertical y los niveles de audio.")
            .setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ ->
                val normalized = runCatching {
                    ScenePresetStore.normalizeName(input.text?.toString().orEmpty())
                }.getOrElse {
                    Toast.makeText(this, it.message ?: "Nombre no válido", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                saveNamedScene(normalized)
            }
            .show()
    }

    private fun saveNamedScene(name: String) {
        val existing = readPresets()
        val id = activePresetId ?: UUID.randomUUID().toString()
        val candidate = ScenePreset(
            id = id,
            name = name,
            updatedAtEpochMillis = System.currentTimeMillis(),
            layers = videoSources.mapIndexed { index, source ->
                ScenePresetLayer(
                    source.sourceId, source.kind, source.displayName,
                    SceneLayoutPolicy.defaultFor(source.kind, index)
                )
            },
            microphoneVolumePercent = prefs.getInt("volume_microphone", 100),
            systemAudioVolumePercent = prefs.getInt("volume_system_audio", 100),
            canvasCompositions = compositions.map {
                if (it.profile == SceneCanvasProfile.PORTRAIT_9_16) composition else it
            }
        )
        runCatching { ScenePresetStore.upsert(existing, candidate) }
            .onSuccess { updated ->
                val saved = updated.first { it.id == id || it.name.equals(name, ignoreCase = true) }
                activePresetId = saved.id
                compositions = saved.canvasCompositions
                prefs.edit()
                    .putString(presetLibraryKey, ScenePresetStore.encode(updated))
                    .putString(presetActiveIdKey, saved.id)
                    .putString(canvasCompositionsKey, ScenePresetStore.encodeCanvasCompositionsJson(saved.canvasCompositions))
                    .apply()
                status.text = "Escena «" + name + "» guardada en este teléfono."
            }
            .onFailure {
                Toast.makeText(this, it.message ?: "No se pudo guardar la escena", Toast.LENGTH_LONG).show()
            }
    }

    private fun showSavedScenes() {
        val saved = readPresets().sortedByDescending { it.updatedAtEpochMillis }
        if (saved.isEmpty()) {
            Toast.makeText(this, "Todavía no hay escenas guardadas.", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Cargar escena guardada")
            .setItems(saved.map { it.name }.toTypedArray()) { _, index ->
                loadPreset(saved[index])
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun loadPreset(preset: ScenePreset) {
        val active = videoSources.map { ScenePresetActiveLayer(it.sourceId, it.kind) }
        val complete = ScenePresetStore.completeCanvasCompositions(preset)
        val portrait = complete.canvasCompositions.first {
            it.profile == SceneCanvasProfile.PORTRAIT_9_16
        }
        val resolved = ScenePresetStore.resolveCanvasLayouts(portrait, active)
        val matched = videoSources.mapNotNull { resolved[it.sourceId] }
        if (matched.isEmpty()) {
            status.text = "Ninguna capa de «" + preset.name + "» coincide con las fuentes activas."
            return
        }
        composition = SceneCanvasComposition(SceneCanvasProfile.PORTRAIT_9_16, matched)
        compositions = complete.canvasCompositions
        activePresetId = preset.id
        prefs.edit()
            .putString(presetLibraryKey, ScenePresetStore.encode(
                ScenePresetStore.upsert(readPresets(), preset)
            ))
            .putString(presetActiveIdKey, preset.id)
            .putString(canvasCompositionsKey, ScenePresetStore.encodeCanvasCompositionsJson(compositions))
            .putInt("volume_microphone", preset.microphoneVolumePercent)
            .putInt("volume_system_audio", preset.systemAudioVolumePercent)
            .apply()
        bindAudioControls(preset.microphoneVolumePercent, preset.systemAudioVolumePercent)
        composition.layers.forEach(::applyLayer)
        updateLayerPicker()
        updateSelectedControls()
        status.text = "Escena «" + preset.name + "» cargada."
    }

    private fun readPresets(): List<ScenePreset> =
        prefs.getString(presetLibraryKey, null)
            ?.let { runCatching { ScenePresetStore.decode(it) }.getOrDefault(emptyList()) }
            .orEmpty()

    private fun openTikTokOutput() {
        if (composition.layers.isEmpty()) {
            status.text = "Activa una fuente de vídeo antes de abrir la salida."
            return
        }
        persistComposition()
        releasePreviews()
        startActivity(Intent(this, TikTokOutputActivity::class.java))
    }

    private fun releasePreviews() {
        firstFrames.clear()
        mainHandler.removeCallbacks(firstFrameWatchdog)
        reconnectCallbacks.values.forEach(mainHandler::removeCallbacks)
        reconnectCallbacks.clear()
        reconnectAttempts.clear()
        previews.values.forEach { preview ->
            preview.playerView.player = null
            runCatching { preview.player.stop() }
            runCatching { preview.player.release() }
            preview.frame.removeAllViews()
        }
        previews.clear()
    }

    override fun onResume() {
        super.onResume()
        if (::canvas.isInitialized && !loading && (previews.isEmpty() || refreshAfterSourcePicker)) {
            refreshAfterSourcePicker = false
            refreshSources()
        }
    }

    override fun onDestroy() {
        releasePreviews()
        worker.shutdownNow()
        super.onDestroy()
    }

    private companion object {
        const val COLOR_BACKGROUND = 0xFF12151C.toInt()
        const val COLOR_PANEL = 0xFF222A35.toInt()
        const val COLOR_TEXT = 0xFFF2F5FA.toInt()
        const val COLOR_MUTED = 0xFFAAB4C2.toInt()
        const val COLOR_ACCENT = 0xFF4CCAE0.toInt()
        const val COLOR_ACCENT_DARK = 0xFF287E93.toInt()
        const val COLOR_WARNING = 0xFFF1B85B.toInt()
    }
}
