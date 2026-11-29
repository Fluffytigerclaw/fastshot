package com.bob.fastshot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentUris
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

class AutoService : Service() {
    companion object {
        const val STOP = "com.bob.fastshot.STOP"
        @Volatile var running = false
    }

    private var ht: HandlerThread? = null
    private var obs: ContentObserver? = null
    private val sent = HashSet<Long>()
    private var startSec = 0L
    private val main = Handler(Looper.getMainLooper())
    private val base: Uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        try { startFg() } catch (e: Exception) { stopSelf(); return START_NOT_STICKY }
        if (!running) begin()
        running = true
        return START_STICKY
    }

    private fun startFg() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("fs", "FastShot", NotificationManager.IMPORTANCE_LOW))
        val stopPi = PendingIntent.getService(
            this, 2, Intent(this, AutoService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(this, "fs")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("FastShot is on")
            .setContentText("Screenshots are sent to Discord automatically")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stopPi).build())
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, n)
        }
    }

    private fun begin() {
        startSec = System.currentTimeMillis() / 1000 - 2
        val t = HandlerThread("fs-obs")
        t.start()
        ht = t
        val o = object : ContentObserver(Handler(t.looper)) {
            override fun onChange(selfChange: Boolean) { check() }
            override fun onChange(selfChange: Boolean, uri: Uri?) { check() }
        }
        contentResolver.registerContentObserver(base, true, o)
        obs = o
    }

    private fun check() {
        val proj = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.MIME_TYPE,
            if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH else MediaStore.Images.Media.DATA
        )
        val c = try {
            contentResolver.query(base, proj, null, null, MediaStore.Images.Media.DATE_ADDED + " DESC")
        } catch (e: Exception) { null } ?: return
        c.use {
            var n = 0
            while (it.moveToNext() && n < 5) {
                n++
                val id = it.getLong(0)
                val name = it.getString(1) ?: ""
                val added = it.getLong(2)
                val mime = it.getString(3) ?: "image/png"
                val path = it.getString(4) ?: ""
                if (added < startSec) break
                if (sent.contains(id)) continue
                if (!name.contains("screenshot", true) && !path.contains("screenshot", true)) continue
                sent.add(id)
                Thread { upload(id, name, mime) }.start()
            }
        }
    }

    private fun upload(id: Long, name: String, mime: String) {
        val u = getSharedPreferences("p", 0).getString("url", "") ?: ""
        var msg = "Failed"
        for (attempt in 1..3) {
            try {
                val uri = ContentUris.withAppendedId(base, id)
                var bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                var fname = name
                var ct = mime
                if (bytes.size > 8_000_000) {
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    val b = ByteArrayOutputStream()
                    bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, b)
                    bytes = b.toByteArray()
                    fname = "shot.jpg"
                    ct = "image/jpeg"
                }
                val bd = "----fs" + System.currentTimeMillis()
                val c = URL(u).openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
                c.connectTimeout = 8000
                c.readTimeout = 15000
                c.setRequestProperty("User-Agent", "DiscordBot (fastshot, 1.0)")
                c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$bd")
                c.setChunkedStreamingMode(0)
                c.outputStream.use { o ->
                    o.write(("--$bd\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$fname\"\r\nContent-Type: $ct\r\n\r\n").toByteArray())
                    o.write(bytes)
                    o.write("\r\n--$bd--\r\n".toByteArray())
                }
                val code = c.responseCode
                c.disconnect()
                if (code in 200..299) {
                    msg = "Sent \u2713"
                    break
                }
                msg = "Failed ($code)"
                Thread.sleep(if (code == 429) 1500 else 400)
            } catch (e: Exception) {
                msg = "Error: ${e.message}"
                Thread.sleep(500)
            }
        }
        main.post { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
    }

    override fun onDestroy() {
        running = false
        try { obs?.let { contentResolver.unregisterContentObserver(it) } } catch (e: Exception) {}
        obs = null
        ht?.quitSafely()
        ht = null
        super.onDestroy()
    }
}
