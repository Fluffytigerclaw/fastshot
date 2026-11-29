package com.bob.fastshot

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var prefs: SharedPreferences
    private lateinit var url: EditText
    private lateinit var status: TextView
    private lateinit var interval: EditText

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun btn(t: String, c: Int, f: () -> Unit): Button {
        val b = Button(this)
        b.text = t
        b.isAllCaps = false
        b.setTextColor(Color.WHITE)
        b.textSize = 16f
        b.typeface = Typeface.DEFAULT_BOLD
        val g = GradientDrawable()
        g.cornerRadius = dp(16).toFloat()
        g.setColor(c)
        b.background = g
        val lp = LinearLayout.LayoutParams(-1, dp(56))
        lp.topMargin = dp(12)
        b.layoutParams = lp
        b.setOnClickListener { f() }
        return b
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("p", 0)
        val bg = 0xFF0B0B12.toInt()
        window.statusBarColor = bg
        window.navigationBarColor = bg

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(bg)
        root.setPadding(dp(24), dp(64), dp(24), dp(24))

        val title = TextView(this)
        title.text = "FastShot"
        title.textSize = 36f
        title.typeface = Typeface.DEFAULT_BOLD
        title.setTextColor(Color.WHITE)
        root.addView(title)

        val sub = TextView(this)
        sub.text = "One tap screenshot \u2192 Discord"
        sub.textSize = 15f
        sub.setTextColor(0xFF8A8AA0.toInt())
        root.addView(sub)

        val label = TextView(this)
        label.text = "WEBHOOK URL"
        label.textSize = 12f
        label.setTextColor(0xFFFF6B2C.toInt())
        label.typeface = Typeface.DEFAULT_BOLD
        label.setPadding(0, dp(40), 0, dp(8))
        root.addView(label)

        url = EditText(this)
        url.hint = "https://discord.com/api/webhooks/..."
        url.setHintTextColor(0xFF55556A.toInt())
        url.setTextColor(Color.WHITE)
        url.textSize = 14f
        url.setSingleLine(true)
        url.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        val ig = GradientDrawable()
        ig.cornerRadius = dp(14).toFloat()
        ig.setColor(0xFF161622.toInt())
        ig.setStroke(dp(1), 0xFF2A2A3C.toInt())
        url.background = ig
        url.setPadding(dp(16), dp(16), dp(16), dp(16))
        url.setText(prefs.getString("url", ""))
        root.addView(url)

        val l2 = TextView(this)
        l2.text = "SECONDS BETWEEN SCREENSHOTS (min 2)"
        l2.textSize = 12f
        l2.setTextColor(0xFFFF6B2C.toInt())
        l2.typeface = Typeface.DEFAULT_BOLD
        l2.setPadding(0, dp(20), 0, dp(8))
        root.addView(l2)
        interval = EditText(this)
        interval.setTextColor(Color.WHITE)
        interval.textSize = 14f
        interval.setSingleLine(true)
        interval.inputType = InputType.TYPE_CLASS_NUMBER
        val ig2 = GradientDrawable()
        ig2.cornerRadius = dp(14).toFloat()
        ig2.setColor(0xFF161622.toInt())
        ig2.setStroke(dp(1), 0xFF2A2A3C.toInt())
        interval.background = ig2
        interval.setPadding(dp(16), dp(16), dp(16), dp(16))
        interval.setText(prefs.getString("interval", "3"))
        root.addView(interval)

        root.addView(btn("Start capturing", 0xFFFF6B2C.toInt()) { start() })
        root.addView(btn("Stop", 0xFF2A2A3C.toInt()) {
            startService(Intent(this, CaptureService::class.java).setAction(CaptureService.STOP))
            refresh()
        })

        status = TextView(this)
        status.textSize = 14f
        status.setTextColor(0xFFB0B0C4.toInt())
        status.gravity = Gravity.START
        status.setPadding(0, dp(28), 0, 0)
        root.addView(status)

        val help = TextView(this)
        help.text = "Tap Start. FastShot captures your screen every few seconds, sends each shot to your webhook, and keeps nothing on your phone. A notification stays visible the whole time \u2014 tap Stop there or here to end it."
        help.textSize = 13f
        help.setTextColor(0xFF6A6A80.toInt())
        help.setPadding(0, dp(16), 0, 0)
        root.addView(help)

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        status.text = if (CaptureService.running) "\u25CF Running" else "\u25CB Stopped"
        status.setTextColor(if (CaptureService.running) 0xFF3DDC84.toInt() else 0xFFB0B0C4.toInt())
    }

    private fun start() {
        val u = url.text.toString().trim()
        if (!u.startsWith("https://") || !u.contains("/api/webhooks/")) {
            Toast.makeText(this, "Enter a valid Discord webhook URL", Toast.LENGTH_LONG).show()
            return
        }
        val sec = interval.text.toString().trim().toIntOrNull() ?: 3
        prefs.edit().putString("url", u).putString("interval", (if (sec < 2) 2 else sec).toString()).apply()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(mpm.createScreenCaptureIntent(), 1)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK && data != null) {
            val i = Intent(this, CaptureService::class.java)
            i.putExtra("code", resultCode)
            i.putExtra("data", data)
            startForegroundService(i)
            Toast.makeText(this, "Capturing started", Toast.LENGTH_SHORT).show()
            moveTaskToBack(true)
        }
    }
}
