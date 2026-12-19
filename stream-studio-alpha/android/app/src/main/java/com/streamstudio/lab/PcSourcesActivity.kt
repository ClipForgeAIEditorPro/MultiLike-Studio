package com.streamstudio.lab

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

class PcSourcesActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var summary: TextView
    private lateinit var sourceList: LinearLayout
    private lateinit var refreshButton: Button
    private var loading = false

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
            "La laptop aporta el juego, la cámara y el audio. Esta pantalla consulta el inventario por USB.",
            14f,
            Color.rgb(170, 177, 190)
        ).apply {
            setPadding(0, dp(8), 0, dp(16))
        })

        status = label("Conectando con el agente Windows…", 14f, Color.rgb(225, 229, 236))
        root.addView(status)

        refreshButton = Button(this).apply {
            text = "Actualizar fuentes"
            setOnClickListener { refreshSources() }
        }
        root.addView(refreshButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
        ).apply { topMargin = dp(12); bottomMargin = dp(12) })

        summary = label("", 12f, Color.rgb(145, 154, 170))
        root.addView(summary)

        val scroll = ScrollView(this)
        sourceList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(sourceList)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        root.addView(label(
            "Por ahora se muestran las fuentes detectadas. El inicio de captura y las vistas previas independientes se conectarán en el siguiente bloque.",
            12f,
            Color.rgb(145, 154, 170)
        ).apply { setPadding(0, dp(12), 0, 0) })

        setContentView(root)
    }

    private fun refreshSources() {
        if (loading) return
        loading = true
        refreshButton.isEnabled = false
        status.text = "Consultando la laptop por USB…"

        worker.execute {
            try {
                val catalog = PcAgentClient.fetchSources()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    loading = false
                    refreshButton.isEnabled = true
                    status.text = "Laptop conectada · catálogo actualizado"
                    summary.text = buildString {
                        append(catalog.sources.size)
                        append(" fuentes detectadas · ")
                        append(catalog.windowsDetected)
                        append(" ventanas · DirectShow: ")
                        append(catalog.directShowStatus)
                        append(" · Audio del sistema: ")
                        append(if (catalog.systemAudioAvailable) "disponible" else "no instalado")
                    }
                    renderSources(catalog.sources)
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
                        "Conecta el teléfono por USB, autoriza la depuración y ejecuta INICIAR-SERVIDOR-LOCAL.cmd en Windows. Después pulsa Actualizar fuentes.",
                        14f,
                        Color.rgb(225, 229, 236)
                    ).apply { setPadding(0, dp(12), 0, dp(12)) })
                }
            }
        }
    }

    private fun renderSources(sources: List<PcSource>) {
        sourceList.removeAllViews()
        if (sources.isEmpty()) {
            sourceList.addView(label(
                "No se detectaron ventanas ni dispositivos. Comprueba que el juego, cámara y micrófono estén conectados y vuelve a actualizar.",
                14f,
                Color.rgb(225, 229, 236)
            ).apply { setPadding(0, dp(16), 0, dp(16)) })
            return
        }

        val order = listOf("window", "camera", "microphone", "system_audio")
        for (kind in order) {
            val group = sources.filter { it.kind == kind }
            if (group.isEmpty()) continue

            sourceList.addView(label(
                group.first().kindLabel,
                12f,
                Color.rgb(72, 207, 231)
            ).apply { setPadding(0, dp(16), 0, dp(6)) })

            for (source in group) {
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
                sourceList.addView(card, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) })
            }
        }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }
}
