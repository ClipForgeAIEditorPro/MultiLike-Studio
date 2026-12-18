package com.streamstudio.lab

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.ViewGroup
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.library.rtmp.RtmpStream

class RtmpStudioActivity : Activity() {

    private var stream: RtmpStream? = null
    private var cameraSource: Camera2Source? = null
    private lateinit var preview: SurfaceView
    private lateinit var serverInput: EditText
    private lateinit var keyInput: EditText
    private lateinit var status: TextView
    private lateinit var bitrateStatus: TextView
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private lateinit var switchCameraButton: Button

    private val permissions = arrayOf(
        Manifest.permission.CAMERA,
        Manifest.permission.RECORD_AUDIO
    )

    private val connectChecker = object : ConnectChecker {
        override fun onConnectionStarted(url: String) {
            // The callback URL contains the private stream key; never display or log it.
            runOnUiThread { showStatus("Conectando al servidor…", COLOR_WARNING) }
        }
        override fun onConnectionSuccess() {
            runOnUiThread {
                showStatus("Conexión RTMP activa", COLOR_SUCCESS)
                setStreamingControls(true)
            }
        }
        override fun onConnectionFailed(reason: String) {
            // Error strings may include an endpoint. Keep UI diagnostics credential-safe.
            runOnUiThread {
                showStatus("No se pudo conectar. Revisa servidor, clave y conexión.", COLOR_ERROR)
                setStreamingControls(false)
                stopButton.isEnabled = stream?.isStreaming == true
            }
        }
        override fun onDisconnect() {
            runOnUiThread {
                showStatus("Desconectado del servidor", COLOR_MUTED)
                setStreamingControls(false)
            }
        }
        override fun onAuthError() {
            runOnUiThread {
                showStatus("Autenticación rechazada. Revisa la clave.", COLOR_ERROR)
                setStreamingControls(false)
                stopButton.isEnabled = stream?.isStreaming == true
            }
        }
        override fun onAuthSuccess() {
            runOnUiThread { showStatus("Autenticación aceptada", COLOR_SUCCESS) }
        }
        override fun onNewBitrate(bitrate: Long) {
            runOnUiThread {
                bitrateStatus.text = "Bitrate enviado: ${(bitrate / 1000L).coerceAtLeast(0)} kbps"
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun label(value: String, size: Float = 14f): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(COLOR_TEXT)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildInterface()
    }

    override fun onStart() {
        super.onStart()
        if (hasCapturePermissions()) initializeStream()
        else requestPermissions(permissions, PERMISSION_REQUEST)
    }

    private fun buildInterface() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(22), dp(18), dp(18))
            setBackgroundColor(COLOR_BACKGROUND)
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content)

        content.addView(label("MULTILIKE STUDIO", 13f).apply {
            setTextColor(COLOR_ACCENT)
        })
        content.addView(label("Estudio de emisión", 25f))
        content.addView(label("Cámara + micrófono · Un destino RTMP", 14f).apply {
            setTextColor(COLOR_MUTED)
        })

        val previewFrame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        preview = SurfaceView(this)
        previewFrame.addView(preview, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        content.addView(previewFrame, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(230)
        ).apply { topMargin = dp(18); bottomMargin = dp(14) })

        status = label("Solicitando permisos de cámara y micrófono…")
        content.addView(status)
        bitrateStatus = label("Bitrate enviado: —", 13f).apply { setTextColor(COLOR_MUTED) }
        content.addView(bitrateStatus)

        content.addView(label("Servidor RTMP / RTMPS").apply {
            setPadding(0, dp(18), 0, dp(4))
        })
        serverInput = EditText(this).apply {
            hint = "rtmp(s)://servidor/proveedor"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setTextColor(Color.WHITE)
            setHintTextColor(COLOR_HINT)
            setBackgroundTintList(ColorStateList.valueOf(COLOR_ACCENT))
            isSaveEnabled = false
        }
        content.addView(serverInput, fieldParams())

        content.addView(label("Clave de transmisión").apply {
            setPadding(0, dp(12), 0, dp(4))
        })
        keyInput = EditText(this).apply {
            hint = "Pega aquí tu clave privada"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            transformationMethod = PasswordTransformationMethod.getInstance()
            setTextColor(Color.WHITE)
            setHintTextColor(COLOR_HINT)
            setBackgroundTintList(ColorStateList.valueOf(COLOR_ACCENT))
            isSaveEnabled = false
        }
        content.addView(keyInput, fieldParams())

        content.addView(label("Perfil inicial: 720p · 30 FPS · H.264 + AAC", 12f).apply {
            setTextColor(COLOR_MUTED)
            setPadding(0, dp(12), 0, dp(4))
        })
        content.addView(label(
            "Mantén esta pantalla abierta durante la emisión. Prueba primero con un destino privado.",
            12f
        ).apply { setTextColor(COLOR_MUTED) })

        startButton = makeButton("Iniciar emisión", COLOR_BUTTON_START) { startStreaming() }
        stopButton = makeButton("Detener emisión", COLOR_BUTTON_STOP) { stopStreaming() }
        switchCameraButton = makeButton("Cambiar cámara", COLOR_BUTTON_SECONDARY) { switchCamera() }
        content.addView(startButton, buttonParams())
        content.addView(stopButton, buttonParams())
        content.addView(switchCameraButton, buttonParams())
        stopButton.isEnabled = false
        startButton.isEnabled = false

        page.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        setContentView(page)
    }

    private fun fieldParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
    )

    private fun buttonParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
    ).apply { topMargin = dp(9) }

    private fun makeButton(title: String, color: Int, action: () -> Unit) =
        Button(this).apply {
            text = title
            isAllCaps = false
            setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(color)
            setOnClickListener { action() }
        }

    private fun hasCapturePermissions(): Boolean =
        permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        requested: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, requested, grantResults)
        if (requestCode == PERMISSION_REQUEST) {
            if (hasCapturePermissions()) initializeStream()
            else showStatus("Se necesitan cámara y micrófono para emitir.", COLOR_ERROR)
        }
    }

    private fun initializeStream() {
        if (stream != null) return
        var candidate: RtmpStream? = null
        try {
            val source = Camera2Source(applicationContext)
            candidate = RtmpStream(
                applicationContext, connectChecker, source, MicrophoneSource()
            )
            if (!candidate.prepareVideo(VIDEO_WIDTH, VIDEO_HEIGHT, VIDEO_BITRATE, VIDEO_FPS)) {
                candidate.release()
                showStatus("El codificador de video no admite el perfil inicial.", COLOR_ERROR)
                return
            }
            if (!candidate.prepareAudio(AUDIO_SAMPLE_RATE, true, AUDIO_BITRATE)) {
                candidate.release()
                showStatus("No se pudo preparar el codificador de audio.", COLOR_ERROR)
                return
            }
            candidate.startPreview(preview, true)
            stream = candidate
            cameraSource = source
            showStatus("Cámara lista. Configura el servidor para emitir.", COLOR_ACCENT)
            startButton.isEnabled = true
            switchCameraButton.isEnabled = true
        } catch (_: SecurityException) {
            candidate?.release()
            showStatus("Permiso de cámara o micrófono denegado.", COLOR_ERROR)
        } catch (_: Exception) {
            candidate?.release()
            showStatus(
                "No se pudo iniciar la cámara. Comprueba que otra app no la esté usando.",
                COLOR_ERROR
            )
        }
    }

    private fun startStreaming() {
        val current = stream
        if (current == null) {
            initializeStream()
            return
        }
        if (current.isStreaming) {
            showStatus("Ya hay una conexión en curso. Deténla antes de volver a iniciar.", COLOR_WARNING)
            return
        }
        val endpoint = try {
            RtmpEndpointBuilder.build(serverInput.text.toString(), keyInput.text.toString())
        } catch (error: IllegalArgumentException) {
            showStatus(error.message ?: "Revisa el servidor y la clave.", COLOR_ERROR)
            return
        }
        try {
            showStatus("Conectando al servidor…", COLOR_WARNING)
            bitrateStatus.text = "Bitrate enviado: —"
            setStreamingControls(true)
            current.startStream(endpoint)
        } catch (_: Exception) {
            setStreamingControls(false)
            showStatus("No se pudo iniciar la emisión. Revisa el destino y el perfil.", COLOR_ERROR)
        }
    }

    private fun stopStreaming() {
        try {
            if (stream?.isStreaming == true) stream?.stopStream()
            setStreamingControls(false)
            showStatus("Emisión detenida", COLOR_MUTED)
            bitrateStatus.text = "Bitrate enviado: —"
        } catch (_: Exception) {
            showStatus("No se pudo detener limpiamente la emisión.", COLOR_ERROR)
        }
    }

    private fun switchCamera() {
        try {
            cameraSource?.switchCamera()
        } catch (_: Exception) {
            showStatus("No se pudo cambiar de cámara.", COLOR_ERROR)
        }
    }

    private fun setStreamingControls(active: Boolean) {
        startButton.isEnabled = !active && stream != null
        stopButton.isEnabled = active
        switchCameraButton.isEnabled = stream != null
    }

    private fun showStatus(message: String, color: Int) {
        if (::status.isInitialized) {
            status.text = message
            status.setTextColor(color)
        }
    }

    private fun releaseResources() {
        val current = stream
        stream = null
        cameraSource = null
        try { current?.release() } catch (_: Exception) { }
        if (::startButton.isInitialized) setStreamingControls(false)
    }

    override fun onStop() {
        releaseResources()
        if (::keyInput.isInitialized) keyInput.text?.clear()
        super.onStop()
    }

    override fun onDestroy() {
        releaseResources()
        super.onDestroy()
    }

    companion object {
        private const val PERMISSION_REQUEST = 401
        private const val VIDEO_WIDTH = 1280
        private const val VIDEO_HEIGHT = 720
        private const val VIDEO_BITRATE = 2_500_000
        private const val VIDEO_FPS = 30
        private const val AUDIO_SAMPLE_RATE = 44_100
        private const val AUDIO_BITRATE = 128_000

        private val COLOR_BACKGROUND = Color.rgb(15, 19, 27)
        private val COLOR_TEXT = Color.rgb(224, 231, 241)
        private val COLOR_MUTED = Color.rgb(160, 174, 195)
        private val COLOR_HINT = Color.rgb(115, 128, 148)
        private val COLOR_ACCENT = Color.rgb(73, 190, 255)
        private val COLOR_SUCCESS = Color.rgb(73, 210, 160)
        private val COLOR_WARNING = Color.rgb(255, 190, 80)
        private val COLOR_ERROR = Color.rgb(255, 115, 115)
        private val COLOR_BUTTON_START = Color.rgb(22, 145, 108)
        private val COLOR_BUTTON_STOP = Color.rgb(150, 61, 72)
        private val COLOR_BUTTON_SECONDARY = Color.rgb(47, 70, 100)
    }
}
