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
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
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
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

class CaptureService : Service() {
    companion object {
        const val CAPTURE = "com.bob.fastshot.CAPTURE"
        const val STOP = "com.bob.fastshot.STOP"
        @Volatile var running = false
    }

    private var mp: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var last: Image? = null
    private val lock = Any()
    private var wm: WindowManager? = null
    private var bubble: View? = null
    private val h = Handler(android.os.Looper.getMainLooper())
    private var ht: HandlerThread? = null
    @Volatile private var busy = false

    override fun onBind(intent: Intent?): IBinder? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            CAPTURE -> {
                if (running) capture(450L)
                return START_NOT_STICKY
            }
            STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        if (intent == null || !intent.hasExtra("data")) {
            stopSelf()
            return START_NOT_STICKY
        }
        startFg()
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
        } catch (e: Exception) {
            Toast.makeText(this, "Start failed: ${e.message}", Toast.LENGTH_LONG).show()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startFg() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("fs", "FastShot", NotificationManager.IMPORTANCE_LOW))
        val pi = PendingIntent.getService(
            this, 1, Intent(this, CaptureService::class.java).setAction(CAPTURE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopPi = PendingIntent.getService(
            this, 2, Intent(this, CaptureService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val icon = Icon.createWithResource(this, android.R.drawable.ic_menu_camera)
        val n = Notification.Builder(this, "fs")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("FastShot is ready")
            .setContentText("Tap Capture to send a screenshot")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(icon, "Capture", pi).build())
            .addAction(Notification.Action.Builder(icon, "Stop", stopPi).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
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
        wm = w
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
            }
        }, Handler(t.looper))
        vd = proj.createVirtualDisplay(
            "fs", width, height, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null
        )
        addBubble()
    }

    private fun addBubble() {
        val w = wm ?: return
        val s = dp(60)
        val tv = TextView(this)
        tv.text = "\uD83D\uDCF8"
        tv.textSize = 26f
        tv.gravity = Gravity.CENTER
        val g = GradientDrawable()
        g.shape = GradientDrawable.OVAL
        g.setColor(0xE6FF6B2C.toInt())
        g.setStroke(dp(2), 0x66FFFFFF)
        tv.background = g
        val lp = WindowManager.LayoutParams(
            s, s, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = dp(8)
        lp.y = dp(240)
        var dx = 0f
        var dy = 0f
        var sx = 0
        var sy = 0
        var moved = false
        tv.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    dx = e.rawX; dy = e.rawY; sx = lp.x; sy = lp.y; moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val ox = (e.rawX - dx).toInt()
                    val oy = (e.rawY - dy).toInt()
                    if (abs(ox) > dp(6) || abs(oy) > dp(6)) moved = true
                    if (moved) {
                        lp.x = sx + ox
                        lp.y = sy + oy
                        w.updateViewLayout(tv, lp)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) capture(120L)
                    true
                }
                else -> false
            }
        }
        w.addView(tv, lp)
        bubble = tv
    }

    private fun capture(delay: Long) {
        if (busy) return
        busy = true
        buzz()
        val v = bubble
        v?.visibility = View.INVISIBLE
        h.postDelayed({
            val bmp = try { grab() } catch (e: Exception) { null }
            v?.visibility = View.VISIBLE
            if (bmp == null) {
                Toast.makeText(this, "No frame yet, try again", Toast.LENGTH_SHORT).show()
                busy = false
            } else {
                Thread {
                    try {
                        send(bmp)
                    } finally {
                        busy = false
                    }
                }.start()
            }
        }, delay)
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

    private fun send(bmp: Bitmap) {
        val msg: String
        try {
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, baos)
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
            msg = if (code in 200..299) "Sent \u2713" else "Failed ($code)"
        } catch (e: Exception) {
            h.post { Toast.makeText(this, "Error: ${e.message}", Toast.LENGTH_LONG).show() }
            return
        }
        h.post { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
    }

    private fun buzz() {
        try {
            val vb = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            vb.vibrate(VibrationEffect.createOneShot(30, 255))
        } catch (e: Exception) {
        }
    }

    private fun teardown() {
        running = false
        try { bubble?.let { wm?.removeView(it) } } catch (e: Exception) {}
        bubble = null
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
