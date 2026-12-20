package com.streamstudio.lab

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.AdapterView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.roundToInt

@UnstableApi
class SceneEditorActivity : Activity() {
    private data class VideoLayer(
        val stream: PcActiveStream,
        val frame: FrameLayout,
        val playerView: PlayerView,
        var player: ExoPlayer?,
        val layout: SceneLayerLayout,
        val cropTransformation: SceneCropTransformation,
        val stateLabel: TextView
    )

    private data class PendingBroadcastStart(
        val endpoint: String,
        val sceneConfig: String,
        val destinationsJson: String
    )

    private val worker = Executors.newSingleThreadExecutor()
    private val layers = mutableListOf<VideoLayer>()
    private lateinit var canvas: FrameLayout
    private lateinit var canvasTitle: TextView
    private lateinit var status: TextView
    private lateinit var captureHealth: TextView
    private lateinit var pipelineHealth: TextView
    private lateinit var exportDiagnosticsButton: Button
    private lateinit var audioList: LinearLayout
    private lateinit var refreshButton: Button
    private lateinit var serverInput: EditText
    private lateinit var keyInput: EditText
    private lateinit var additionalDestinationsInput: EditText
    private lateinit var primaryCanvasProfileSpinner: Spinner
    private lateinit var editVerticalCanvasButton: Button
    private lateinit var tikTokOutputButton: Button
    private lateinit var startBroadcastButton: Button
    private lateinit var stopBroadcastButton: Button
    private lateinit var saveSceneButton: Button
    private lateinit var manageScenesButton: Button
    private lateinit var undoLayoutButton: Button
    private lateinit var redoLayoutButton: Button
    private lateinit var selectedLayerLabel: TextView
    private lateinit var lockLayerButton: Button
    private lateinit var visibilityLayerButton: Button
    private lateinit var opacityLabel: TextView
    private lateinit var opacitySeekBar: SeekBar
    private lateinit var rotationLabel: TextView
    private lateinit var rotateLayerButton: Button
    private lateinit var cropSummaryLabel: TextView
    private lateinit var cropZoomSeekBar: SeekBar
    private lateinit var cropPanXSeekBar: SeekBar
    private lateinit var cropPanYSeekBar: SeekBar
    private lateinit var resetCropButton: Button
    private var bindingCropControls = false
    private var cropGestureStartSnapshot: Map<String, SceneLayerLayout>? = null
    private var bindingOpacityControl = false
    private var opacityGestureStartSnapshot: Map<String, SceneLayerLayout>? = null
    private var selectedLayerId: String? = null
    private val layoutHistory = SceneLayoutHistory()
    private var gestureStartSnapshot: Map<String, SceneLayerLayout>? = null
    private var activeAudioStreams: List<PcActiveStream> = emptyList()
    private var broadcastActive = false
    private var livePreviewProfile = SceneCanvasProfile.PORTRAIT_9_16
    private var screenActive = false
    private var broadcastPreviewView: TextureView? = null
    private var broadcastPreviewSurface: Surface? = null
    private var pendingBroadcastStart: PendingBroadcastStart? = null
    private var outputPreviewAttachRequested = false
    private var selectedLiveLayerId: String? = null
    private val pendingLiveLayouts = linkedMapOf<String, SceneLayerLayout>()
    private var liveLayoutDispatchScheduled = false
    private var captureHealthPollInFlight = false
    private val serviceStatusHandler = Handler(Looper.getMainLooper())
    private val liveLayoutDispatch = object : Runnable {
        override fun run() {
            liveLayoutDispatchScheduled = false
            val updates = pendingLiveLayouts.toMap()
            pendingLiveLayouts.clear()
            updates.forEach { (sourceId, layout) ->
                sendLiveLayerLayoutUpdate(sourceId, layout)
            }
        }
    }
    private val serviceStatusPoll = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            val state = getSharedPreferences("scene-broadcast", MODE_PRIVATE)
            val message = state.getString("status", "").orEmpty()
            if (message.isNotBlank()) status.text = message
            val active = state.getBoolean("active", false)
            if (broadcastActive != active) {
                broadcastActive = active
                if (!active && pendingBroadcastStart == null) {
                    livePreviewProfile = SceneCanvasProfile.PORTRAIT_9_16
                    layers.forEach { it.frame.visibility = View.VISIBLE }
                    updateCanvasAspect(SceneCanvasProfile.PORTRAIT_9_16)
                }
                updateScenePresetButtons()
                updateHistoryButtons()
            }
            if (::startBroadcastButton.isInitialized) {
                startBroadcastButton.isEnabled = !active && layers.isNotEmpty()
                stopBroadcastButton.isEnabled = active
            }
            serviceStatusHandler.postDelayed(this, 800L)
        }
    }
    private val captureHealthPoll = object : Runnable {
        override fun run() {
            if (!screenActive || isFinishing || isDestroyed) return
            refreshCaptureHealth()
            serviceStatusHandler.postDelayed(this, PcStreamPollingPolicy.POLL_INTERVAL_MS)
        }
    }
    private var statusReceiverRegistered = false
    private val broadcastStatusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                SceneBroadcastService.ACTION_DIAGNOSTICS -> {
                    pipelineHealth.text = intent.getStringExtra(SceneBroadcastService.EXTRA_DIAGNOSTICS)
                        ?: "Diagnóstico de emisión no disponible."
                    return
                }
                SceneBroadcastService.ACTION_DIAGNOSTICS_HISTORY_STARTED -> {
                    exportDiagnosticsButton.isEnabled = false
                    return
                }
                SceneBroadcastService.ACTION_DIAGNOSTICS_HISTORY_READY -> {
                    val savedLog = File(filesDir, SceneDiagnosticsHistoryStore.FILE_RELATIVE_PATH)
                    exportDiagnosticsButton.isEnabled = !broadcastActive &&
                        savedLog.exists() && savedLog.length() > 0L
                    return
                }
                SceneBroadcastService.ACTION_PREVIEW_READY -> {
                    showComposedOutputPreview(
                        intent.getStringExtra(SceneBroadcastService.EXTRA_PREVIEW_PROFILE)
                    )
                    return
                }
                SceneBroadcastService.ACTION_PREVIEW_FAILED -> {
                    outputPreviewAttachRequested = false
                    removeBroadcastPreviewView(sendDetach = false)
                    canvasTitle.text = "VISTA PREVIA · FUENTES USB"
                    status.text = "La vista de composición no se pudo abrir. Comprueba que las fuentes USB sigan activas."
                    if (layers.isEmpty() && activityStarted) refreshScene()
                    return
                }
                SceneBroadcastService.ACTION_STATUS -> Unit
                else -> return
            }
            val message = intent.getStringExtra(SceneBroadcastService.EXTRA_STATUS_MESSAGE) ?: return
            status.text = message
            when {
                message.startsWith("EN DIRECTO") -> {
                    broadcastActive = true
                    exportDiagnosticsButton.isEnabled = false
                    startBroadcastButton.isEnabled = false
                    stopBroadcastButton.isEnabled = true
                    refreshButton.isEnabled = false
                }
                message.contains("detenida", ignoreCase = true) ||
                    message.contains("no se pudo", ignoreCase = true) ||
                    message.contains("rechazó", ignoreCase = true) ||
                    message.contains("desconectado", ignoreCase = true) -> {
                    broadcastActive = false
                    pipelineHealth.text = "Diagnóstico de emisión · detenido."
                    livePreviewProfile = SceneCanvasProfile.PORTRAIT_9_16
                    updateCanvasAspect(SceneCanvasProfile.PORTRAIT_9_16)
                    layers.forEach { it.frame.visibility = View.VISIBLE }
                    selectedLiveLayerId = null
                    removeBroadcastPreviewView(sendDetach = false)
                    updateScenePresetButtons()
                    updateHistoryButtons()
                    canvasTitle.text = "VISTA PREVIA · FUENTES USB"
                    stopBroadcastButton.isEnabled = false
                    refreshButton.isEnabled = true
                    if (layers.any { it.player == null } || layers.isEmpty()) {
                        releaseLayers()
                        if (activityStarted) refreshScene()
                    } else {
                        startBroadcastButton.isEnabled = layers.isNotEmpty()
                    }
                }
            }
        }
    }
    private var loading = false
    private var activityStarted = false
    private var unsupportedVideoCount = 0
    private val prefs by lazy { getSharedPreferences("scene-layout", MODE_PRIVATE) }
    private val presetLibraryKey = "scene_presets_v1"
    private val presetActiveIdKey = "active_scene_preset_id"
    private val canvasCompositionsKey = "scene_canvas_compositions_v2"

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun label(value: String, size: Float, color: Int = Color.WHITE) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildInterface()
    }

    private fun buildInterface() {
        val rootScroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(22), dp(16), dp(14))
            setBackgroundColor(Color.rgb(17, 19, 25))
        }

        root.addView(label("MULTILIKE · ESCENA", 13f, Color.rgb(72, 207, 231)))
        root.addView(label("Construye tu escena vertical", 25f))
        root.addView(label(
            "Organiza el juego y la webcam en una escena vertical 9:16. Arrastra las capas, pellizca para cambiar el tamaño y guarda el resultado.",
            13f,
            Color.rgb(170, 177, 190)
        ).apply { setPadding(0, dp(6), 0, dp(12)) })

        status = label("Buscando señales activas…", 13f, Color.rgb(219, 225, 235))
        root.addView(status)
        captureHealth = label(
            "Rendimiento de captura de laptop: esperando métricas…",
            11f,
            Color.rgb(145, 154, 170)
        ).apply {
            setPadding(0, dp(4), 0, 0)
            maxLines = 2
        }
        root.addView(captureHealth)

        pipelineHealth = label(
            "Diagnóstico antiguo de publicación RTMP.",
            10f,
            Color.rgb(112, 196, 220)
        ).apply {
            setPadding(0, dp(4), 0, dp(8))
            maxLines = 20
        }
        root.addView(pipelineHealth)
        pipelineHealth.visibility = View.GONE
        exportDiagnosticsButton = Button(this).apply {
            text = "Compartir registro de prueba (hasta 60 min)"
            val savedLog = File(filesDir, SceneDiagnosticsHistoryStore.FILE_RELATIVE_PATH)
            isEnabled = savedLog.exists() && savedLog.length() > 0L
            setOnClickListener { shareDiagnosticsHistory() }
        }
        root.addView(exportDiagnosticsButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(40)
        ).apply { bottomMargin = dp(6) })
        exportDiagnosticsButton.visibility = View.GONE

        val scenePresetBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        saveSceneButton = Button(this).apply {
            text = "Guardar escena"
            setOnClickListener { showSaveSceneDialog() }
        }
        manageScenesButton = Button(this).apply {
            text = "Mis escenas"
            isEnabled = false
            setOnClickListener { showSavedScenesDialog() }
        }
        scenePresetBar.addView(
            saveSceneButton,
            LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) }
        )
        scenePresetBar.addView(
            manageScenesButton,
            LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(6) }
        )
        root.addView(scenePresetBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(42)
        ).apply { topMargin = dp(4); bottomMargin = dp(4) })

        editVerticalCanvasButton = Button(this).apply {
            text = "Editar lienzo vertical 9:16"
            isEnabled = false
            setOnClickListener { showVerticalCanvasEditor() }
        }
        root.addView(editVerticalCanvasButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(40)
        ).apply { bottomMargin = dp(4) })

        tikTokOutputButton = Button(this).apply {
            text = "SALIDA TIKTOK · PANTALLA COMPLETA"
            isEnabled = false
            setOnClickListener { openTikTokOutput() }
        }
        root.addView(tikTokOutputButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
        ).apply { bottomMargin = dp(8) })

        val layoutHistoryBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        undoLayoutButton = Button(this).apply {
            text = "Deshacer"
            isEnabled = false
            setOnClickListener { undoSceneLayout() }
        }
        redoLayoutButton = Button(this).apply {
            text = "Rehacer"
            isEnabled = false
            setOnClickListener { redoSceneLayout() }
        }
        layoutHistoryBar.addView(
            undoLayoutButton,
            LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) }
        )
        layoutHistoryBar.addView(
            redoLayoutButton,
            LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(6) }
        )
        root.addView(layoutHistoryBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(42)
        ).apply { topMargin = dp(6) })

        val layerControlBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        selectedLayerLabel = label(
            "Capa: toca una señal para seleccionarla",
            11f,
            Color.rgb(170, 177, 190)
        )
        lockLayerButton = Button(this).apply {
            text = "Bloquear"
            isEnabled = false
            setOnClickListener { toggleSelectedLayerLock() }
        }
        visibilityLayerButton = Button(this).apply {
            text = "Ocultar"
            isEnabled = false
            setOnClickListener { toggleSelectedLayerVisibility() }
        }
        layerControlBar.addView(
            selectedLayerLabel,
            LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(4) }
        )
        layerControlBar.addView(
            lockLayerButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply {
                marginEnd = dp(4)
            }
        )
        layerControlBar.addView(
            visibilityLayerButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40))
        )
        root.addView(layerControlBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(40)
        ).apply { topMargin = dp(4) })

        val rotationBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        rotationLabel = label("Giro: —", 11f, Color.rgb(170, 177, 190))
        rotateLayerButton = Button(this).apply {
            text = "Girar 90°"
            isEnabled = false
            setOnClickListener { rotateSelectedLayer() }
        }
        rotationBar.addView(rotationLabel, LinearLayout.LayoutParams(0, dp(38), 1f))
        rotationBar.addView(
            rotateLayerButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38))
        )
        root.addView(rotationBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(38)
        ).apply { topMargin = dp(2) })

        val opacityBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        opacityLabel = label("Opacidad: —", 11f, Color.rgb(170, 177, 190))
        opacitySeekBar = SeekBar(this).apply {
            max = 100
            progress = 100
            isEnabled = false
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar) {
                    opacityGestureStartSnapshot = captureLayoutSnapshot()
                }

                override fun onProgressChanged(
                    seekBar: SeekBar,
                    progress: Int,
                    fromUser: Boolean
                ) {
                    if (!fromUser || bindingOpacityControl) return
                    val selected = layers.firstOrNull { it.stream.sourceId == selectedLayerId }
                        ?: return
                    val current = (selected.frame.tag as? SceneLayerLayout) ?: selected.layout
                    val updated = SceneLayoutPolicy.clamp(
                        current.copy(opacity = progress.coerceIn(0, 100) / 100f)
                    )
                    selected.frame.tag = updated
                    applyLayerVisibility(selected, updated)
                    opacityLabel.text = "Opacidad: " + progress.coerceIn(0, 100) + "%"
                    if (broadcastActive) {
                        queueLiveLayerLayoutUpdate(selected, updated)
                        updateLiveLayerChrome()
                    }
                }

                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    commitOpacityGesture()
                }
            })
        }
        opacityBar.addView(
            opacityLabel,
            LinearLayout.LayoutParams(dp(88), dp(40))
        )
        opacityBar.addView(
            opacitySeekBar,
            LinearLayout.LayoutParams(0, dp(40), 1f)
        )
        root.addView(opacityBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(40)
        ).apply { topMargin = dp(2) })

        val cropHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        cropSummaryLabel = label("Encuadre: 1.0× · X 0 · Y 0", 11f, Color.rgb(170, 177, 190))
        resetCropButton = Button(this).apply {
            text = "Restablecer"
            isEnabled = false
            setOnClickListener { resetSelectedLayerCrop() }
        }
        cropHeader.addView(cropSummaryLabel, LinearLayout.LayoutParams(0, dp(34), 1f))
        cropHeader.addView(
            resetCropButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34))
        )
        root.addView(cropHeader, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(34)
        ).apply { topMargin = dp(3) })

        cropZoomSeekBar = createCropSeekBar(200, 0)
        cropPanXSeekBar = createCropSeekBar(200, 100)
        cropPanYSeekBar = createCropSeekBar(200, 100)
        root.addView(cropControlRow("Zoom", cropZoomSeekBar), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(32)
        ))
        root.addView(cropControlRow("Pan X", cropPanXSeekBar), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(32)
        ))
        root.addView(cropControlRow("Pan Y", cropPanYSeekBar), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(32)
        ))

        canvas = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            clipChildren = true
            clipToPadding = true
            contentDescription = "Lienzo de composición de fuentes de laptop"
        }
        root.addView(canvas, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(220)
        ).apply { topMargin = dp(10); bottomMargin = dp(8) })

        canvasTitle = label(
            "VISTA PREVIA · FUENTES USB",
            10f,
            Color.rgb(72, 207, 231)
        )
        root.addView(canvasTitle)
        root.addView(label(
            "Audio separado",
            14f
        ).apply { setPadding(0, dp(12), 0, dp(4)) })
        audioList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(audioList, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        refreshButton = Button(this).apply {
            text = "Actualizar señales"
            setOnClickListener { refreshScene() }
        }
        root.addView(refreshButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
        ).apply { topMargin = dp(8) })

        serverInput = EditText(this).apply {
            hint = "Servidor RTMP/RTMPS · sin clave"
            textSize = 13f
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(135, 145, 162))
            setPadding(dp(10), 0, dp(10), 0)
            setBackgroundColor(Color.rgb(31, 35, 44))
        }
        root.addView(serverInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(44)
        ).apply { topMargin = dp(8) })
        serverInput.visibility = View.GONE

        keyInput = EditText(this).apply {
            isSaveEnabled = false
            hint = "Clave de transmisión"
            textSize = 13f
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(135, 145, 162))
            setPadding(dp(10), 0, dp(10), 0)
            setBackgroundColor(Color.rgb(31, 35, 44))
        }
        root.addView(keyInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(44)
        ).apply { topMargin = dp(6) })
        keyInput.visibility = View.GONE

        val profileSelectionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        profileSelectionRow.addView(
            label("Formato principal", 12f, Color.rgb(170, 177, 190)),
            LinearLayout.LayoutParams(0, dp(42), 0.42f)
        )
        primaryCanvasProfileSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@SceneEditorActivity,
                android.R.layout.simple_spinner_item,
                listOf("Horizontal 16:9", "Vertical 9:16")
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            setSelection(0)
        }
        profileSelectionRow.addView(
            primaryCanvasProfileSpinner,
            LinearLayout.LayoutParams(0, dp(42), 0.58f)
        )
        root.addView(profileSelectionRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(42)
        ).apply { topMargin = dp(6) })
        profileSelectionRow.visibility = View.GONE

        additionalDestinationsInput = EditText(this).apply {
            isSaveEnabled = false
            hint = "Destinos extra: servidor RTMP|clave|vertical (opcional), uno por línea · hasta 3"
            textSize = 12f
            setSingleLine(false)
            minLines = 2
            maxLines = 3
            gravity = android.view.Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(135, 145, 162))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setBackgroundColor(Color.rgb(31, 35, 44))
        }
        root.addView(additionalDestinationsInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(72)
        ).apply { topMargin = dp(6) })
        additionalDestinationsInput.visibility = View.GONE

        val broadcastButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        startBroadcastButton = Button(this).apply {
            text = "Iniciar directo"
            setOnClickListener { startSceneBroadcast() }
        }
        stopBroadcastButton = Button(this).apply {
            text = "Detener"
            isEnabled = false
            setOnClickListener { stopSceneBroadcast() }
        }
        broadcastButtons.addView(startBroadcastButton, LinearLayout.LayoutParams(0, dp(46), 1f))
        broadcastButtons.addView(stopBroadcastButton, LinearLayout.LayoutParams(0, dp(46), 1f))
        root.addView(broadcastButtons, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
        ).apply { topMargin = dp(4) })
        broadcastButtons.visibility = View.GONE

        root.addView(label(
            "Prepara tu escena vertical y después pulsa Salida TikTok. TikTok será quien comparta esta pantalla y gestione el LIVE.",
            10f,
            Color.rgb(145, 154, 170)
        ).apply { setPadding(0, dp(4), 0, 0) })

        rootScroll.addView(root, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        setContentView(rootScroll)
        canvas.post { updateCanvasAspect(SceneCanvasProfile.PORTRAIT_9_16) }
    }

    private fun updateCanvasAspect(profile: SceneCanvasProfile = SceneCanvasProfile.LANDSCAPE_16_9) {
        val width = canvas.width
        if (width <= 0) return
        val params = canvas.layoutParams
        val desiredHeight = (width * profile.height.toFloat() / profile.width.toFloat()).roundToInt()
        if (params.height != desiredHeight) {
            params.height = desiredHeight
            canvas.layoutParams = params
        }
        layers.forEach { layer ->
            val layout = (layer.frame.tag as? SceneLayerLayout) ?: layer.layout
            applyLayerLayout(layer.frame, layout)
        }
    }

    private fun refreshCaptureHealth() {
        if (!PcStreamPollingPolicy.shouldPoll(
                isScreenActive = screenActive,
                isLoading = loading,
                isPollInFlight = captureHealthPollInFlight,
                hasPendingActions = false
            )
        ) return

        captureHealthPollInFlight = true
        worker.execute {
            val result = runCatching { PcAgentClient.fetchStreams() }
            runOnUiThread {
                captureHealthPollInFlight = false
                if (!screenActive || isFinishing || isDestroyed) return@runOnUiThread

                val streams = result.getOrNull() ?: return@runOnUiThread
                val summary = PcStreamHealthFormatter.summarize(streams)
                captureHealth.text = summary.text
                captureHealth.setTextColor(
                    if (summary.warning) Color.rgb(245, 186, 80)
                    else Color.rgb(145, 154, 170)
                )
            }
        }
    }

    private fun refreshScene() {
        if (loading) return
        loading = true
        refreshButton.isEnabled = false
        status.text = "Consultando las capturas de tu laptop…"

        worker.execute {
            try {
                val streams = PcAgentClient.fetchStreams()
                runOnUiThread {
                    loading = false
                    if (!ScenePreviewLifecyclePolicy.shouldRenderScene(
                            activityStarted = activityStarted,
                            isFinishing = isFinishing,
                            isDestroyed = isDestroyed
                        )
                    ) return@runOnUiThread
                    refreshButton.isEnabled = true
                    buildScene(streams)
                }
            } catch (error: Exception) {
                runOnUiThread {
                    loading = false
                    if (!ScenePreviewLifecyclePolicy.shouldRenderScene(
                            activityStarted = activityStarted,
                            isFinishing = isFinishing,
                            isDestroyed = isDestroyed
                        )
                    ) return@runOnUiThread
                    refreshButton.isEnabled = true
                    releaseLayers()
                    status.text = error.message ?: "No se pudo consultar la laptop."
                    audioList.removeAllViews()
                }
            }
        }
    }

    private fun buildScene(streams: List<PcActiveStream>) {
        releaseLayers()
        selectedLayerId = null
        selectedLiveLayerId = null
        layoutHistory.clear()
        gestureStartSnapshot = null
        updateHistoryButtons()
        audioList.removeAllViews()

        val active = streams.filter { it.state == "active" }
        val videos = active.filter { it.kind == "window" || it.kind == "camera" }
            .sortedBy { if (it.kind == "window") 0 else 1 }
        val audio = active.filter { it.kind == "microphone" || it.kind == "system_audio" }
        activeAudioStreams = audio

        unsupportedVideoCount = (videos.size - 2).coerceAtLeast(0)
        val selectedVideos = videos.take(2).sortedBy { stream ->
            loadLayout(stream.sourceId)?.z ?: if (stream.kind == "window") 0 else 1
        }

        if (selectedVideos.isEmpty()) {
            status.text = "No hay vídeo activo. Inicia el juego o la webcam desde Fuentes de mi laptop."
            canvas.addView(label(
                "ACTIVA UNA VENTANA / JUEGO O UNA CÁMARA",
                13f,
                Color.rgb(180, 190, 205)
            ).apply {
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
            }, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))
        } else {
            status.text = "Solicitando " + selectedVideos.size + " señal(es) de vídeo por USB."
            canvas.post {
                updateCanvasAspect()
                selectedVideos.forEachIndexed { index, stream ->
                    addVideoLayer(stream, index, selectedVideos.size)
                }
                if (unsupportedVideoCount > 0) {
                    status.text = status.text.toString() + " · " + unsupportedVideoCount + " señal(es) adicional(es) no mostradas para proteger el rendimiento."
                }
            }
        }

        renderAudioControls(audio)
        startBroadcastButton.isEnabled = selectedVideos.isNotEmpty()
        canvas.post { updateScenePresetButtons() }
    }

    private fun renderAudioControls(audio: List<PcActiveStream>) {
        audioList.removeAllViews()
        if (audio.isEmpty()) {
            audioList.addView(label(
                "Activa el micrófono o el audio del sistema desde Fuentes de mi laptop.",
                11f,
                Color.rgb(145, 154, 170)
            ))
            return
        }

        audio.forEach { source ->
            val name = if (source.kind == "microphone") "Micrófono" else "Audio del juego / sistema"
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(4), dp(2), dp(4), dp(2))
            }
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(label(name, 12f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val prefKey = if (source.kind == "microphone") "volume_microphone" else "volume_system_audio"
            val initialVolume = prefs.getInt(prefKey, 100).coerceIn(0, 100)
            val valueLabel = label("$initialVolume%", 11f, Color.rgb(145, 154, 170))
            header.addView(valueLabel)
            row.addView(header)
            val seek = SeekBar(this).apply {
                max = 100
                progress = initialVolume
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        valueLabel.text = "$progress%"
                        prefs.edit().putInt(prefKey, progress).apply()
                        if (fromUser) updateLiveAudioVolume(source.kind, progress)
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                    override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
                })
            }
            row.addView(seek)
            audioList.addView(row)
        }
    }

    private fun updateLiveAudioVolume(kind: String, percent: Int) {
        if (!broadcastActive) return
        val intent = Intent(this, SceneBroadcastService::class.java).apply {
            action = SceneBroadcastService.ACTION_SET_VOLUME
            putExtra(SceneBroadcastService.EXTRA_SOURCE_KIND, kind)
            putExtra(SceneBroadcastService.EXTRA_VOLUME, percent.coerceIn(0, 100) / 100f)
        }
        startService(intent)
    }

    override fun onResume() {
        super.onResume()
        screenActive = true
        serviceStatusHandler.removeCallbacks(serviceStatusPoll)
        serviceStatusHandler.removeCallbacks(captureHealthPoll)
        serviceStatusHandler.post(serviceStatusPoll)
        serviceStatusHandler.postDelayed(captureHealthPoll, PcStreamPollingPolicy.POLL_INTERVAL_MS)
    }

    override fun onPause() {
        screenActive = false
        serviceStatusHandler.removeCallbacks(serviceStatusPoll)
        serviceStatusHandler.removeCallbacks(captureHealthPoll)
        super.onPause()
    }

    private fun clearDestinationCredentials() {
        if (::keyInput.isInitialized) keyInput.text?.clear()
        if (::additionalDestinationsInput.isInitialized) additionalDestinationsInput.text?.clear()
    }

    private fun startSceneBroadcast() {
        val server = serverInput.text?.toString().orEmpty()
        val key = keyInput.text?.toString().orEmpty()
        val endpoint = try {
            RtmpEndpointBuilder.build(server, key)
        } catch (error: IllegalArgumentException) {
            status.text = error.message ?: "Revisa el servidor y la clave."
            clearDestinationCredentials()
            return
        }

        val primaryProfile = if (primaryCanvasProfileSpinner.selectedItemPosition == 1) {
            SceneCanvasProfile.PORTRAIT_9_16
        } else {
            SceneCanvasProfile.LANDSCAPE_16_9
        }
        val destinationItems = org.json.JSONArray().put(
            JSONObject()
                .put("id", "primary")
                .put("displayName", "Destino principal")
                .put("endpoint", endpoint)
                .put("outputGroupId", "program-main")
                .put("canvasProfileId", primaryProfile.id)
        )
        val extraLines = additionalDestinationsInput.text?.toString().orEmpty()
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        if (extraLines.size > 3) {
            status.text = "Puedes añadir como máximo tres destinos adicionales."
            clearDestinationCredentials()
            return
        }
        try {
            extraLines.forEachIndexed { index, line ->
                val parts = line.split("|", limit = 3)
                require(parts.size in 2..3) {
                    "Cada destino extra debe tener el formato servidor RTMP|clave|horizontal o vertical."
                }
                val extraEndpoint = RtmpEndpointBuilder.build(parts[0], parts[1])
                val extraProfile = if (parts.size == 3) {
                    SceneCanvasProfile.fromDestinationLabel(parts[2])
                } else {
                    primaryProfile
                }
                destinationItems.put(
                    JSONObject()
                        .put("id", "destination-${index + 2}")
                        .put("displayName", "Destino ${index + 2}")
                        .put("endpoint", extraEndpoint)
                        .put("outputGroupId", "program-main")
                        .put("canvasProfileId", extraProfile.id)
                )
            }
        } catch (error: IllegalArgumentException) {
            status.text = error.message ?: "Revisa los destinos adicionales."
            clearDestinationCredentials()
            return
        }

        val videoInputs = layers.map { layer ->
            val layout = (layer.frame.tag as? SceneLayerLayout) ?: layer.layout
            JSONObject()
                .put("sourceId", layer.stream.sourceId)
                .put("kind", layer.stream.kind)
                .put("displayName", layer.stream.displayName)
                .put("streamUrl", layer.stream.streamUrl)
                .put("x", layout.x)
                .put("y", layout.y)
                .put("width", layout.width)
                .put("z", canvas.indexOfChild(layer.frame).coerceAtLeast(0))
                .put("visible", layout.visible)
                .put("opacity", layout.opacity)
                .put("rotationDegrees", layout.rotationDegrees)
                .put("cropZoom", layout.crop.zoom)
                .put("cropPanX", layout.crop.panX)
                .put("cropPanY", layout.crop.panY)
        }
        if (videoInputs.isEmpty()) {
            status.text = "Activa al menos el juego o la webcam antes de emitir."
            clearDestinationCredentials()
            return
        }

        val audioInputs = activeAudioStreams.map { source ->
            JSONObject()
                .put("sourceId", source.sourceId)
                .put("kind", source.kind)
                .put("displayName", source.displayName)
                .put("streamUrl", source.streamUrl)
        }
        val micVolume = prefs.getInt("volume_microphone", 100).coerceIn(0, 100) / 100f
        val systemVolume = prefs.getInt("volume_system_audio", 100).coerceIn(0, 100) / 100f
        val activePresetId = prefs.getString(presetActiveIdKey, "").orEmpty()
        val activePreset = readScenePresets()
            ?.firstOrNull { it.id == activePresetId }
        val completeCompositions = resolveCurrentCanvasCompositions(activePreset)

        val config = JSONObject()
            .put("videos", org.json.JSONArray(videoInputs))
            .put("audios", org.json.JSONArray(audioInputs))
            .put("microphoneVolume", micVolume)
            .put("systemVolume", systemVolume)
            .put(
                "canvasCompositions",
                ScenePresetStore.encodeCanvasCompositionsJson(completeCompositions)
            )

        persistLayouts()
        // Always send JSON, including one destination, so its selected aspect ratio is preserved.
        val destinationsJson = destinationItems.toString()
        pendingBroadcastStart = PendingBroadcastStart(endpoint, config.toString(), destinationsJson)
        livePreviewProfile = primaryProfile
        if (primaryProfile == SceneCanvasProfile.PORTRAIT_9_16) {
            layers.forEach { it.frame.visibility = View.GONE }
        }
        updateCanvasAspect(primaryProfile)
        updateScenePresetButtons()
        updateHistoryButtons()
        startBroadcastButton.isEnabled = false
        stopBroadcastButton.isEnabled = true
        refreshButton.isEnabled = false
        status.text = "Preparando el monitor de la escena…"
        ensureBroadcastPreviewView()
    }

    private fun startPendingBroadcast(surface: Surface, width: Int, height: Int) {
        val pending = pendingBroadcastStart ?: return
        pendingBroadcastStart = null
        val intent = Intent(this, SceneBroadcastService::class.java).apply {
            action = SceneBroadcastService.ACTION_START
            putExtra(SceneBroadcastService.EXTRA_ENDPOINT, pending.endpoint)
            putExtra(SceneBroadcastService.EXTRA_SCENE_CONFIG, pending.sceneConfig)
            putExtra(SceneBroadcastService.EXTRA_DESTINATIONS_JSON, pending.destinationsJson)
            putExtra(SceneBroadcastService.EXTRA_PREVIEW_SURFACE, surface)
            putExtra(SceneBroadcastService.EXTRA_PREVIEW_WIDTH, width.coerceAtLeast(1))
            putExtra(SceneBroadcastService.EXTRA_PREVIEW_HEIGHT, height.coerceAtLeast(1))
        }

        // The broadcast service opens its own RTSP decoders for the GL compositor.
        // Release editor-only preview decoders before starting it so the phone does not
        // decode every video source twice during encoder startup.
        releaseEditorPreviewDecoders()

        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            clearDestinationCredentials()
            broadcastActive = true
            startBroadcastButton.isEnabled = false
            stopBroadcastButton.isEnabled = true
            refreshButton.isEnabled = false
            status.text = "Preparando la emisión y su monitor compuesto…"
        } catch (error: Exception) {
            clearDestinationCredentials()
            broadcastActive = false
            livePreviewProfile = SceneCanvasProfile.PORTRAIT_9_16
            layers.forEach { it.frame.visibility = View.VISIBLE }
            updateCanvasAspect(SceneCanvasProfile.PORTRAIT_9_16)
            selectedLiveLayerId = null
            stopBroadcastButton.isEnabled = false
            startBroadcastButton.isEnabled = layers.isNotEmpty()
            refreshButton.isEnabled = true
            removeBroadcastPreviewView(sendDetach = false)
            updateScenePresetButtons()
            updateHistoryButtons()
            status.text = "Android no permitió iniciar la emisión: " + (error.message ?: "error")
            if (activityStarted) refreshScene()
        }
    }

    private fun ensureBroadcastPreviewView() {
        if (broadcastPreviewView?.parent == null && broadcastPreviewView != null) {
            broadcastPreviewView?.surfaceTextureListener = null
            broadcastPreviewView = null
            broadcastPreviewSurface?.release()
            broadcastPreviewSurface = null
            outputPreviewAttachRequested = false
        }
        if (broadcastPreviewView == null) {
            val preview = TextureView(this).apply {
                alpha = 0f
                contentDescription = "Vista previa compuesta de la transmisión"
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(
                        surfaceTexture: SurfaceTexture,
                        width: Int,
                        height: Int
                    ) {
                        onBroadcastPreviewSurfaceAvailable(surfaceTexture, width, height)
                    }

                    override fun onSurfaceTextureSizeChanged(
                        surfaceTexture: SurfaceTexture,
                        width: Int,
                        height: Int
                    ) {
                        val currentSurface = broadcastPreviewSurface ?: return
                        if (broadcastActive) {
                            requestServicePreviewAttach(currentSurface, width, height, replace = true)
                        }
                    }

                    override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
                        if (broadcastActive) requestServicePreviewDetach()
                        broadcastPreviewSurface?.release()
                        broadcastPreviewSurface = null
                        outputPreviewAttachRequested = false
                        return true
                    }

                    override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) = Unit
                }
            }
            broadcastPreviewView = preview
            canvas.addView(
                preview,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }

        val preview = broadcastPreviewView ?: return
        if (preview.isAvailable && broadcastPreviewSurface == null) {
            preview.surfaceTexture?.let {
                onBroadcastPreviewSurfaceAvailable(it, preview.width, preview.height)
            }
        }
    }

    private fun onBroadcastPreviewSurfaceAvailable(
        surfaceTexture: SurfaceTexture,
        width: Int,
        height: Int
    ) {
        if (broadcastPreviewSurface?.isValid == true) return
        broadcastPreviewSurface?.release()
        val surface = Surface(surfaceTexture)
        broadcastPreviewSurface = surface

        when {
            pendingBroadcastStart != null -> startPendingBroadcast(surface, width, height)
            broadcastActive -> requestServicePreviewAttach(surface, width, height)
        }
    }

    private fun requestServicePreviewAttach(
        surface: Surface,
        width: Int,
        height: Int,
        replace: Boolean = false
    ) {
        if (!broadcastActive || (!replace && outputPreviewAttachRequested) || !surface.isValid) return
        val intent = Intent(this, SceneBroadcastService::class.java).apply {
            action = SceneBroadcastService.ACTION_ATTACH_PREVIEW
            putExtra(SceneBroadcastService.EXTRA_PREVIEW_SURFACE, surface)
            putExtra(SceneBroadcastService.EXTRA_PREVIEW_WIDTH, width.coerceAtLeast(1))
            putExtra(SceneBroadcastService.EXTRA_PREVIEW_HEIGHT, height.coerceAtLeast(1))
        }
        runCatching { startService(intent) }
            .onSuccess { outputPreviewAttachRequested = true }
            .onFailure {
                outputPreviewAttachRequested = false
                status.text = "No se pudo conectar el monitor de salida."
            }
    }

    private fun requestServicePreviewDetach() {
        if (!broadcastActive) return
        val intent = Intent(this, SceneBroadcastService::class.java).apply {
            action = SceneBroadcastService.ACTION_DETACH_PREVIEW
        }
        runCatching { startService(intent) }
        outputPreviewAttachRequested = false
    }

    private fun releaseEditorPreviewDecoders() {
        layers.forEach { layer ->
            layer.playerView.player = null
            layer.player?.let { player ->
                runCatching { player.stop() }
                runCatching { player.release() }
            }
            layer.player = null
            layer.frame.removeView(layer.playerView)
            layer.stateLabel.text = "Composición del directo"
        }
    }

    private fun showComposedOutputPreview(profileId: String?) {
        val state = getSharedPreferences("scene-broadcast", MODE_PRIVATE)
        val selectedProfile = runCatching {
            SceneCanvasProfile.fromId(
                profileId ?: state.getString(SceneBroadcastService.PREF_PREVIEW_PROFILE, null)
                    ?: SceneCanvasProfile.LANDSCAPE_16_9.id
            )
        }.getOrDefault(SceneCanvasProfile.LANDSCAPE_16_9)
        livePreviewProfile = selectedProfile
        broadcastActive = true
        layers.forEach { layer ->
            layer.frame.visibility = if (selectedProfile == SceneCanvasProfile.PORTRAIT_9_16) {
                View.GONE
            } else {
                View.VISIBLE
            }
        }
        updateCanvasAspect(selectedProfile)
        val preview = broadcastPreviewView ?: return
        preview.alpha = 1f
        val previewParams = preview.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        canvas.removeView(preview)
        canvas.addView(preview, 0, previewParams)
        layers.forEach { layer ->
            layer.playerView.player = null
            layer.player?.let { player ->
                runCatching { player.stop() }
                runCatching { player.release() }
            }
            layer.player = null
            layer.frame.removeView(layer.playerView)
        }
        selectedLiveLayerId = if (selectedProfile == SceneCanvasProfile.LANDSCAPE_16_9) {
            layers.firstOrNull()?.stream?.sourceId
        } else {
            null
        }
        if (selectedProfile == SceneCanvasProfile.LANDSCAPE_16_9) {
            updateLiveLayerChrome()
        }
        canvasTitle.text = if (selectedProfile == SceneCanvasProfile.PORTRAIT_9_16) {
            "VISTA PREVIA · SALIDA VERTICAL 9:16"
        } else {
            "VISTA PREVIA · ESCENA COMPUESTA EN DIRECTO"
        }
        status.text = if (selectedProfile == SceneCanvasProfile.PORTRAIT_9_16) {
            "Salida vertical activa. Para mover o recortar sus capas, detén el directo y usa el editor vertical 9:16."
        } else {
            "Vista previa del mismo lienzo que se está transmitiendo."
        }
        updateScenePresetButtons()
        updateHistoryButtons()
        startBroadcastButton.isEnabled = false
        stopBroadcastButton.isEnabled = true
        refreshButton.isEnabled = false
    }

    private fun removeBroadcastPreviewView(sendDetach: Boolean) {
        if (sendDetach) requestServicePreviewDetach()
        pendingBroadcastStart = null
        broadcastPreviewView?.let { preview ->
            preview.surfaceTextureListener = null
            canvas.removeView(preview)
        }
        broadcastPreviewView = null
        broadcastPreviewSurface?.release()
        broadcastPreviewSurface = null
        outputPreviewAttachRequested = false
    }

    private fun stopSceneBroadcast() {
        if (pendingBroadcastStart != null && !broadcastActive) {
            pendingBroadcastStart = null
            removeBroadcastPreviewView(sendDetach = false)
            stopBroadcastButton.isEnabled = false
            startBroadcastButton.isEnabled = layers.isNotEmpty()
            refreshButton.isEnabled = true
            status.text = "Inicio de emisión cancelado."
            return
        }
        val intent = Intent(this, SceneBroadcastService::class.java).apply {
            action = SceneBroadcastService.ACTION_STOP
        }
        startService(intent)
        status.text = "Deteniendo emisión…"
    }

    private fun addVideoLayer(stream: PcActiveStream, index: Int, total: Int) {
        if (canvas.width <= 0 || isFinishing || isDestroyed) return
        val stored = loadLayout(stream.sourceId)
        val initial = stored ?: if (stream.kind == "window" && index == 0 && total > 1) {
            SceneLayoutPolicy.defaultFor("window", 0)
        } else if (index == 0 && stream.kind == "window") {
            SceneLayoutPolicy.defaultFor("window", 0)
        } else if (index == 0 && total == 1) {
            SceneLayerLayout(0f, 0f, 1f, 0)
        } else {
            SceneLayoutPolicy.defaultFor(stream.kind, index)
        }
        val layout = SceneLayoutPolicy.clamp(initial)

        val frame = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(24, 27, 34))
            clipChildren = true
            clipToPadding = true
            elevation = (index + 1) * dp(3).toFloat()
            contentDescription = "Capa " + stream.displayName
        }

        val playerView = PlayerView(this).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            setShutterBackgroundColor(Color.BLACK)
            setBackgroundColor(Color.BLACK)
            alpha = layout.opacity
            visibility = if (layout.visible) View.VISIBLE else View.INVISIBLE
        }
        frame.addView(playerView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val titleBar = label(stream.displayName, 10f).apply {
            setBackgroundColor(0xB8000000.toInt())
            setPadding(dp(6), dp(4), dp(6), dp(4))
            maxLines = 1
            isSingleLine = true
        }
        frame.addView(titleBar, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))

        val stateLabel = label("Conectando…", 9f, Color.rgb(91, 214, 159)).apply {
            setBackgroundColor(0xB8000000.toInt())
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        frame.addView(stateLabel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.START
        ))

        val player = ExoPlayer.Builder(this)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(300, 1_000, 100, 250)
                    .build()
            )
            .build()
        val cropTransformation = SceneCropTransformation(layout.crop)
        player.setVideoEffects(listOf(cropTransformation))
        player.volume = 0f
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .build()
        playerView.player = player

        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onRenderedFirstFrame(
                eventTime: AnalyticsListener.EventTime,
                output: Any,
                renderTimeMs: Long
            ) {
                stateLabel.text = "Primer fotograma recibido en Android"
                stateLabel.setTextColor(Color.rgb(91, 214, 159))
            }
        })
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_BUFFERING) {
                    stateLabel.text = "Conectando RTSP por USB…"
                } else if (playbackState == Player.STATE_READY) {
                    stateLabel.text = "Decodificador listo · esperando primer fotograma"
                } else if (playbackState == Player.STATE_ENDED) {
                    stateLabel.text = "Señal finalizada"
                } else if (playbackState == Player.STATE_IDLE) {
                    stateLabel.text = "Preparando receptor…"
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                stateLabel.text = "Fallo de recepción"
                status.text = "Android no pudo recibir " + stream.displayName + " por RTSP: " +
                    error.errorCodeName + " · " + (error.message ?: "sin detalle").take(160)
            }
        })

        val rtspSource = RtspMediaSource.Factory()
            .setForceUseRtpTcp(true)
            .createMediaSource(MediaItem.fromUri(stream.streamUrl))
        player.setMediaSource(rtspSource)
        player.prepare()
        player.playWhenReady = true

        frame.tag = layout
        val layer = VideoLayer(stream, frame, playerView, player, layout, cropTransformation, stateLabel)
        layers.add(layer)
        canvas.addView(frame)
        applyLayerLayout(frame, layout)
        synchronizeLayerStack()
        attachGestures(layer)
        if (selectedLayerId == null) selectLayer(layer)
        updateHistoryButtons()
    }

    private fun attachGestures(layer: VideoLayer) {
        var x = layer.layout.x
        var y = layer.layout.y
        var width = layer.layout.width
        var downX = 0f
        var downY = 0f
        var originX = x
        var originY = y
        var gestureLocked = false
        val scaleDetector = ScaleGestureDetector(this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    if (gestureLocked) return false
                    val current = (layer.frame.tag as? SceneLayerLayout) ?: layer.layout
                    val resized = SceneLayoutPolicy.resizeAroundCenter(
                        current,
                        width * detector.scaleFactor
                    )
                    x = resized.x
                    y = resized.y
                    width = resized.width
                    updateLayer(layer, x, y, width)
                    return true
                }
            })

        layer.frame.setOnTouchListener { view, event ->
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Keep a layer drag/pinch gesture from being interpreted as
                    // a vertical ScrollView gesture.
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    // Undo/redo and live layout updates can change the frame tag
                    // without changing this touch listener's captured variables.
                    // Always begin a new gesture from the currently rendered layout.
                    gestureStartSnapshot = captureLayoutSnapshot()
                    val currentLayout = (layer.frame.tag as? SceneLayerLayout) ?: layer.layout
                    gestureLocked = currentLayout.locked
                    selectLayer(layer)
                    x = currentLayout.x
                    y = currentLayout.y
                    width = currentLayout.width
                    downX = event.rawX
                    downY = event.rawY
                    originX = x
                    originY = y
                    if (!broadcastActive && !gestureLocked) {
                        view.bringToFront()
                        synchronizeLayerStack()
                    } else if (broadcastActive) {
                        selectedLiveLayerId = layer.stream.sourceId
                        updateLiveLayerChrome()
                    }
                    canvas.invalidate()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!gestureLocked && !scaleDetector.isInProgress && event.pointerCount == 1) {
                        val canvasWidth = canvas.width.toFloat().coerceAtLeast(1f)
                        val canvasHeight = canvas.height.toFloat().coerceAtLeast(1f)
                        val dx = (event.rawX - downX) / canvasWidth
                        val dy = (event.rawY - downY) / canvasHeight
                        val current = (layer.frame.tag as? SceneLayerLayout) ?: layer.layout
                        val bounds = SceneLayoutPolicy.bounds(current)
                        x = (originX + dx).coerceIn(0f, 1f - bounds.width)
                        y = (originY + dy).coerceIn(0f, 1f - bounds.height)
                        updateLayer(layer, x, y, width)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    flushPendingLiveLayerUpdates()
                    commitLayoutGesture()
                    gestureLocked = false
                    true
                }
                else -> true
            }
        }
    }

    private fun captureLayoutSnapshot(): Map<String, SceneLayerLayout> {
        val snapshot = linkedMapOf<String, SceneLayerLayout>()
        val orderedLayers = layers.sortedBy { canvas.indexOfChild(it.frame) }
        layers.forEach { layer ->
            val layout = (layer.frame.tag as? SceneLayerLayout) ?: layer.layout
            val z = orderedLayers.indexOf(layer).takeIf { it >= 0 } ?: layout.z
            snapshot[layer.stream.sourceId] = layout.copy(z = z)
        }
        return snapshot
    }

    private fun synchronizeLayerStack() {
        val orderedLayers = layers.sortedBy { canvas.indexOfChild(it.frame) }
        orderedLayers.forEachIndexed { index, layer ->
            layer.frame.elevation = (index + 1) * dp(3).toFloat()
            val layout = (layer.frame.tag as? SceneLayerLayout) ?: layer.layout
            layer.frame.tag = layout.copy(z = index)
        }
    }

    private fun commitLayoutGesture() {
        val before = gestureStartSnapshot ?: return
        gestureStartSnapshot = null
        val after = captureLayoutSnapshot()
        layoutHistory.record(before, after)
        persistLayouts()
        updateHistoryButtons()
    }

    private fun canEditHorizontalLayout(): Boolean =
        livePreviewProfile == SceneCanvasProfile.LANDSCAPE_16_9

    private fun updateHistoryButtons() {
        if (::undoLayoutButton.isInitialized) {
            val enabled = canEditHorizontalLayout()
            undoLayoutButton.isEnabled = enabled && layers.isNotEmpty() && layoutHistory.canUndo
            redoLayoutButton.isEnabled = enabled && layers.isNotEmpty() && layoutHistory.canRedo
        }
        updateSelectedLayerControls()
    }

    private fun selectLayer(layer: VideoLayer) {
        selectedLayerId = layer.stream.sourceId
        if (broadcastActive) {
            selectedLiveLayerId = layer.stream.sourceId
            updateLiveLayerChrome()
        }
        updateSelectedLayerControls()
    }

    private fun updateSelectedLayerControls() {
        if (!::selectedLayerLabel.isInitialized ||
            !::lockLayerButton.isInitialized ||
            !::visibilityLayerButton.isInitialized ||
            !::opacityLabel.isInitialized ||
            !::opacitySeekBar.isInitialized ||
            !::rotationLabel.isInitialized ||
            !::rotateLayerButton.isInitialized ||
            !::cropSummaryLabel.isInitialized ||
            !::cropZoomSeekBar.isInitialized ||
            !::cropPanXSeekBar.isInitialized ||
            !::cropPanYSeekBar.isInitialized ||
            !::resetCropButton.isInitialized) return
        val selected = layers.firstOrNull { it.stream.sourceId == selectedLayerId }
        if (selected == null) {
            selectedLayerLabel.text = "Capa: toca una señal para seleccionarla"
            lockLayerButton.text = "Bloquear"
            lockLayerButton.isEnabled = false
            visibilityLayerButton.text = "Ocultar"
            visibilityLayerButton.isEnabled = false
            opacityLabel.text = "Opacidad: —"
            bindingOpacityControl = true
            opacitySeekBar.progress = 100
            opacitySeekBar.isEnabled = false
            bindingOpacityControl = false
            rotationLabel.text = "Giro: —"
            rotateLayerButton.isEnabled = false
            bindingCropControls = true
            cropSummaryLabel.text = "Encuadre: —"
            cropZoomSeekBar.progress = 0
            cropPanXSeekBar.progress = 100
            cropPanYSeekBar.progress = 100
            cropZoomSeekBar.isEnabled = false
            cropPanXSeekBar.isEnabled = false
            cropPanYSeekBar.isEnabled = false
            resetCropButton.isEnabled = false
            bindingCropControls = false
            return
        }
        val layout = (selected.frame.tag as? SceneLayerLayout) ?: selected.layout
        val enabled = canEditHorizontalLayout()
        selectedLayerLabel.text = "Capa: " + selected.stream.displayName.take(22)
        lockLayerButton.text = if (layout.locked) "Desbloquear" else "Bloquear"
        lockLayerButton.isEnabled = enabled
        visibilityLayerButton.text = if (layout.visible) "Ocultar" else "Mostrar"
        visibilityLayerButton.isEnabled = enabled
        opacityLabel.text = "Opacidad: " + (layout.opacity * 100f).roundToInt() + "%"
        bindingOpacityControl = true
        opacitySeekBar.progress = (layout.opacity * 100f).roundToInt().coerceIn(0, 100)
        opacitySeekBar.isEnabled = enabled
        bindingOpacityControl = false
        rotationLabel.text = "Giro: ${layout.rotationDegrees}°"
        rotateLayerButton.isEnabled = enabled && !layout.locked
        bindCropControls(layout)
    }

    private fun bindCropControls(layout: SceneLayerLayout) {
        val crop = SceneCropPolicy.clamp(layout.crop)
        bindingCropControls = true
        cropZoomSeekBar.progress = ((crop.zoom - 1f) * 100f).roundToInt().coerceIn(0, 200)
        cropPanXSeekBar.progress = (100f + crop.panX * 100f).roundToInt().coerceIn(0, 200)
        cropPanYSeekBar.progress = (100f + crop.panY * 100f).roundToInt().coerceIn(0, 200)
        val enabled = !layout.locked && canEditHorizontalLayout()
        cropZoomSeekBar.isEnabled = enabled
        cropPanXSeekBar.isEnabled = enabled && crop.zoom > 1f
        cropPanYSeekBar.isEnabled = enabled && crop.zoom > 1f
        resetCropButton.isEnabled = enabled && crop != SceneCropPolicy.DEFAULT
        updateCropSummary(crop)
        bindingCropControls = false
    }

    private fun createCropSeekBar(maximum: Int, initialProgress: Int): SeekBar {
        return SeekBar(this).apply {
            max = maximum
            progress = initialProgress
            isEnabled = false
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar) {
                    if (cropGestureStartSnapshot == null) {
                        cropGestureStartSnapshot = captureLayoutSnapshot()
                    }
                }

                override fun onProgressChanged(
                    seekBar: SeekBar,
                    progress: Int,
                    fromUser: Boolean
                ) {
                    if (fromUser && !bindingCropControls) updateSelectedCropFromControls()
                }

                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    commitCropGesture()
                }
            })
        }
    }

    private fun cropControlRow(title: String, seekBar: SeekBar): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label(title, 10f, Color.rgb(170, 177, 190)),
                LinearLayout.LayoutParams(dp(58), dp(32)))
            addView(seekBar, LinearLayout.LayoutParams(0, dp(32), 1f))
        }

    private fun updateCropSummary(cropInput: SceneCropState) {
        val crop = SceneCropPolicy.clamp(cropInput)
        cropSummaryLabel.text = "Encuadre: ${"%.1f".format(java.util.Locale.US, crop.zoom)}× · X ${(crop.panX * 100).roundToInt()} · Y ${(crop.panY * 100).roundToInt()}"
    }

    private fun updateSelectedCropFromControls() {
        val selected = layers.firstOrNull { it.stream.sourceId == selectedLayerId } ?: return
        val current = (selected.frame.tag as? SceneLayerLayout) ?: selected.layout
        if (current.locked) return
        val crop = SceneCropPolicy.clamp(
            SceneCropState(
                zoom = 1f + cropZoomSeekBar.progress.coerceIn(0, 200) / 100f,
                panX = (cropPanXSeekBar.progress.coerceIn(0, 200) - 100) / 100f,
                panY = (cropPanYSeekBar.progress.coerceIn(0, 200) - 100) / 100f
            )
        )
        val updated = SceneLayoutPolicy.clamp(current.copy(crop = crop))
        selected.frame.tag = updated
        selected.cropTransformation.update(updated.crop)
        bindCropControls(updated)
        if (broadcastActive) {
            queueLiveLayerLayoutUpdate(selected, updated)
            updateLiveLayerChrome()
        }
    }

    private fun commitCropGesture() {
        val before = cropGestureStartSnapshot ?: return
        cropGestureStartSnapshot = null
        layoutHistory.record(before, captureLayoutSnapshot())
        persistLayouts()
        updateHistoryButtons()
        flushPendingLiveLayerUpdates()
    }

    private fun resetSelectedLayerCrop() {
        val selected = layers.firstOrNull { it.stream.sourceId == selectedLayerId } ?: return
        val current = (selected.frame.tag as? SceneLayerLayout) ?: selected.layout
        if (current.locked || current.crop == SceneCropPolicy.DEFAULT) return
        val before = captureLayoutSnapshot()
        val updated = SceneLayoutPolicy.clamp(current.copy(crop = SceneCropPolicy.DEFAULT))
        selected.frame.tag = updated
        selected.cropTransformation.update(updated.crop)
        bindCropControls(updated)
        layoutHistory.record(before, captureLayoutSnapshot())
        persistLayouts()
        updateHistoryButtons()
        if (broadcastActive) {
            queueLiveLayerLayoutUpdate(selected, updated)
            flushPendingLiveLayerUpdates()
            updateLiveLayerChrome()
        }
    }

    private fun rotateSelectedLayer() {
        val selected = layers.firstOrNull { it.stream.sourceId == selectedLayerId } ?: return
        val current = (selected.frame.tag as? SceneLayerLayout) ?: selected.layout
        if (current.locked) return
        val before = captureLayoutSnapshot()
        val updated = SceneLayoutPolicy.rotateAroundCenter(
            current,
            current.rotationDegrees + 90
        )
        selected.frame.tag = updated
        applyLayerLayout(selected.frame, updated)
        layoutHistory.record(before, captureLayoutSnapshot())
        persistLayouts()
        updateHistoryButtons()
        if (broadcastActive) {
            queueLiveLayerLayoutUpdate(selected, updated)
            updateLiveLayerChrome()
        }
    }

    private fun commitOpacityGesture() {
        val before = opacityGestureStartSnapshot ?: return
        opacityGestureStartSnapshot = null
        layoutHistory.record(before, captureLayoutSnapshot())
        persistLayouts()
        updateHistoryButtons()
    }

    private fun queueLiveLayerLayoutUpdate(layer: VideoLayer, layout: SceneLayerLayout) {
        if (!broadcastActive) return
        pendingLiveLayouts[layer.stream.sourceId] = layout
        if (!liveLayoutDispatchScheduled) {
            liveLayoutDispatchScheduled = true
            serviceStatusHandler.postDelayed(liveLayoutDispatch, 60L)
        }
    }

    private fun toggleSelectedLayerVisibility() {
        val selected = layers.firstOrNull { it.stream.sourceId == selectedLayerId } ?: return
        val before = captureLayoutSnapshot()
        val current = (selected.frame.tag as? SceneLayerLayout) ?: selected.layout
        val updated = SceneLayoutPolicy.clamp(current.copy(visible = !current.visible))
        selected.frame.tag = updated
        applyLayerVisibility(selected, updated)
        layoutHistory.record(before, captureLayoutSnapshot())
        persistLayouts()
        updateHistoryButtons()
        if (broadcastActive) {
            queueLiveLayerLayoutUpdate(selected, updated)
            updateLiveLayerChrome()
        }
    }

    private fun applyLayerVisibility(layer: VideoLayer, layout: SceneLayerLayout) {
        // Keep the frame and labels interactive so a hidden layer can be selected
        // and shown again; only hide the decoded picture in the editor preview.
        layer.playerView.alpha = layout.opacity
        layer.playerView.visibility = if (layout.visible) View.VISIBLE else View.INVISIBLE
    }

    private fun toggleSelectedLayerLock() {
        val selected = layers.firstOrNull { it.stream.sourceId == selectedLayerId } ?: return
        val before = captureLayoutSnapshot()
        val current = (selected.frame.tag as? SceneLayerLayout) ?: selected.layout
        selected.frame.tag = SceneLayoutPolicy.clamp(current.copy(locked = !current.locked))
        layoutHistory.record(before, captureLayoutSnapshot())
        persistLayouts()
        updateHistoryButtons()
        if (broadcastActive) updateLiveLayerChrome()
    }

    private fun undoSceneLayout() {
        val previous = layoutHistory.undo(captureLayoutSnapshot()) ?: return
        applyLayoutSnapshot(previous)
    }

    private fun redoSceneLayout() {
        val next = layoutHistory.redo(captureLayoutSnapshot()) ?: return
        applyLayoutSnapshot(next)
    }

    private fun applyLayoutSnapshot(snapshot: Map<String, SceneLayerLayout>) {
        layers.forEach { layer ->
            val stored = snapshot[layer.stream.sourceId] ?: return@forEach
            val layout = SceneLayoutPolicy.clamp(stored)
            layer.frame.tag = layout
            applyLayerLayout(layer.frame, layout)
            applyLayerVisibility(layer, layout)
            layer.cropTransformation.update(layout.crop)
        }

        val orderedLayers = layers.sortedBy { layer ->
            snapshot[layer.stream.sourceId]?.z ?: canvas.indexOfChild(layer.frame)
        }
        orderedLayers.forEach { layer ->
            canvas.removeView(layer.frame)
            canvas.addView(layer.frame)
        }
        synchronizeLayerStack()

        if (broadcastActive) {
            layers.forEach { layer ->
                val layout = (layer.frame.tag as? SceneLayerLayout) ?: return@forEach
                pendingLiveLayouts[layer.stream.sourceId] = layout
            }
            flushPendingLiveLayerUpdates()
        }
        persistLayouts()
        updateHistoryButtons()
    }

    private fun updateLayer(layer: VideoLayer, x: Float, y: Float, width: Float) {
        val orderedLayers = layers.sortedBy { canvas.indexOfChild(it.frame) }
        val layerZ = orderedLayers.indexOf(layer).coerceAtLeast(0)
        val previous = (layer.frame.tag as? SceneLayerLayout) ?: layer.layout
        val layout = SceneLayoutPolicy.clamp(
            previous.copy(x = x, y = y, width = width, z = layerZ)
        )
        layer.frame.tag = layout
        applyLayerLayout(layer.frame, layout)
        if (broadcastActive && layer.player == null) {
            queueLiveLayerLayoutUpdate(layer, layout)
        }
    }

    private fun updateLiveLayerChrome() {
        layers.forEach { layer ->
            val selected = layer.stream.sourceId == selectedLiveLayerId
            layer.frame.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.TRANSPARENT)
                setStroke(
                    dp(if (selected) 2 else 1),
                    if (selected) Color.rgb(72, 207, 231) else Color.rgb(108, 120, 139)
                )
                cornerRadius = dp(3).toFloat()
            }
            val layout = (layer.frame.tag as? SceneLayerLayout) ?: layer.layout
            layer.stateLabel.text = when {
                !layout.visible -> if (selected) "SELECCIONADA · OCULTA" else "OCULTA"
                selected && layout.locked -> "SELECCIONADA · BLOQUEADA"
                selected -> "SELECCIONADA · arrastra / pellizca"
                else -> "EN DIRECTO"
            }
            layer.stateLabel.setTextColor(
                if (selected) Color.rgb(72, 207, 231) else Color.WHITE
            )
        }
    }

    private fun sendLiveLayerLayoutUpdate(sourceId: String, layout: SceneLayerLayout) {
        if (!broadcastActive) return
        val intent = Intent(this, SceneBroadcastService::class.java).apply {
            action = SceneBroadcastService.ACTION_UPDATE_LAYER
            putExtra(SceneBroadcastService.EXTRA_LAYER_SOURCE_ID, sourceId)
            putExtra(SceneBroadcastService.EXTRA_LAYER_X, layout.x)
            putExtra(SceneBroadcastService.EXTRA_LAYER_Y, layout.y)
            putExtra(SceneBroadcastService.EXTRA_LAYER_WIDTH, layout.width)
            putExtra(SceneBroadcastService.EXTRA_LAYER_VISIBLE, layout.visible)
            putExtra(SceneBroadcastService.EXTRA_LAYER_OPACITY, layout.opacity)
            putExtra(SceneBroadcastService.EXTRA_LAYER_ROTATION, layout.rotationDegrees)
            putExtra(SceneBroadcastService.EXTRA_LAYER_CROP_ZOOM, layout.crop.zoom)
            putExtra(SceneBroadcastService.EXTRA_LAYER_CROP_PAN_X, layout.crop.panX)
            putExtra(SceneBroadcastService.EXTRA_LAYER_CROP_PAN_Y, layout.crop.panY)
        }
        runCatching { startService(intent) }
    }

    private fun flushPendingLiveLayerUpdates() {
        serviceStatusHandler.removeCallbacks(liveLayoutDispatch)
        liveLayoutDispatchScheduled = false
        val updates = pendingLiveLayouts.toMap()
        pendingLiveLayouts.clear()
        updates.forEach { (sourceId, layout) -> sendLiveLayerLayoutUpdate(sourceId, layout) }
    }

    private fun applyLayerLayout(frame: FrameLayout, layout: SceneLayerLayout) {
        val canvasWidth = canvas.width
        val canvasHeight = canvas.height
        if (canvasWidth <= 0 || canvasHeight <= 0) return

        val bounds = SceneLayoutPolicy.bounds(layout)
        val width = (canvasWidth * bounds.width).roundToInt().coerceAtLeast(1)
        val height = (canvasHeight * bounds.height).roundToInt().coerceAtLeast(1)
        val params = FrameLayout.LayoutParams(width, height)
        params.leftMargin = (canvasWidth * layout.x).roundToInt()
        params.topMargin = (canvasHeight * layout.y).roundToInt()
        frame.layoutParams = params

        // The player keeps native landscape dimensions and rotates around its
        // center inside the portrait/landscape destination rectangle.
        val playerView = frame.getChildAt(0) as? PlayerView ?: return
        val sourceWidth = (canvasWidth * layout.width).roundToInt().coerceAtLeast(1)
        val sourceHeight = (canvasHeight * layout.width).roundToInt().coerceAtLeast(1)
        playerView.rotation = layout.rotationDegrees.toFloat()
        playerView.layoutParams = FrameLayout.LayoutParams(
            sourceWidth,
            sourceHeight,
            Gravity.CENTER
        )
    }

    private fun loadLayout(sourceId: String): SceneLayerLayout? {
        val root = runCatching { JSONObject(prefs.getString("layouts", "{}") ?: "{}") }.getOrNull()
            ?: return null
        val item = root.optJSONObject(sourceId) ?: return null
        return SceneLayerLayout(
            x = item.optDouble("x", 0.0).toFloat(),
            y = item.optDouble("y", 0.0).toFloat(),
            width = item.optDouble("width", 0.30).toFloat(),
            z = item.optInt("z", 0),
            locked = item.optBoolean("locked", false),
            visible = item.optBoolean("visible", true),
            opacity = item.optDouble("opacity", 1.0).toFloat(),
            rotationDegrees = item.optInt("rotationDegrees", 0),
            crop = SceneCropState(
                zoom = item.optDouble("cropZoom", 1.0).toFloat(),
                panX = item.optDouble("cropPanX", 0.0).toFloat(),
                panY = item.optDouble("cropPanY", 0.0).toFloat()
            )
        )
    }

    private fun persistLayouts() {
        val root = JSONObject()
        val orderedLayers = layers.sortedBy { canvas.indexOfChild(it.frame) }
        layers.forEach { layer ->
            val layerZ = orderedLayers.indexOf(layer).coerceAtLeast(0)
            val layout = (layer.frame.tag as? SceneLayerLayout)
                ?: SceneLayerLayout(x = 0f, y = 0f, width = 1f, z = layerZ)
            root.put(layer.stream.sourceId, JSONObject()
                .put("x", layout.x)
                .put("y", layout.y)
                .put("width", layout.width)
                .put("z", layerZ)
                .put("locked", layout.locked)
                .put("visible", layout.visible)
                .put("opacity", layout.opacity)
                .put("rotationDegrees", layout.rotationDegrees)
                .put("cropZoom", layout.crop.zoom)
                .put("cropPanX", layout.crop.panX)
                .put("cropPanY", layout.crop.panY))
        }
        prefs.edit().putString("layouts", root.toString()).apply()
    }


    private fun readScenePresets(): List<ScenePreset>? {
        val raw = prefs.getString(presetLibraryKey, null) ?: return emptyList()
        return runCatching { ScenePresetStore.decode(raw) }.getOrNull()
    }

    private fun currentPresetLayers(): List<ScenePresetLayer> {
        val snapshot = captureLayoutSnapshot()
        return layers.map { layer ->
            ScenePresetLayer(
                sourceId = layer.stream.sourceId,
                kind = layer.stream.kind,
                displayName = layer.stream.displayName,
                layout = snapshot[layer.stream.sourceId]
                    ?: (layer.frame.tag as? SceneLayerLayout)
                    ?: layer.layout
            )
        }
    }

    private fun resolveCurrentCanvasCompositions(previous: ScenePreset? = null): List<SceneCanvasComposition> {
        val activePresetId = prefs.getString(presetActiveIdKey, "").orEmpty()
        val activePreset = previous ?: readScenePresets()?.firstOrNull { it.id == activePresetId }
        val stored = prefs.getString(canvasCompositionsKey, null)
            ?.let { raw -> runCatching { ScenePresetStore.decodeCanvasCompositionsJson(raw) }.getOrNull() }
        val context = ScenePreset(
            id = activePreset?.id ?: "live-session",
            name = activePreset?.name ?: "En vivo",
            updatedAtEpochMillis = System.currentTimeMillis(),
            layers = currentPresetLayers(),
            microphoneVolumePercent = prefs.getInt("volume_microphone", 100).coerceIn(0, 100),
            systemAudioVolumePercent = prefs.getInt("volume_system_audio", 100).coerceIn(0, 100),
            canvasCompositions = stored ?: activePreset?.canvasCompositions.orEmpty()
        )
        return ScenePresetStore.completeCanvasCompositions(context, activePreset).canvasCompositions
    }

    private fun persistCanvasCompositions(compositions: List<SceneCanvasComposition>) {
        val safe = compositions.map { SceneCanvasCompositionPolicy.clamp(it) }
        val encoded = ScenePresetStore.encodeCanvasCompositionsJson(safe)
        prefs.edit().putString(canvasCompositionsKey, encoded).apply()

        val existing = readScenePresets()
        if (existing == null) {
            status.text = "Composición guardada para esta sesión; la biblioteca de escenas necesita revisión."
            return
        }
        val activeId = prefs.getString(presetActiveIdKey, "").orEmpty()
        val active = existing.firstOrNull { it.id == activeId }
        if (active != null) {
            val updatedPreset = active.copy(
                updatedAtEpochMillis = System.currentTimeMillis(),
                layers = currentPresetLayers(),
                canvasCompositions = safe
            )
            val updated = runCatching { ScenePresetStore.upsert(existing, updatedPreset) }
                .getOrElse {
                    status.text = it.message ?: "No se pudo actualizar la escena."
                    return
                }
            prefs.edit().putString(presetLibraryKey, ScenePresetStore.encode(updated)).apply()
            updateScenePresetButtons()
        }
        status.text = "Composición vertical 9:16 guardada sin modificar el lienzo horizontal."
    }

    private fun showVerticalCanvasEditor() {
        if (layers.isEmpty()) {
            status.text = "Activa al menos una fuente de vídeo antes de editar el lienzo vertical."
            return
        }
        if (broadcastActive || pendingBroadcastStart != null) {
            status.text = "Detén la emisión para cambiar y guardar la composición vertical."
            return
        }

        val activePresetId = prefs.getString(presetActiveIdKey, "").orEmpty()
        val activePreset = readScenePresets()?.firstOrNull { it.id == activePresetId }
        val current = resolveCurrentCanvasCompositions(activePreset)
        var composition = current.first { it.profile == SceneCanvasProfile.PORTRAIT_9_16 }
        var selectedSourceId = composition.layers.sortedBy { it.z }.first().sourceId
        var binding = false

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(4))
        }
        root.addView(label(
            "Lienzo vertical independiente · 9:16",
            13f,
            Color.rgb(72, 207, 231)
        ))
        root.addView(label(
            "Estos cambios solo afectan al destino vertical. El encuadre horizontal permanece separado.",
            10f,
            Color.rgb(155, 165, 180)
        ).apply { setPadding(0, dp(3), 0, dp(8)) })

        val previewWidth = dp(126)
        val previewHeight = dp(224)
        val preview = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.rgb(7, 10, 15))
                setStroke(dp(1), Color.rgb(72, 207, 231))
                cornerRadius = dp(5).toFloat()
            }
            clipChildren = true
        }
        val previewRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addView(preview, LinearLayout.LayoutParams(previewWidth, previewHeight))
        }
        root.addView(previewRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, previewHeight + dp(8)
        ))
        root.addView(label(
            "Esquema de distribución de capas; no reproduce el vídeo.",
            9f,
            Color.rgb(145, 154, 170)
        ))

        root.addView(label("Capa que vas a editar", 11f, Color.rgb(170, 177, 190)))
        val sourcePicker = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@SceneEditorActivity,
                android.R.layout.simple_spinner_item,
                composition.layers.sortedBy { it.z }.map { it.displayName }
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        }
        root.addView(sourcePicker, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(42)
        ))

        fun selectedLayer(): SceneCanvasLayerLayout =
            composition.layers.first { it.sourceId == selectedSourceId }

        fun redrawPreview() {
            preview.removeAllViews()
            composition.layers.sortedBy { it.z }.forEach { layer ->
                val frame = FrameLayout(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        setColor(
                            if (layer.kind == "window") Color.rgb(32, 105, 145)
                            else Color.rgb(156, 112, 42)
                        )
                        setStroke(
                            dp(1),
                            if (layer.sourceId == selectedSourceId) Color.WHITE
                            else Color.rgb(145, 160, 180)
                        )
                    }
                    alpha = layer.opacity
                    visibility = if (layer.visible) View.VISIBLE else View.INVISIBLE
                }
                val text = TextView(this).apply {
                    this.text = layer.displayName.take(20) +
                        if (layer.rotationDegrees != 0) " · ${layer.rotationDegrees}°" else ""
                    setTextColor(Color.WHITE)
                    textSize = 9f
                    gravity = Gravity.CENTER
                    setPadding(dp(2), dp(2), dp(2), dp(2))
                    maxLines = 2
                    rotation = layer.rotationDegrees.toFloat()
                }
                frame.addView(text, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                ))
                val width = (previewWidth * layer.width).roundToInt().coerceAtLeast(1)
                val height = (previewHeight * layer.height).roundToInt().coerceAtLeast(1)
                val params = FrameLayout.LayoutParams(width, height)
                params.leftMargin = (previewWidth * layer.x).roundToInt()
                params.topMargin = (previewHeight * layer.y).roundToInt()
                preview.addView(frame, params)
            }
        }

        lateinit var xSeek: SeekBar
        lateinit var ySeek: SeekBar
        lateinit var widthSeek: SeekBar
        lateinit var heightSeek: SeekBar
        lateinit var opacitySeek: SeekBar
        lateinit var zoomSeek: SeekBar
        lateinit var panXSeek: SeekBar
        lateinit var panYSeek: SeekBar
        val sliderRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(sliderRows)

        fun createSlider(caption: String): SeekBar {
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            line.addView(label(caption, 10f, Color.rgb(170, 177, 190)),
                LinearLayout.LayoutParams(dp(76), dp(34)))
            val seek = SeekBar(this).apply { max = 100 }
            line.addView(seek, LinearLayout.LayoutParams(0, dp(34), 1f))
            sliderRows.addView(line)
            return seek
        }
        xSeek = createSlider("Posición X")
        ySeek = createSlider("Posición Y")
        widthSeek = createSlider("Ancho")
        heightSeek = createSlider("Alto")
        opacitySeek = createSlider("Opacidad")
        zoomSeek = createSlider("Zoom")
        panXSeek = createSlider("Pan X")
        panYSeek = createSlider("Pan Y")

        lateinit var lockButton: Button
        lateinit var visibilityButton: Button
        lateinit var refreshEditor: () -> Unit
        val updateLayer: (SceneCanvasLayerLayout, Boolean) -> Unit = { updated, allowLockedChange ->
            val previous = selectedLayer()
            if (previous.locked && !allowLockedChange) {
                Unit
            } else {
                composition = SceneCanvasCompositionPolicy.clamp(
                    composition.copy(layers = composition.layers.map {
                        if (it.sourceId == updated.sourceId) updated else it
                    })
                )
                refreshEditor()
            }
        }

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val rotationButton = Button(this).apply {
            text = "Girar 90°"
            setOnClickListener {
                val layer = selectedLayer()
                if (!layer.locked) updateLayer(layer.copy(rotationDegrees = (layer.rotationDegrees + 90) % 360), false)
            }
        }
        visibilityButton = Button(this).apply {
            setOnClickListener {
                val layer = selectedLayer()
                if (!layer.locked) updateLayer(layer.copy(visible = !layer.visible), false)
            }
        }
        lockButton = Button(this).apply {
            setOnClickListener {
                val layer = selectedLayer()
                updateLayer(layer.copy(locked = !layer.locked), true)
            }
        }
        actionRow.addView(rotationButton, LinearLayout.LayoutParams(0, dp(40), 1f))
        actionRow.addView(visibilityButton, LinearLayout.LayoutParams(0, dp(40), 1f))
        actionRow.addView(lockButton, LinearLayout.LayoutParams(0, dp(40), 1f))
        root.addView(actionRow)

        refreshEditor = {
            binding = true
            val layer = selectedLayer()
            xSeek.progress = (layer.x * 100f).roundToInt().coerceIn(0, 100)
            ySeek.progress = (layer.y * 100f).roundToInt().coerceIn(0, 100)
            widthSeek.progress = (((layer.width - 0.06f) / 0.94f) * 100f).roundToInt().coerceIn(0, 100)
            heightSeek.progress = (((layer.height - 0.06f) / 0.94f) * 100f).roundToInt().coerceIn(0, 100)
            opacitySeek.progress = (layer.opacity * 100f).roundToInt().coerceIn(0, 100)
            zoomSeek.progress = (((layer.crop.zoom - 1f) / 2f) * 100f).roundToInt().coerceIn(0, 100)
            panXSeek.progress = ((layer.crop.panX + 1f) * 50f).roundToInt().coerceIn(0, 100)
            panYSeek.progress = ((layer.crop.panY + 1f) * 50f).roundToInt().coerceIn(0, 100)
            listOf(xSeek, ySeek, widthSeek, heightSeek, opacitySeek, zoomSeek, panXSeek, panYSeek)
                .forEach { it.isEnabled = !layer.locked }
            visibilityButton.text = if (layer.visible) "Ocultar" else "Mostrar"
            visibilityButton.isEnabled = !layer.locked
            rotationButton.isEnabled = !layer.locked
            lockButton.text = if (layer.locked) "Desbloquear" else "Bloquear"
            binding = false
            redrawPreview()
        }

        fun bindSeek(seek: SeekBar, transform: (SceneCanvasLayerLayout, Int) -> SceneCanvasLayerLayout) {
            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (binding || !fromUser) return
                    updateLayer(transform(selectedLayer(), progress), false)
                }
                override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
            })
        }

        bindSeek(xSeek) { layer, progress -> layer.copy(x = progress / 100f) }
        bindSeek(ySeek) { layer, progress -> layer.copy(y = progress / 100f) }
        bindSeek(widthSeek) { layer, progress -> layer.copy(width = 0.06f + progress / 100f * 0.94f) }
        bindSeek(heightSeek) { layer, progress -> layer.copy(height = 0.06f + progress / 100f * 0.94f) }
        bindSeek(opacitySeek) { layer, progress -> layer.copy(opacity = progress / 100f) }
        bindSeek(zoomSeek) { layer, progress ->
            layer.copy(crop = SceneCropPolicy.clamp(layer.crop.copy(zoom = 1f + progress / 50f)))
        }
        bindSeek(panXSeek) { layer, progress ->
            layer.copy(crop = SceneCropPolicy.clamp(layer.crop.copy(panX = (progress - 50) / 50f)))
        }
        bindSeek(panYSeek) { layer, progress ->
            layer.copy(crop = SceneCropPolicy.clamp(layer.crop.copy(panY = (progress - 50) / 50f)))
        }

        sourcePicker.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedSourceId = composition.layers.sortedBy { it.z }.getOrNull(position)?.sourceId
                    ?: return
                refreshEditor()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        refreshEditor()
        val scroll = ScrollView(this).apply { addView(root) }
        AlertDialog.Builder(this)
            .setTitle("Editar lienzo vertical")
            .setView(scroll)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar composición") { _, _ ->
                val saved = current.map { existing ->
                    if (existing.profile == SceneCanvasProfile.PORTRAIT_9_16) composition else existing
                }
                persistCanvasCompositions(saved)
            }
            .show()
    }

    private fun shareDiagnosticsHistory() {
        val file = File(filesDir, SceneDiagnosticsHistoryStore.FILE_RELATIVE_PATH)
        if (!file.exists() || file.length() == 0L) {
            Toast.makeText(this, "No hay un registro guardado. Realiza primero una prueba.", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(
                this,
                packageName + ".diagnostics.provider",
                file
            )
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "MultiLike Studio · registro de rendimiento")
                putExtra(Intent.EXTRA_TEXT, "Registro local de rendimiento de MultiLike Studio.")
                clipData = ClipData.newUri(contentResolver, "MultiLike performance log", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(sendIntent, "Compartir registro de rendimiento"))
        }.onFailure {
            Toast.makeText(this, "No se pudo compartir el registro de rendimiento.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateScenePresetButtons() {
        val canEdit = canEditHorizontalLayout()
        if (::saveSceneButton.isInitialized) saveSceneButton.isEnabled = layers.isNotEmpty() && canEdit
        if (::manageScenesButton.isInitialized) {
            manageScenesButton.isEnabled = readScenePresets()?.isNotEmpty() == true && canEdit
        }
        if (::editVerticalCanvasButton.isInitialized) {
            editVerticalCanvasButton.isEnabled = layers.isNotEmpty() &&
                !broadcastActive && pendingBroadcastStart == null
        }
        if (::tikTokOutputButton.isInitialized) {
            tikTokOutputButton.isEnabled = layers.isNotEmpty() && !loading
        }
    }

    private fun openTikTokOutput() {
        if (loading || layers.isEmpty()) {
            status.text = "Primero conecta y activa la ventana del juego o la webcam."
            return
        }
        persistLayouts()
        val compositions = runCatching { resolveCurrentCanvasCompositions() }.getOrElse {
            status.text = it.message ?: "No se pudo preparar la composición vertical."
            return
        }
        persistCanvasCompositions(compositions)
        releaseLayers()
        status.text = "Abriendo la salida vertical para TikTok…"
        startActivity(Intent(this, TikTokOutputActivity::class.java))
    }

    private fun showSaveSceneDialog() {
        if (layers.isEmpty()) {
            status.text = "Activa al menos una fuente de vídeo antes de guardar una escena."
            return
        }
        val stored = readScenePresets()
        if (stored == null) {
            status.text = "La biblioteca está dañada o usa una versión incompatible. No se modificó."
            return
        }
        val input = EditText(this).apply {
            hint = "Nombre de la escena"
            setSingleLine(true)
            setText("Escena " + (stored.size + 1))
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Guardar escena actual")
            .setMessage("Se guardarán las capas, sus transformaciones y los niveles de audio.")
            .setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ ->
                saveNamedScene(input.text?.toString().orEmpty())
            }
            .show()
    }

    private fun saveNamedScene(rawName: String) {
        if (layers.isEmpty()) return
        val name = runCatching { ScenePresetStore.normalizeName(rawName) }
            .getOrElse {
                status.text = it.message ?: "Nombre de escena no válido."
                return
            }
        val existing = readScenePresets()
        if (existing == null) {
            status.text = "La biblioteca está dañada o usa una versión incompatible. No se modificó."
            return
        }
        val collision = existing.firstOrNull { it.name.equals(name, ignoreCase = true) }
        if (collision != null) {
            AlertDialog.Builder(this)
                .setTitle("Reemplazar escena guardada")
                .setMessage("Ya existe «" + collision.name + "». ¿Quieres reemplazarla con el encuadre actual?")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Reemplazar") { _, _ ->
                    writeCurrentScenePreset(name, collision.id, existing)
                }
                .show()
            return
        }
        if (existing.size >= ScenePresetStore.MAX_PRESETS) {
            status.text = "Límite alcanzado: elimina una escena antes de guardar otra."
            return
        }
        writeCurrentScenePreset(name, UUID.randomUUID().toString(), existing)
    }

    private fun writeCurrentScenePreset(name: String, id: String, existing: List<ScenePreset>) {
        val snapshot = captureLayoutSnapshot()
        val preset = ScenePreset(
            id = id,
            name = name,
            updatedAtEpochMillis = System.currentTimeMillis(),
            layers = layers.map { layer ->
                ScenePresetLayer(
                    sourceId = layer.stream.sourceId,
                    kind = layer.stream.kind,
                    displayName = layer.stream.displayName,
                    layout = snapshot[layer.stream.sourceId]
                        ?: (layer.frame.tag as? SceneLayerLayout)
                        ?: layer.layout
                )
            },
            microphoneVolumePercent = prefs.getInt("volume_microphone", 100).coerceIn(0, 100),
            systemAudioVolumePercent = prefs.getInt("volume_system_audio", 100).coerceIn(0, 100),
            canvasCompositions = resolveCurrentCanvasCompositions(existing.firstOrNull { it.id == id })
        )
        val updated = runCatching { ScenePresetStore.upsert(existing, preset) }
            .getOrElse {
                status.text = it.message ?: "No se pudo guardar la escena."
                return
            }
        runCatching {
            prefs.edit()
                .putString(presetLibraryKey, ScenePresetStore.encode(updated))
                .putString(presetActiveIdKey, preset.id)
                .apply()
        }.onSuccess {
            updateScenePresetButtons()
            status.text = "Escena «" + name + "» guardada en este teléfono."
        }.onFailure {
            status.text = "No se pudo guardar la escena: " + (it.message ?: "error")
        }
    }

    private fun showSavedScenesDialog() {
        val presets = readScenePresets()
        if (presets == null) {
            status.text = "La biblioteca está dañada o usa una versión incompatible. No se modificó."
            return
        }
        if (presets.isEmpty()) {
            status.text = "Todavía no hay escenas guardadas."
            updateScenePresetButtons()
            return
        }
        val ordered = presets.sortedByDescending { it.updatedAtEpochMillis }
        AlertDialog.Builder(this)
            .setTitle("Escenas guardadas")
            .setItems(ordered.map { it.name }.toTypedArray()) { _, index ->
                showScenePresetActions(ordered[index])
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun showScenePresetActions(preset: ScenePreset) {
        val actions = arrayOf("Cargar en el lienzo", "Actualizar desde el lienzo actual", "Eliminar")
        AlertDialog.Builder(this)
            .setTitle(preset.name)
            .setItems(actions) { _, index ->
                when (index) {
                    0 -> loadScenePreset(preset)
                    1 -> confirmUpdateScenePreset(preset)
                    2 -> confirmDeleteScenePreset(preset)
                }
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun confirmUpdateScenePreset(preset: ScenePreset) {
        AlertDialog.Builder(this)
            .setTitle("Actualizar «" + preset.name + "»")
            .setMessage("La escena guardada se reemplazará con las capas y niveles actuales.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Actualizar") { _, _ ->
                val current = readScenePresets()
                if (current == null) {
                    status.text = "No se pudo leer la biblioteca de escenas."
                    return@setPositiveButton
                }
                val existing = current.firstOrNull { it.id == preset.id } ?: return@setPositiveButton
                writeCurrentScenePreset(existing.name, existing.id, current)
            }
            .show()
    }

    private fun confirmDeleteScenePreset(preset: ScenePreset) {
        AlertDialog.Builder(this)
            .setTitle("Eliminar «" + preset.name + "»")
            .setMessage("Esta acción elimina la copia guardada de este teléfono. No cambia el lienzo actual.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Eliminar") { _, _ ->
                val current = readScenePresets()
                if (current == null) {
                    status.text = "No se pudo leer la biblioteca de escenas."
                    return@setPositiveButton
                }
                val updated = ScenePresetStore.delete(current, preset.id)
                prefs.edit().putString(presetLibraryKey, ScenePresetStore.encode(updated)).apply()
                if (prefs.getString(presetActiveIdKey, null) == preset.id) {
                    prefs.edit()
                        .remove(presetActiveIdKey)
                        .remove(canvasCompositionsKey)
                        .apply()
                }
                updateScenePresetButtons()
                status.text = "Escena «" + preset.name + "» eliminada."
            }
            .show()
    }

    private fun loadScenePreset(preset: ScenePreset) {
        if (layers.isEmpty()) {
            status.text = "Activa primero las fuentes usadas por esta escena."
            return
        }
        val resolved = ScenePresetStore.resolveLayouts(
            preset.layers,
            layers.map { ScenePresetActiveLayer(it.stream.sourceId, it.stream.kind) }
        )
        if (resolved.isEmpty()) {
            status.text = "No hay fuentes compatibles con «" + preset.name + "». Activa su juego/ventana o webcam."
            return
        }

        val before = captureLayoutSnapshot()
        layers.forEach { layer ->
            val layout = resolved[layer.stream.sourceId] ?: return@forEach
            val safe = SceneLayoutPolicy.clamp(layout)
            layer.frame.tag = safe
            applyLayerLayout(layer.frame, safe)
            applyLayerVisibility(layer, safe)
            layer.cropTransformation.update(safe.crop)
        }
        val ordered = layers.sortedWith(
            compareBy<VideoLayer> {
                (it.frame.tag as? SceneLayerLayout)?.z ?: canvas.indexOfChild(it.frame)
            }.thenBy { canvas.indexOfChild(it.frame) }
        )
        ordered.forEach { layer ->
            canvas.removeView(layer.frame)
            canvas.addView(layer.frame)
        }
        synchronizeLayerStack()
        layoutHistory.record(before, captureLayoutSnapshot())
        persistLayouts()

        val presetCompositions = ScenePresetStore.completeCanvasCompositions(preset).canvasCompositions
        prefs.edit()
            .putInt("volume_microphone", preset.microphoneVolumePercent)
            .putInt("volume_system_audio", preset.systemAudioVolumePercent)
            .putString(presetActiveIdKey, preset.id)
            .putString(canvasCompositionsKey, ScenePresetStore.encodeCanvasCompositionsJson(presetCompositions))
            .apply()
        renderAudioControls(activeAudioStreams)
        if (broadcastActive) {
            updateLiveAudioVolume("microphone", preset.microphoneVolumePercent)
            updateLiveAudioVolume("system_audio", preset.systemAudioVolumePercent)
            layers.forEach { layer ->
                val layout = (layer.frame.tag as? SceneLayerLayout) ?: return@forEach
                queueLiveLayerLayoutUpdate(layer, layout)
            }
            flushPendingLiveLayerUpdates()
            updateLiveLayerChrome()
        }
        updateHistoryButtons()
        updateSelectedLayerControls()
        val matched = resolved.size
        val total = preset.layers.size
        status.text = if (matched == total) {
            "Escena «" + preset.name + "» cargada."
        } else {
            "Escena «" + preset.name + "» cargada parcialmente: " + matched +
                " de " + total + " capas vinculadas; las demás conservaron su encuadre."
        }
    }

    private fun releaseLayers() {
        if (broadcastPreviewView != null) {
            removeBroadcastPreviewView(sendDetach = broadcastActive)
        }
        flushPendingLiveLayerUpdates()
        layers.forEach { layer ->
            layer.playerView.player = null
            layer.player?.let { player ->
                runCatching { player.stop() }
                runCatching { player.release() }
            }
            layer.player = null
            layer.frame.removeAllViews()
        }
        layers.clear()
        canvas.removeAllViews()
        selectedLayerId = null
        selectedLiveLayerId = null
        updateHistoryButtons()
        updateSelectedLayerControls()
        updateScenePresetButtons()
    }

    override fun onStart() {
        super.onStart()
        activityStarted = true
        val filter = IntentFilter().apply {
            addAction(SceneBroadcastService.ACTION_STATUS)
            addAction(SceneBroadcastService.ACTION_DIAGNOSTICS)
            addAction(SceneBroadcastService.ACTION_DIAGNOSTICS_HISTORY_STARTED)
            addAction(SceneBroadcastService.ACTION_DIAGNOSTICS_HISTORY_READY)
            addAction(SceneBroadcastService.ACTION_PREVIEW_READY)
            addAction(SceneBroadcastService.ACTION_PREVIEW_FAILED)
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(broadcastStatusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(broadcastStatusReceiver, filter)
        }
        statusReceiverRegistered = true
        broadcastActive = getSharedPreferences("scene-broadcast", MODE_PRIVATE)
            .getBoolean("active", false)
        val savedDiagnosticsLog = File(filesDir, SceneDiagnosticsHistoryStore.FILE_RELATIVE_PATH)
        exportDiagnosticsButton.isEnabled = !broadcastActive &&
            savedDiagnosticsLog.exists() && savedDiagnosticsLog.length() > 0L
        if (broadcastActive) {
            val storedProfile = getSharedPreferences("scene-broadcast", MODE_PRIVATE)
                .getString(SceneBroadcastService.PREF_PREVIEW_PROFILE, SceneCanvasProfile.LANDSCAPE_16_9.id)
            val profile = runCatching { SceneCanvasProfile.fromId(storedProfile.orEmpty()) }
                .getOrDefault(SceneCanvasProfile.LANDSCAPE_16_9)
            livePreviewProfile = profile
            if (profile == SceneCanvasProfile.PORTRAIT_9_16) {
                layers.forEach { it.frame.visibility = View.GONE }
            }
            updateScenePresetButtons()
            updateHistoryButtons()
            canvas.post { updateCanvasAspect(profile) }
            ensureBroadcastPreviewView()
            broadcastPreviewSurface?.let { surface ->
                val preview = broadcastPreviewView
                if (preview != null && preview.width > 0 && preview.height > 0) {
                    requestServicePreviewAttach(surface, preview.width, preview.height)
                }
            }
        } else {
            livePreviewProfile = SceneCanvasProfile.PORTRAIT_9_16
            layers.forEach { it.frame.visibility = View.VISIBLE }
            updateCanvasAspect(SceneCanvasProfile.PORTRAIT_9_16)
            removeBroadcastPreviewView(sendDetach = false)
            refreshScene()
        }
    }

    override fun onStop() {
        activityStarted = false
        if (pendingBroadcastStart != null && !broadcastActive) {
            pendingBroadcastStart = null
            removeBroadcastPreviewView(sendDetach = false)
        } else if (broadcastActive) {
            requestServicePreviewDetach()
        }
        clearDestinationCredentials()
        if (layers.isNotEmpty()) {
            persistLayouts()
            if (broadcastActive && layers.all { it.player == null }) {
                // Keep transparent move/resize handles; no RTSP preview decoders remain.
                removeBroadcastPreviewView(sendDetach = true)
            } else {
                // When not live, release off-screen RTSP preview decoders completely.
                releaseLayers()
            }
        }
        if (statusReceiverRegistered) {
            unregisterReceiver(broadcastStatusReceiver)
            statusReceiverRegistered = false
        }
        super.onStop()
    }

    override fun onDestroy() {
        screenActive = false
        activityStarted = false
        if (broadcastActive) requestServicePreviewDetach()
        removeBroadcastPreviewView(sendDetach = false)
        releaseLayers()
        serviceStatusHandler.removeCallbacks(serviceStatusPoll)
        serviceStatusHandler.removeCallbacks(captureHealthPoll)
        worker.shutdownNow()
        serviceStatusHandler.removeCallbacks(liveLayoutDispatch)
        pendingLiveLayouts.clear()
        super.onDestroy()
    }
}
