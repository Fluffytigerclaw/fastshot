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

        root.addView(btn("Start auto-send", 0xFFFF6B2C.toInt()) { start() })
        root.addView(btn("Stop", 0xFF2A2A3C.toInt()) {
            startService(Intent(this, AutoService::class.java).setAction(AutoService.STOP))
            refresh()
        })

        status = TextView(this)
        status.textSize = 14f
        status.setTextColor(0xFFB0B0C4.toInt())
        status.gravity = Gravity.START
        status.setPadding(0, dp(28), 0, 0)
        root.addView(status)

        val help = TextView(this)
        help.text = "Tap Start once. After that, every screenshot you take normally (power + volume) is sent to your webhook automatically. When asked for photo access, choose Allow all."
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
        status.text = if (AutoService.running) "\u25CF Running" else "\u25CB Stopped"
        status.setTextColor(if (AutoService.running) 0xFF3DDC84.toInt() else 0xFFB0B0C4.toInt())
    }

    private fun mediaPerm() =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun start() {
        val u = url.text.toString().trim()
        if (!u.startsWith("https://") || !u.contains("/api/webhooks/")) {
            Toast.makeText(this, "Enter a valid Discord webhook URL", Toast.LENGTH_LONG).show()
            return
        }
        prefs.edit().putString("url", u).apply()
        val need = ArrayList<String>()
        if (checkSelfPermission(mediaPerm()) != PackageManager.PERMISSION_GRANTED) need.add(mediaPerm())
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (need.isNotEmpty()) {
            requestPermissions(need.toTypedArray(), 3)
            return
        }
        launch()
    }

    private fun launch() {
        startForegroundService(Intent(this, AutoService::class.java))
        Toast.makeText(this, "On \u2014 take a screenshot!", Toast.LENGTH_SHORT).show()
        status.postDelayed({ refresh() }, 500)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 3) {
            if (checkSelfPermission(mediaPerm()) == PackageManager.PERMISSION_GRANTED) launch()
            else Toast.makeText(this, "Photo access is required (choose Allow all)", Toast.LENGTH_LONG).show()
        }
    }
}
