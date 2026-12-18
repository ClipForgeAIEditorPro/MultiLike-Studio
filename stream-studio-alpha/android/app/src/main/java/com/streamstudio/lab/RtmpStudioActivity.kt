package com.streamstudio.lab

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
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
class RtmpStudioActivity : Activity() {

    private var streamService: RtmpCameraStreamService? = null
    private var serviceBound = false

    private val permissionPreferences by lazy {
        getSharedPreferences("multilike_permissions", MODE_PRIVATE)
    }

    private val streamListener = object : RtmpCameraStreamService.Listener {
        override fun onStatus(message: String, state: RtmpCameraStreamService.UiState) {
            val color = when (state) {
                RtmpCameraStreamService.UiState.READY -> COLOR_ACCENT
                RtmpCameraStreamService.UiState.CONNECTING -> COLOR_WARNING
                RtmpCameraStreamService.UiState.LIVE -> COLOR_SUCCESS
                RtmpCameraStreamService.UiState.WARNING -> COLOR_WARNING
                RtmpCameraStreamService.UiState.ERROR -> COLOR_ERROR
                RtmpCameraStreamService.UiState.STOPPED -> COLOR_MUTED
            }
            showStatus(message, color)
        }

        override fun onBitrate(kbps: Long) {
            bitrateStatus.text = if (kbps > 0L) {
                "Bitrate enviado: $kbps kbps"
            } else {
                "Bitrate enviado: —"
            }
        }

        override fun onStreamStateChanged(ready: Boolean, streaming: Boolean) {
            setStreamingControls(streaming, ready)
        }

        override fun onCaptureSourceChanged(screenCapture: Boolean, mixedAudio: Boolean) {
            screenCaptureActive = screenCapture
            if (::screenCaptureButton.isInitialized) {
                screenCaptureButton.isEnabled = !screenCapture
                screenCaptureButton.text = if (!screenCapture) {
                    "Capturar pantalla / juego"
                } else if (mixedAudio) {
                    "Pantalla · juego + micrófono"
                } else {
                    "Pantalla · micrófono"
                }
            }
            if (::returnCameraButton.isInitialized) returnCameraButton.isEnabled = screenCapture
            if (screenCapture) {
                showStatus(
                    if (mixedAudio) "Pantalla y audio de juego + micrófono activos."
                    else "Pantalla activa. Se está usando el micrófono.",
                    COLOR_ACCENT
                )
            }
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val localBinder = binder as? RtmpCameraStreamService.LocalBinder ?: return
            val service = localBinder.getService()
            streamService = service
            service.setStudioVisible(activityResumed)
            service.setListener(streamListener)
            service.attachPreview(preview)
            setStreamingControls(service.isStreaming(), service.isReady())
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            streamService?.setStudioVisible(false)
            streamService = null
            showStatus("Servicio de emisión desconectado.", COLOR_ERROR)
            setStreamingControls(false, false)
        }
    }
    private lateinit var preview: SurfaceView
    private lateinit var serverInput: EditText
    private lateinit var keyInput: EditText
    private lateinit var status: TextView
    private lateinit var bitrateStatus: TextView
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private lateinit var switchCameraButton: Button
    private lateinit var screenCaptureButton: Button
    private lateinit var returnCameraButton: Button
    private var screenCaptureActive = false
    private var activityResumed = false

    private val permissions = arrayOf(
        Manifest.permission.CAMERA,
        Manifest.permission.RECORD_AUDIO
    )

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
        if (hasCapturePermissions()) requestNotificationPermissionThenBind()
        else requestPermissions(permissions, PERMISSION_REQUEST)
    }

    private fun requestNotificationPermissionThenBind() {
        if (
            android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !permissionPreferences.getBoolean(KEY_NOTIFICATION_PERMISSION_ASKED, false)
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                NOTIFICATION_PERMISSION_REQUEST
            )
        } else {
            bindStreamService()
        }
    }

    private fun bindStreamService() {
        if (serviceBound) return
        val connected = bindService(
            Intent(this, RtmpCameraStreamService::class.java),
            serviceConnection,
            Context.BIND_AUTO_CREATE
        )
        serviceBound = connected
        if (!connected) showStatus("No se pudo conectar con el motor de emisión.", COLOR_ERROR)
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
            "La emisión puede continuar al pasar a segundo plano. Prueba primero con un destino privado.",
            12f
        ).apply { setTextColor(COLOR_MUTED) })

        startButton = makeButton("Iniciar emisión", COLOR_BUTTON_START) { startStreaming() }
        stopButton = makeButton("Detener emisión", COLOR_BUTTON_STOP) { stopStreaming() }
        switchCameraButton = makeButton("Cambiar cámara", COLOR_BUTTON_SECONDARY) { switchCamera() }
        screenCaptureButton = makeButton("Capturar pantalla / juego", COLOR_BUTTON_SECONDARY) {
            requestScreenCapture()
        }
        returnCameraButton = makeButton("Volver a cámara", COLOR_BUTTON_SECONDARY) {
            streamService?.switchToCamera()
        }
        content.addView(startButton, buttonParams())
        content.addView(stopButton, buttonParams())
        content.addView(switchCameraButton, buttonParams())
        content.addView(screenCaptureButton, buttonParams())
        content.addView(returnCameraButton, buttonParams())
        stopButton.isEnabled = false
        startButton.isEnabled = false
        screenCaptureButton.isEnabled = false
        returnCameraButton.isEnabled = false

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
        when (requestCode) {
            PERMISSION_REQUEST -> {
                if (hasCapturePermissions()) requestNotificationPermissionThenBind()
                else showStatus("Se necesitan cámara y micrófono para emitir.", COLOR_ERROR)
            }
            NOTIFICATION_PERMISSION_REQUEST -> {
                permissionPreferences.edit()
                    .putBoolean(KEY_NOTIFICATION_PERMISSION_ASKED, true)
                    .apply()
                // Notifications are optional for streaming; the in-app Stop control remains available.
                bindStreamService()
            }
        }
    }

    private fun startStreaming() {
        if (streamService?.isReady() != true) {
            showStatus("La cámara todavía se está preparando.", COLOR_WARNING)
            return
        }
        if (streamService?.isStreaming() == true) {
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
            val intent = Intent(this, RtmpCameraStreamService::class.java).apply {
                action = RtmpCameraStreamService.ACTION_START
                putExtra(RtmpCameraStreamService.EXTRA_ENDPOINT, endpoint)
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            showStatus("Preparando la emisión en segundo plano…", COLOR_WARNING)
            bitrateStatus.text = "Bitrate enviado: —"
            setStreamingControls(true, true)
        } catch (_: SecurityException) {
            setStreamingControls(false, true)
            showStatus("Android bloqueó el inicio del servicio de emisión.", COLOR_ERROR)
        } catch (_: Exception) {
            setStreamingControls(false, true)
            showStatus("No se pudo iniciar el servicio de emisión.", COLOR_ERROR)
        }
    }

    private fun requestScreenCapture() {
        if (!hasCapturePermissions()) {
            showStatus("Concede cámara y micrófono antes de iniciar el estudio.", COLOR_ERROR)
            return
        }
        try {
            val manager = getSystemService(MediaProjectionManager::class.java)
            startActivityForResult(manager.createScreenCaptureIntent(), SCREEN_CAPTURE_REQUEST)
        } catch (_: Exception) {
            showStatus("No se pudo abrir el permiso de captura de Android.", COLOR_ERROR)
        }
    }

    @Deprecated("Activity result API used for compatibility with the current lab Activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != SCREEN_CAPTURE_REQUEST) return
        if (resultCode != RESULT_OK || data == null) {
            showStatus("Cancelaste la captura de pantalla.", COLOR_WARNING)
            return
        }
        try {
            val intent = Intent(this, RtmpCameraStreamService::class.java).apply {
                action = RtmpCameraStreamService.ACTION_ENABLE_SCREEN_CAPTURE
                putExtra(RtmpCameraStreamService.EXTRA_PROJECTION_RESULT_CODE, resultCode)
                putExtra(RtmpCameraStreamService.EXTRA_PROJECTION_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
            else startService(intent)
            showStatus("Activando captura de pantalla…", COLOR_WARNING)
        } catch (_: SecurityException) {
            showStatus("Android bloqueó el inicio de la captura de pantalla.", COLOR_ERROR)
        } catch (_: Exception) {
            showStatus("No se pudo iniciar el servicio de captura.", COLOR_ERROR)
        }
    }

    private fun stopStreaming() {
        streamService?.stopStreamFromActivity()
    }

    private fun switchCamera() {
        streamService?.switchCamera()
    }

    private fun setStreamingControls(active: Boolean, ready: Boolean = streamService?.isReady() == true) {
        startButton.isEnabled = ready && !active
        stopButton.isEnabled = active
        switchCameraButton.isEnabled = ready && !screenCaptureActive
        screenCaptureButton.isEnabled = ready && !screenCaptureActive
        returnCameraButton.isEnabled = ready && screenCaptureActive
    }

    private fun showStatus(message: String, color: Int) {
        if (::status.isInitialized) {
            status.text = message
            status.setTextColor(color)
        }
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        streamService?.setStudioVisible(true)
    }

    override fun onPause() {
        activityResumed = false
        streamService?.setStudioVisible(false)
        super.onPause()
    }

    override fun onStop() {
        activityResumed = false
        streamService?.setStudioVisible(false)
        streamService?.setListener(null)
        if (serviceBound) {
            unbindService(serviceConnection)
            serviceBound = false
        }
        streamService = null
        if (::keyInput.isInitialized) keyInput.text?.clear()
        super.onStop()
    }

    override fun onDestroy() {
        streamService?.setListener(null)
        super.onDestroy()
    }

    companion object {
        private const val PERMISSION_REQUEST = 401
        private const val NOTIFICATION_PERMISSION_REQUEST = 402
        private const val SCREEN_CAPTURE_REQUEST = 403
        private const val KEY_NOTIFICATION_PERMISSION_ASKED = "notification_permission_asked"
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
