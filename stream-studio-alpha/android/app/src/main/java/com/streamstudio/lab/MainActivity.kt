package com.streamstudio.lab

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.graphics.Color
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.PlayerView
import androidx.media3.exoplayer.analytics.AnalyticsListener

@UnstableApi
class MainActivity : Activity() {
    private var player: ExoPlayer? = null
    private lateinit var preview: PlayerView
    private lateinit var status: TextView
    private lateinit var stats: TextView
    private lateinit var address: EditText
    private var decoder = "—"
    private var dropped = 0
    private var firstFrame = false
    private fun dp(v:Int) = (v * resources.displayMetrics.density).toInt()
    private fun text(s:String, size:Float) = TextView(this).apply { text=s; textSize=size; setTextColor(Color.WHITE) }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(18),dp(30),dp(18),dp(18)); setBackgroundColor(Color.rgb(22,23,28)) }
        root.addView(text("MULTILIKE STUDIO",24f))
        root.addView(text("Laptop como fuente · Celular como director",14f))
        root.addView(Button(this).apply {
            text = "Fuentes de mi laptop"
            contentDescription = "Consultar ventanas, cámaras y audio detectados en la laptop"
            setOnClickListener { startActivity(Intent(this@MainActivity, PcSourcesActivity::class.java)) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(12) })
        root.addView(Button(this).apply {
            text = "Abrir estudio RTMP autónomo"
            contentDescription = "Abrir el modo autónomo de emisión desde la cámara del teléfono"
            setOnClickListener { startActivity(Intent(this@MainActivity, RtmpStudioActivity::class.java)) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(12) })
        address=EditText(this).apply { setSingleLine(true); setText("rtsp://127.0.0.1:8554/pc"); hint="Dirección local RTSP"; inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI; contentDescription="Dirección RTSP del capturador" }
        root.addView(address)
        val buttons=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
        buttons.addView(Button(this).apply { text="Conectar"; contentDescription="Conectar al capturador de Windows"; setOnClickListener { connect() } },LinearLayout.LayoutParams(0,dp(48),1f))
        buttons.addView(Button(this).apply { text="Detener"; contentDescription="Detener recepción de video"; setOnClickListener { release(); status.text="Desconectado"; stats.text="Sin recepción" } },LinearLayout.LayoutParams(0,dp(48),1f))
        root.addView(buttons)
        status=text("Desconectado",16f); root.addView(status)
        preview=PlayerView(this).apply { useController=false; setBackgroundColor(Color.BLACK); contentDescription="Vista previa del video recibido" }
        root.addView(preview,LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,0,1f))
        stats=text("Sin recepción",14f); root.addView(stats)
        root.addView(text("Conecta el cable USB, acepta la depuración y ejecuta INICIAR.cmd en Windows.",13f))
        setContentView(root)
    }
    private fun connect() {
        // This lab intentionally supports loopback over ADB only.
        val url=address.text.toString().trim()
        if(url != "rtsp://127.0.0.1:8554/pc") { status.text="Usa la dirección USB indicada para esta prueba."; return }
        release(); decoder="—"; dropped=0; firstFrame=false; stats.text="Esperando video…"; status.text="Conectando…"
        // Buffer corto: menos retraso en la vista previa por USB.
        val load=androidx.media3.exoplayer.DefaultLoadControl.Builder().setBufferDurationsMs(200,500,100,200).build()
        val p=ExoPlayer.Builder(this).setLoadControl(load).build(); player=p; preview.player=p
        p.addAnalyticsListener(object:AnalyticsListener {
            override fun onVideoDecoderInitialized(eventTime:AnalyticsListener.EventTime,decoderName:String,initializedTimestampMs:Long,initializationDurationMs:Long) { decoder=decoderName; refresh() }
            override fun onDroppedVideoFrames(eventTime:AnalyticsListener.EventTime,droppedFrames:Int,elapsedMs:Long) { dropped+=droppedFrames; refresh() }
        })
        p.addListener(object:Player.Listener {
            override fun onPlaybackStateChanged(state:Int) { status.text=when(state){ Player.STATE_BUFFERING->"Recibiendo datos…"; Player.STATE_READY->if(firstFrame) "Video recibido" else "Esperando primer fotograma…"; Player.STATE_ENDED->"Recepción finalizada"; else->"Esperando conexión" }; refresh() }
            override fun onRenderedFirstFrame() { firstFrame=true; status.text="Video recibido"; refresh() }
            override fun onVideoSizeChanged(videoSize:androidx.media3.common.VideoSize){ refresh() }
            override fun onPlayerError(error:PlaybackException) { status.text="Error ${error.errorCodeName}: ${error.message ?: "sin detalle"}"; refresh() }
        })
        val source=RtspMediaSource.Factory().setForceUseRtpTcp(true).createMediaSource(MediaItem.fromUri(url))
        p.setMediaSource(source); p.prepare(); p.playWhenReady=true
    }
    private fun refresh() { val size=player?.videoSize; stats.text="Resolución: ${size?.width ?: 0} × ${size?.height ?: 0}\nDecodificador: $decoder\nFotogramas descartados notificados: $dropped" }
    private fun release() { preview.player=null; player?.release(); player=null }
    override fun onStop() { super.onStop(); release(); status.text="Desconectado al salir"; stats.text="Sin recepción" }
}
