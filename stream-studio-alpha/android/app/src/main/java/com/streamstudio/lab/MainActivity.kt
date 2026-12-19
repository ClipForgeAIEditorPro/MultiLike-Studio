package com.streamstudio.lab

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var connectionStatus: TextView
    private lateinit var refreshButton: Button
    private var connectionCheckInFlight = false

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun label(value: String, size: Float, color: Int = COLOR_TEXT, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(30), dp(20), dp(24))
            setBackgroundColor(COLOR_BACKGROUND)
        }

        content.addView(label("MULTILIKE STUDIO", 13f, COLOR_ACCENT, true))
        content.addView(label("Tu laptop juega.\nTu celular dirige el directo.", 27f, COLOR_TEXT, true).apply {
            setPadding(0, dp(8), 0, dp(8))
        })
        content.addView(label(
            "Captura las señales en Windows, organiza tus escenas desde Android y envía la transmisión desde el teléfono.",
            14f,
            COLOR_MUTED
        ).apply {
            setPadding(0, 0, 0, dp(20))
        })

        addActionCard(
            content,
            "01  ·  FUENTES DE LA LAPTOP",
            "Conectar juego y dispositivos",
            "Activa por separado el juego o ventana, webcam, micrófono y audio del sistema.",
            "Abrir fuentes",
            COLOR_ACCENT
        ) {
            startActivity(Intent(this, PcSourcesActivity::class.java))
        }

        addActionCard(
            content,
            "02  ·  ESTUDIO PRINCIPAL",
            "Editor de escenas",
            "Ordena hasta dos capas de vídeo, ajusta su tamaño, mezcla el audio y configura la salida RTMP.",
            "Abrir editor de escenas",
            COLOR_ACCENT
        ) {
            startActivity(Intent(this, SceneEditorActivity::class.java))
        }

        addActionCard(
            content,
            "03  ·  MODO AUTÓNOMO",
            "Cámara o pantalla del teléfono",
            "Abre el modo alternativo de emisión que utiliza la cámara o la captura de pantalla de Android.",
            "Abrir modo autónomo",
            COLOR_MUTED
        ) {
            startActivity(Intent(this, RtmpStudioActivity::class.java))
        }

        val statusPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = panelBackground()
        }
        statusPanel.addView(label("CONEXIÓN CON WINDOWS", 11f, COLOR_MUTED, true))
        connectionStatus = label("Comprobando el servidor local…", 13f, COLOR_WARNING).apply {
            setPadding(0, dp(6), 0, 0)
        }
        statusPanel.addView(connectionStatus)
        content.addView(statusPanel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })

        refreshButton = Button(this).apply {
            text = "Comprobar conexión"
            isAllCaps = false
            setTextColor(Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(COLOR_BUTTON)
            setOnClickListener { refreshConnection() }
        }
        content.addView(refreshButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(46)
        ).apply { topMargin = dp(10) })

        content.addView(label(
            "Para usar el flujo principal: conecta el Motorola por USB, autoriza la depuración y ejecuta INICIAR-SERVIDOR-LOCAL.cmd en Windows.",
            11f,
            COLOR_MUTED
        ).apply { setPadding(0, dp(16), 0, 0) })

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
        setContentView(scroll)
        refreshConnection()
    }

    private fun addActionCard(
        parent: LinearLayout,
        eyebrow: String,
        title: String,
        description: String,
        actionLabel: String,
        accent: Int,
        action: () -> Unit
    ) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(15), dp(14), dp(15), dp(13))
            background = panelBackground(accent)
            isClickable = true
            isFocusable = true
            contentDescription = "$title. $description"
            setOnClickListener { action() }
        }
        card.addView(label(eyebrow, 10f, accent, true))
        card.addView(label(title, 19f, COLOR_TEXT, true).apply {
            setPadding(0, dp(6), 0, dp(4))
        })
        card.addView(label(description, 12f, COLOR_MUTED))
        card.addView(label(actionLabel.uppercase(), 11f, accent, true).apply {
            setPadding(0, dp(12), 0, 0)
        })
        parent.addView(card, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })
    }

    private fun panelBackground(accent: Int = COLOR_BORDER) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(14).toFloat()
        setColor(COLOR_PANEL)
        setStroke(dp(1), accent)
    }

    private fun refreshConnection() {
        if (connectionCheckInFlight) return
        connectionCheckInFlight = true
        refreshButton.isEnabled = false
        connectionStatus.text = "Comprobando el agente de la laptop…"
        connectionStatus.setTextColor(COLOR_WARNING)

        worker.execute {
            val result = runCatching { PcAgentClient.fetchSources() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                connectionCheckInFlight = false
                refreshButton.isEnabled = true
                val catalog = result.getOrNull()
                if (catalog == null) {
                    connectionStatus.text =
                        "Laptop sin conexión. Inicia INICIAR-SERVIDOR-LOCAL.cmd y revisa el cable USB y la autorización ADB."
                    connectionStatus.setTextColor(COLOR_WARNING)
                } else if (catalog.sources.isEmpty()) {
                    connectionStatus.text =
                        "Laptop conectada. No hay fuentes detectadas; abre Fuentes de la laptop para actualizar."
                    connectionStatus.setTextColor(COLOR_WARNING)
                } else {
                    connectionStatus.text =
                        "Laptop conectada · ${catalog.sources.size} fuentes detectadas · captura WGC: ${catalog.windowCaptureBackend.uppercase()}"
                    connectionStatus.setTextColor(COLOR_SUCCESS)
                }
            }
        }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private companion object {
        const val COLOR_BACKGROUND = 0xFF12151C.toInt()
        const val COLOR_PANEL = 0xFF1D232D.toInt()
        const val COLOR_BORDER = 0xFF344052.toInt()
        const val COLOR_TEXT = 0xFFF2F5FA.toInt()
        const val COLOR_MUTED = 0xFFAAB4C2.toInt()
        const val COLOR_ACCENT = 0xFF4CCAE0.toInt()
        const val COLOR_BUTTON = 0xFF287E93.toInt()
        const val COLOR_WARNING = 0xFFF1B85B.toInt()
        const val COLOR_SUCCESS = 0xFF5BD69F.toInt()
    }
}
