package uz.soginch.tarjimon

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

object Bus {
    @Volatile var running = false
    @Volatile var onStatus: ((String) -> Unit)? = null
    @Volatile var onText: ((String) -> Unit)? = null
    @Volatile var onStopped: (() -> Unit)? = null
}

class TranslatorService : Service() {
    private var projection: MediaProjection? = null
    private var ws: WebSocket? = null
    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    private val playQueue = LinkedBlockingQueue<ByteArray>()
    private val handler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build()
    private var key = ""
    private var lang = "uz"
    private var retries = 0
    @Volatile private var active = false
    @Volatile private var ready = false
    private var down = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) { shutdown(); return START_NOT_STICKY }
        key = intent.getStringExtra("key") ?: ""
        lang = intent.getStringExtra("lang") ?: "uz"
        val code = intent.getIntExtra("code", 0)
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>("data")

        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("t", "Tarjima", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "t")
            .setContentTitle("Sog‘inch Tarjimon")
            .setContentText("Tarjima ishlayapti")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val p = mpm.getMediaProjection(code, data!!)
            p.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { shutdown() }
            }, handler)
            projection = p
            down = false
            active = true
            Bus.running = true
            startPlayer()
            startCapture(p)
            Bus.onStatus?.invoke("conn")
            connect()
        } catch (e: Exception) {
            Bus.onStatus?.invoke("err:" + e.message)
            shutdown()
        }
        return START_NOT_STICKY
    }

    private fun setupJson(): String {
        val gen = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))
            .put("outputAudioTranscription", JSONObject())
            .put("translationConfig", JSONObject()
                .put("targetLanguageCode", lang)
                .put("echoTargetLanguage", false))
        return JSONObject().put("setup", JSONObject()
            .put("model", "models/gemini-3.5-live-translate-preview")
            .put("generationConfig", gen)).toString()
    }

    private fun connect() {
        if (!active) return
        ready = false
        val url = "wss://generativelanguage.googleapis.com/ws/" +
            "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$key"
        ws = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(setupJson())
            }
            override fun onMessage(webSocket: WebSocket, text: String) = handle(text)
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(bytes.utf8())
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket === ws) retry("$code $reason")
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket === ws) retry("${t.message} ${response?.code ?: ""}")
            }
        })
    }

    private fun retry(msg: String) {
        if (!active) return
        ready = false
        retries++
        if (retries > 5) {
            Bus.onStatus?.invoke("err:$msg")
            shutdown()
        } else {
            Bus.onStatus?.invoke("err:$msg")
            handler.postDelayed({ connect() }, 2000)
        }
    }

    private fun handle(text: String) {
        val j = try { JSONObject(text) } catch (e: Exception) { return }
        if (j.has("setupComplete")) {
            ready = true
            retries = 0
            Bus.onStatus?.invoke("ok")
            return
        }
        val c = j.optJSONObject("serverContent") ?: return
        val tr = c.optJSONObject("outputTranscription")?.optString("text") ?: ""
        if (tr.isNotEmpty()) Bus.onText?.invoke(tr)
        val parts = c.optJSONObject("modelTurn")?.optJSONArray("parts") ?: return
        for (i in 0 until parts.length()) {
            val d = parts.getJSONObject(i).optJSONObject("inlineData")?.optString("data") ?: ""
            if (d.isNotEmpty()) {
                if (playQueue.size > 120) playQueue.clear()  // kechikib ketmaslik uchun
                playQueue.put(Base64.decode(d, Base64.DEFAULT))
            }
        }
    }

    private fun startCapture(p: MediaProjection) {
        val cfg = AudioPlaybackCaptureConfiguration.Builder(p)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .excludeUid(Process.myUid())   // o'z tarjima ovozini qayta eshitmaslik
            .build()
        val fmt = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(16000)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord.Builder()
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(maxOf(min, 3200 * 4))
            .setAudioPlaybackCaptureConfig(cfg)
            .build()
        record = rec
        rec.startRecording()
        Thread {
            val buf = ByteArray(3200)  // 100 ms
            while (active) {
                val n = rec.read(buf, 0, buf.size)
                if (n < 0) break
                if (n == 0) continue
                val sock = ws
                if (ready && sock != null && sock.queueSize() < 400000) {
                    val msg = JSONObject().put("realtimeInput", JSONObject().put("audio", JSONObject()
                        .put("data", Base64.encodeToString(buf, 0, n, Base64.NO_WRAP))
                        .put("mimeType", "audio/pcm;rate=16000")))
                    sock.send(msg.toString())
                }
            }
        }.start()
    }

    private fun startPlayer() {
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(24000)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(
                AudioTrack.getMinBufferSize(24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), 48000))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = t
        t.play()
        Thread {
            while (active) {
                val b = playQueue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                try { t.write(b, 0, b.size) } catch (e: Exception) { break }
            }
        }.start()
    }

    private fun shutdown() {
        if (down) return
        down = true
        active = false
        ready = false
        Bus.running = false
        handler.removeCallbacksAndMessages(null)
        try { ws?.close(1000, null) } catch (e: Exception) {}
        ws = null
        try { record?.stop() } catch (e: Exception) {}
        try { record?.release() } catch (e: Exception) {}
        try { track?.stop() } catch (e: Exception) {}
        try { track?.release() } catch (e: Exception) {}
        try { projection?.stop() } catch (e: Exception) {}
        playQueue.clear()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        Bus.onStopped?.invoke()
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }
}
