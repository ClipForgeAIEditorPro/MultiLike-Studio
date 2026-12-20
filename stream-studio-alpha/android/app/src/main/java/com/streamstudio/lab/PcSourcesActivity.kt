package com.streamstudio.lab

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.AdapterView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

class PcSourcesActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var summary: TextView
    private lateinit var encoderStatus: TextView
    private lateinit var captureBackendStatus: TextView
    private lateinit var processingStatus: TextView
    private lateinit var captureGuidance: TextView
    private lateinit var sourceList: LinearLayout
    private lateinit var refreshButton: Button
    private lateinit var sceneButton: Button
    private var loading = false
    private var lastSources: List<PcSource> = emptyList()
    private var activeStreams: Map<String, PcActiveStream> = emptyMap()
    private val pendingActions = mutableSetOf<String>()
    private val selectedCaptureProfiles = mutableMapOf<String, String>()
    private val progressViews = mutableMapOf<String, TextView>()
    private val statusHandler = Handler(Looper.getMainLooper())
    private var screenActive = false
    private var statusPollInFlight = false
    private val statusPoll = object : Runnable {
        override fun run() {
            if (!screenActive || isFinishing || isDestroyed) return
            refreshStreamStatuses()
            statusHandler.postDelayed(this, PcStreamPollingPolicy.POLL_INTERVAL_MS)
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun label(value: String, size: Float, color: Int = Color.WHITE) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildInterface()
        refreshSources()
    }

    private fun buildInterface() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(24), dp(18), dp(16))
            setBackgroundColor(Color.rgb(18, 20, 26))
        }

        root.addView(label("FUENTES DE TU LAPTOP", 13f, Color.rgb(72, 207, 231)))
        root.addView(label("Control desde el celular", 25f))
        root.addView(label(
            "La laptop envía cada fuente por USB; tu celular compone la escena vertical y TikTok comparte la pantalla. Elige qué señales activar.",
            14f,
            Color.rgb(170, 177, 190)
        ).apply {
            setPadding(0, dp(8), 0, dp(16))
        })

        status = label("Conectando con el agente Windows…", 14f, Color.rgb(225, 229, 236))
        root.addView(status)

        refreshButton = Button(this).apply {
            text = "Actualizar fuentes y estados"
            setOnClickListener { refreshSources() }
        }
        root.addView(refreshButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
        ).apply { topMargin = dp(12); bottomMargin = dp(8) })

        sceneButton = Button(this).apply {
            text = "Abrir escena"
            isEnabled = false
            setOnClickListener {
                startActivity(android.content.Intent(this@PcSourcesActivity, SceneEditorActivity::class.java))
            }
        }
        root.addView(sceneButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
        ).apply { bottomMargin = dp(10) })

        summary = label("", 12f, Color.rgb(145, 154, 170))
        root.addView(summary)

        captureBackendStatus = label(
            "Captura de ventanas: WGC (recomendado)",
            12f,
            Color.rgb(145, 154, 170)
        ).apply { setPadding(0, dp(5), 0, 0) }
        root.addView(captureBackendStatus)

        encoderStatus = label(
            "Aceleración de vídeo: comprobando Intel Quick Sync…",
            12f,
            Color.rgb(145, 154, 170)
        ).apply { setPadding(0, dp(3), 0, 0) }
        root.addView(encoderStatus)

        processingStatus = label(
            "Escalado por GPU: se comprueba al usar WGC",
            12f,
            Color.rgb(145, 154, 170)
        ).apply { setPadding(0, dp(3), 0, dp(8)) }
        root.addView(processingStatus)

        captureGuidance = label(
            "La ventana del juego puede quedar detrás de otras ventanas. No hace falta maximizarla ni usar pantalla completa; no la minimices.",
            11f,
            Color.rgb(170, 177, 190)
        ).apply { setPadding(0, dp(5), 0, dp(8)) }
        root.addView(captureGuidance)

        val scroll = ScrollView(this)
        sourceList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(sourceList)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        root.addView(label(
            "Activa por separado el juego o navegador, la webcam, el micrófono y el audio del PC. Después abre el editor, guarda tu escena 9:16 y usa Salida TikTok para compartir la pantalla.",
            12f,
            Color.rgb(145, 154, 170)
        ).apply { setPadding(0, dp(12), 0, 0) })

        setContentView(root)
    }

    private fun refreshSources() {
        if (loading) return
        loading = true
        refreshButton.isEnabled = false
        status.text = "Consultando fuentes y capturas de la laptop…"

        worker.execute {
            try {
                val catalog = PcAgentClient.fetchSources()
                val streams = PcAgentClient.fetchStreams()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    loading = false
                    refreshButton.isEnabled = true
                    lastSources = catalog.sources
                    activeStreams = streams.associateBy { it.sourceId }
                    updateSceneButton()
                    status.text = "Laptop conectada · control USB activo"
                    val isExperimentalWgc = catalog.windowCaptureBackend == "wgc"
                    captureBackendStatus.text = if (isExperimentalWgc) {
                        "Captura de ventanas/juegos: Windows Graphics Capture (WGC)"
                    } else {
                        "Captura de ventanas: GDI (legado; compatibilidad limitada)"
                    }
                    captureGuidance.text = if (isExperimentalWgc) {
                        "La ventana puede quedar detrás de otras y no necesita estar maximizada ni a pantalla completa. No la minimices. Algunos juegos reducen o pausan sus FPS al perder el foco; activa su opción de ejecución en segundo plano si existe."
                    } else {
                        "El servidor está usando el capturador GDI antiguo. Deténlo y vuelve a iniciar INICIAR-SERVIDOR-LOCAL.cmd sin argumentos para usar WGC."
                    }
                    captureBackendStatus.setTextColor(
                        if (isExperimentalWgc) Color.rgb(91, 214, 159)
                        else Color.rgb(145, 154, 170)
                    )
                    encoderStatus.text = if (catalog.videoEncoder.available) {
                        "Aceleración de vídeo lista · Intel Quick Sync"
                    } else {
                        "Aceleración de vídeo no confirmada · " + catalog.videoEncoder.message
                    }
                    encoderStatus.setTextColor(
                        if (catalog.videoEncoder.available) Color.rgb(91, 214, 159)
                        else Color.rgb(245, 186, 80)
                    )
                    processingStatus.text = when {
                        !isExperimentalWgc ->
                            "Escalado por GPU: se comprueba al usar WGC"
                        catalog.videoProcessing.available ->
                            "Escalado y color: acelerados por GPU Intel"
                        else ->
                            "Escalado y color: modo compatible · " + catalog.videoProcessing.message
                    }
                    processingStatus.setTextColor(
                        if (isExperimentalWgc && catalog.videoProcessing.available) {
                            Color.rgb(91, 214, 159)
                        } else if (isExperimentalWgc) {
                            Color.rgb(245, 186, 80)
                        } else {
                            Color.rgb(145, 154, 170)
                        }
                    )
                    summary.text = buildString {
                        append(catalog.sources.size)
                        append(" fuentes · ")
                        append(catalog.windowsDetected)
                        append(" ventanas · ")
                        append(streams.count { it.state == "active" })
                        append(" capturas activas · DirectShow: ")
                        append(catalog.directShowStatus)
                        append(" · Audio sistema: ")
                        append(if (catalog.systemAudioAvailable) "disponible" else "no instalado")
                    }
                    renderSources()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    loading = false
                    refreshButton.isEnabled = true
                    status.text = "No se encontró el agente de la laptop."
                    summary.text = error.message ?: "Error de conexión."
                    sourceList.removeAllViews()
                    sourceList.addView(label(
                        "Conecta el teléfono por USB, autoriza la depuración y ejecuta INICIAR-SERVIDOR-LOCAL.cmd en Windows. Después pulsa Actualizar fuentes y estados.",
                        14f,
                        Color.rgb(225, 229, 236)
                    ).apply { setPadding(0, dp(12), 0, dp(12)) })
                }
            }
        }
    }

    private fun refreshStreamStatuses() {
        if (!PcStreamPollingPolicy.shouldPoll(
                isScreenActive = screenActive,
                isLoading = loading,
                isPollInFlight = statusPollInFlight,
                hasPendingActions = pendingActions.isNotEmpty()
            )
        ) return

        statusPollInFlight = true
        worker.execute {
            val result = runCatching { PcAgentClient.fetchStreams() }
            runOnUiThread {
                statusPollInFlight = false
                if (!screenActive || isFinishing || isDestroyed) return@runOnUiThread

                val streams = result.getOrNull() ?: return@runOnUiThread
                val updatedStreams = streams.associateBy { it.sourceId }
                val sourceStateChanged =
                    activeStreams.keys != updatedStreams.keys ||
                    activeStreams.any { (sourceId, previous) ->
                        val current = updatedStreams[sourceId]
                        current == null ||
                            previous.state != current.state ||
                            previous.captureProfile != current.captureProfile ||
                            previous.exitCode != current.exitCode
                    }

                activeStreams = updatedStreams
                updateSceneButton()

                if (sourceStateChanged) {
                    renderSources()
                } else {
                    updatedStreams.values
                        .filter { it.state == "active" && it.kind == "window" || it.state == "active" && it.kind == "camera" }
                        .forEach { stream ->
                            progressViews[stream.sourceId]?.let { view ->
                                updateProgressLabel(view, stream)
                            }
                        }
                }
            }
        }
    }

    private fun performSourceAction(
        source: PcSource,
        currentlyActive: Boolean,
        captureProfile: String = PcCaptureProfile.DEFAULT_ID
    ) {
        if (!pendingActions.add(source.id)) return
        status.text = if (currentlyActive) {
            "Deteniendo " + source.displayName + "…"
        } else {
            "Iniciando " + source.displayName + "…"
        }
        renderSources()

        worker.execute {
            try {
                if (currentlyActive) {
                    PcAgentClient.stopSource(source.id)
                } else {
                    PcAgentClient.startSource(source.id, captureProfile)
                }
                val streams = PcAgentClient.fetchStreams()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    pendingActions.remove(source.id)
                    activeStreams = streams.associateBy { it.sourceId }
                    updateSceneButton()
                    status.text = if (currentlyActive) {
                        "Fuente detenida"
                    } else {
                        "Captura iniciada · flujo independiente en la laptop"
                    }
                    summary.text = streams.count { it.state == "active" }.toString() + " capturas activas"
                    renderSources()
                }
            } catch (error: Exception) {
                val streams = runCatching { PcAgentClient.fetchStreams() }.getOrDefault(emptyList())
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    pendingActions.remove(source.id)
                    activeStreams = streams.associateBy { it.sourceId }
                    updateSceneButton()
                    status.text = "No se pudo " + (if (currentlyActive) "detener " else "iniciar ") + source.displayName
                    summary.text = error.message ?: "Comprueba el registro de captura en Windows."
                    renderSources()
                }
            }
        }
    }

    private fun updateSceneButton() {
        sceneButton.isEnabled = activeStreams.values.any {
            it.state == "active" && (it.kind == "window" || it.kind == "camera")
        }
    }

    private fun updateProgressLabel(view: TextView, stream: PcActiveStream) {
        val progress = stream.progress
        val stale = progress?.ageSeconds?.let { it > 8 } == true
        val captureStale = progress?.captureFps != null &&
            progress.captureFpsAgeSeconds?.let { it > 8 } == true
        val expectedFps = PcCaptureProfile.find(stream.captureProfile)?.fps ?: 30
        val belowFpsTarget = progress?.fps?.let { it < expectedFps * 0.9 } == true
        val belowCaptureFpsTarget = progress?.captureFps?.let { it < expectedFps * 0.9 } == true
        val belowRealtime = progress?.speed?.let { it < 0.95 } == true
        val pipelineLabel = PcCapturePipelineFormatter.label(
            kind = stream.kind,
            captureBackend = stream.captureBackend,
            captureProcessing = stream.captureProcessing
        )
        val progressText = when {
            progress == null -> (pipelineLabel?.plus(" · ") ?: "") +
                "Rendimiento: esperando métricas de FFmpeg"
            stale -> (pipelineLabel?.plus(" · ") ?: "") +
                "Métricas de salida desactualizadas · última señal hace " +
                (progress.ageSeconds ?: 0) + " s"
            else -> buildString {
                pipelineLabel?.let {
                    append(it)
                    append(" · ")
                }
                append("Medición de FFmpeg")
                progress.fps?.let {
                    append(" · salida ")
                    append(String.format(java.util.Locale.US, "%.1f FPS", it))
                }
                progress.captureFps?.let {
                    append(" · ventana ")
                    append(String.format(java.util.Locale.US, "%.1f FPS", it))
                }
                if (captureStale) append(" · FPS de ventana desactualizados")
                progress.bitrateKbps?.let {
                    append(" · ")
                    append(String.format(java.util.Locale.US, "%.0f kb/s", it))
                }
                progress.speed?.let {
                    append(" · ")
                    append(String.format(java.util.Locale.US, "%.2fx", it))
                }
                progress.dropFrames?.let {
                    append(" · descartes FFmpeg ")
                    append(it)
                }
                progress.readbackDrops?.takeIf { it > 0 }?.let {
                    append(" · búfer WGC descartó ")
                    append(it)
                    append(" fotogramas/2 s")
                }
                when {
                    belowRealtime -> append(" · codificación por debajo del tiempo real")
                    belowCaptureFpsTarget -> append(" · ventana entregando menos FPS que el objetivo")
                    belowFpsTarget -> append(" · FPS de salida inferiores al objetivo")
                }
            }
        }
        val warning = stale || captureStale || belowFpsTarget ||
            belowCaptureFpsTarget || belowRealtime || (progress?.readbackDrops ?: 0L) > 0L
        view.text = progressText
        view.setTextColor(
            if (warning) Color.rgb(245, 186, 80) else Color.rgb(145, 154, 170)
        )
    }

    private fun renderSources() {
        progressViews.clear()
        sourceList.removeAllViews()
        if (lastSources.isEmpty()) {
            sourceList.addView(label(
                "No se detectaron ventanas ni dispositivos. Comprueba que el juego, cámara y micrófono estén conectados y vuelve a actualizar.",
                14f,
                Color.rgb(225, 229, 236)
            ).apply { setPadding(0, dp(16), 0, dp(16)) })
            return
        }

        val order = listOf("window", "camera", "microphone", "system_audio")
        for (kind in order) {
            val group = lastSources.filter { it.kind == kind }
            if (group.isEmpty()) continue

            sourceList.addView(label(
                group.first().kindLabel,
                12f,
                Color.rgb(72, 207, 231)
            ).apply { setPadding(0, dp(16), 0, dp(6)) })

            for (source in group) {
                val stream = activeStreams[source.id]
                val running = stream?.state == "active"
                val controllable = stream?.state in setOf("active", "starting", "stalled")
                val pending = source.id in pendingActions
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    setBackgroundColor(Color.rgb(31, 35, 44))
                }
                card.addView(label(source.displayName, 15f))
                card.addView(label(
                    "Detectada · " + source.mediaType.uppercase() + " · " + source.backend,
                    11f,
                    Color.rgb(155, 165, 182)
                ).apply { setPadding(0, dp(4), 0, 0) })

                val activeProfileLabel = PcCaptureProfile.find(stream?.captureProfile.orEmpty())?.label
                val stateText = when {
                    pending -> "CAMBIANDO ESTADO…"
                    running && source.mediaType == "video" -> "CAPTURA ACTIVA · " + (activeProfileLabel ?: "PERFIL EQUILIBRADO")
                    running -> "CAPTURA ACTIVA"
                    stream?.state == "starting" -> "INICIANDO · ESPERANDO SEÑAL"
                    stream?.state == "stalled" -> "SIN SEÑAL · PROCESO AÚN ABIERTO"
                    stream?.state == "failed" -> "CAPTURA FINALIZADA · código " + (stream.exitCode ?: "—")
                    else -> "DETENIDA"
                }
                val stateColor = when (stream?.state) {
                    "active" -> Color.rgb(91, 214, 159)
                    "stalled", "failed" -> Color.rgb(245, 186, 80)
                    else -> Color.rgb(176, 184, 199)
                }
                card.addView(label(stateText, 11f, stateColor).apply {
                    setPadding(0, dp(8), 0, dp(4))
                })

                if (stream != null) {
                    val serverState = when {
                        stream.mediaServerReady && stream.mediaServerReaderCount > 0 ->
                            "SERVIDOR RTSP RECIBE · Android conectado (${stream.mediaServerReaderCount} lector/es)"
                        stream.mediaServerReady ->
                            "SERVIDOR RTSP RECIBE · " +
                                (stream.mediaServerTracks.joinToString(", ").ifBlank { "pista disponible" }) +
                                " · esperando al celular"
                        stream.mediaServerChecked && stream.state == "active" ->
                            "FFmpeg genera medios, pero MediaMTX NO confirma esta fuente"
                        stream.mediaServerChecked ->
                            "MediaMTX todavía no tiene una fuente publicada"
                        stream.state == "active" ->
                            "Captura activa · comprobación del servidor RTSP no disponible"
                        else -> "Servidor RTSP: esperando publicación"
                    }
                    val serverColor = when {
                        stream.mediaServerReady && stream.mediaServerReaderCount > 0 -> Color.rgb(91, 214, 159)
                        stream.mediaServerReady -> Color.rgb(91, 214, 159)
                        stream.mediaServerChecked -> Color.rgb(245, 186, 80)
                        else -> Color.rgb(145, 154, 170)
                    }
                    card.addView(label(serverState, 10f, serverColor).apply {
                        setPadding(0, dp(2), 0, dp(4))
                    })
                }

                if (controllable && !stream?.streamUrl.isNullOrBlank()) {
                    card.addView(label(
                        stream?.streamUrl.orEmpty(),
                        10f,
                        Color.rgb(145, 154, 170)
                    ))
                }

                if (controllable && source.mediaType == "video") {
                    val progressLabel = label("", 11f, Color.rgb(145, 154, 170)).apply {
                        setPadding(0, dp(6), 0, 0)
                    }
                    progressViews[source.id] = progressLabel
                    stream?.let { updateProgressLabel(progressLabel, it) }
                    card.addView(progressLabel)
                }

                if (source.mediaType == "video") {
                    card.addView(label(
                        "Calidad de la señal hacia el celular",
                        11f,
                        Color.rgb(155, 165, 182)
                    ).apply { setPadding(0, dp(8), 0, dp(2)) })

                    val profiles = PcCaptureProfile.VIDEO_PROFILES
                    val selectedProfileId = selectedCaptureProfiles[source.id] ?: PcCaptureProfile.DEFAULT_ID
                    val selectedIndex = profiles.indexOfFirst { it.id == selectedProfileId }.coerceAtLeast(0)
                    val adapter = ArrayAdapter(
                        this,
                        android.R.layout.simple_spinner_item,
                        profiles.map { it.label }
                    ).apply {
                        setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                    }
                    val profilePicker = Spinner(this).apply {
                        this.adapter = adapter
                        setSelection(selectedIndex)
                        isEnabled = !pending && !controllable
                        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                            override fun onItemSelected(
                                parent: AdapterView<*>?,
                                view: View?,
                                position: Int,
                                id: Long
                            ) {
                                selectedCaptureProfiles[source.id] = profiles[position].id
                            }

                            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                        }
                    }
                    card.addView(profilePicker, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
                    ))
                }

                val action = Button(this).apply {
                    text = if (controllable) "Detener fuente" else "Iniciar fuente"
                    isEnabled = !pending && (source.availability == "detected")
                    setOnClickListener {
                        val profileId = selectedCaptureProfiles[source.id] ?: PcCaptureProfile.DEFAULT_ID
                        performSourceAction(source, controllable, profileId)
                    }
                }
                card.addView(action, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(44)
                ).apply { topMargin = dp(6) })

                sourceList.addView(card, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) })
            }
        }
    }

    override fun onResume() {
        super.onResume()
        screenActive = true
        statusHandler.removeCallbacks(statusPoll)
        statusHandler.postDelayed(statusPoll, PcStreamPollingPolicy.POLL_INTERVAL_MS)
    }

    override fun onPause() {
        screenActive = false
        statusHandler.removeCallbacks(statusPoll)
        super.onPause()
    }

    override fun onDestroy() {
        screenActive = false
        statusHandler.removeCallbacks(statusPoll)
        worker.shutdownNow()
        super.onDestroy()
    }
}
