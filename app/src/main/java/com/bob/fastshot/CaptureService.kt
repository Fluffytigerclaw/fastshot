package com.bob.fastshot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

class CaptureService : Service() {
    companion object {
        const val STOP = "com.bob.fastshot.STOP"
        @Volatile var running = false
    }

    private var mp: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var last: Image? = null
    private val lock = Any()
    private val h = Handler(Looper.getMainLooper())
    private var ht: HandlerThread? = null
    @Volatile private var newFrame = false
    @Volatile private var busy = false
    @Volatile private var count = 0
    @Volatile private var lastErr = ""
    private var intervalMs = 3000L

    override fun onBind(intent: Intent?): IBinder? = null

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            if (!busy && newFrame) {
                val bmp = try { grab() } catch (e: Exception) { null }
                if (bmp != null) {
                    newFrame = false
                    busy = true
                    Thread {
                        try {
                            if (send(bmp)) { count++; lastErr = "" }
                            notify(status())
                        } finally {
                            busy = false
                        }
                    }.start()
                }
            }
            h.postDelayed(this, intervalMs)
        }
    }

    private fun status(): String =
        "Capturing every ${intervalMs / 1000}s \u2022 sent $count" + (if (lastErr.isNotEmpty()) " \u2022 $lastErr" else "")

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent == null || !intent.hasExtra("data")) {
            stopSelf()
            return START_NOT_STICKY
        }
        val sec = getSharedPreferences("p", 0).getString("interval", "3")?.toIntOrNull() ?: 3
        intervalMs = (if (sec < 2) 2 else sec) * 1000L
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("fs", "FastShot", NotificationManager.IMPORTANCE_LOW))
        val n = build("Starting\u2026")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
        teardown()
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>("data")
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            setup(intent.getIntExtra("code", 0), data)
            running = true
            notify(status())
            h.postDelayed(tick, 1000)
        } catch (e: Exception) {
            Toast.makeText(this, "Start failed: ${e.message}", Toast.LENGTH_LONG).show()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun build(text: String): Notification {
        val stopPi = PendingIntent.getService(
            this, 2, Intent(this, CaptureService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, "fs")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("FastShot \u2022 screen capture ON")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Stop", stopPi).build())
            .build()
    }

    private fun notify(text: String) {
        try { getSystemService(NotificationManager::class.java).notify(1, build(text)) } catch (e: Exception) {}
    }

    private fun setup(code: Int, data: Intent) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = mpm.getMediaProjection(code, data)
        mp = proj
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                h.post { stopSelf() }
            }
        }, h)
        val w = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val width: Int
        val height: Int
        if (Build.VERSION.SDK_INT >= 30) {
            val b = w.maximumWindowMetrics.bounds
            width = b.width(); height = b.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            w.defaultDisplay.getRealMetrics(dm)
            width = dm.widthPixels; height = dm.heightPixels
        }
        val t = HandlerThread("fs-img")
        t.start()
        ht = t
        val r = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        reader = r
        r.setOnImageAvailableListener({ rd ->
            val img = try { rd.acquireLatestImage() } catch (e: Exception) { null }
            if (img != null) {
                synchronized(lock) {
                    last?.close()
                    last = img
                }
                newFrame = true
            }
        }, Handler(t.looper))
        vd = proj.createVirtualDisplay(
            "fs", width, height, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null
        )
    }

    private fun grab(): Bitmap? {
        synchronized(lock) {
            val img = last ?: return null
            val p = img.planes[0]
            val buf = p.buffer
            buf.rewind()
            val bw = p.rowStride / p.pixelStride
            val bmp = Bitmap.createBitmap(bw, img.height, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(buf)
            return if (bw > img.width) Bitmap.createBitmap(bmp, 0, 0, img.width, img.height) else bmp
        }
    }

    private fun send(bmp: Bitmap): Boolean {
        try {
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 80, baos)
            val bytes = baos.toByteArray()
            val u = getSharedPreferences("p", 0).getString("url", "") ?: ""
            val b = "----fs" + System.currentTimeMillis()
            val c = URL(u).openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 8000
            c.readTimeout = 15000
            c.setRequestProperty("User-Agent", "DiscordBot (fastshot, 1.0)")
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$b")
            c.setChunkedStreamingMode(0)
            c.outputStream.use { o ->
                o.write(("--$b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"shot_${System.currentTimeMillis()}.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n").toByteArray())
                o.write(bytes)
                o.write("\r\n--$b--\r\n".toByteArray())
            }
            val code = c.responseCode
            c.disconnect()
            if (code in 200..299) return true
            lastErr = "last error $code"
            return false
        } catch (e: Exception) {
            lastErr = "network error"
            return false
        }
    }

    private fun teardown() {
        running = false
        h.removeCallbacks(tick)
        try { vd?.release() } catch (e: Exception) {}
        vd = null
        try { reader?.setOnImageAvailableListener(null, null) } catch (e: Exception) {}
        synchronized(lock) {
            try { last?.close() } catch (e: Exception) {}
            last = null
        }
        try { reader?.close() } catch (e: Exception) {}
        reader = null
        try { mp?.stop() } catch (e: Exception) {}
        mp = null
        ht?.quitSafely()
        ht = null
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }
}
