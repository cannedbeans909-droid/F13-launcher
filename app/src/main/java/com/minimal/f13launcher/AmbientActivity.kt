package com.minimal.f13launcher

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Optional in-app ambient display. It does not replace or bypass Android's secure keyguard. */
class AmbientActivity : Activity() {
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private val formatter = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateFormatter = SimpleDateFormat("EEEE, d MMMM", Locale.getDefault())
    private val tick = object : Runnable {
        override fun run() {
            if (!isFinishing) {
                clock.text = formatter.format(Date())
                date.text = dateFormatter.format(Date())
                clock.postDelayed(this, 30_000L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.rgb(18, 18, 18)
        window.navigationBarColor = Color.rgb(18, 18, 18)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(28, 24, 28, 24)
            setBackgroundColor(Color.rgb(18, 18, 18))
        }
        clock = TextView(this).apply {
            textSize = 76f; setTextColor(Color.rgb(226, 222, 216)); gravity = Gravity.CENTER
            letterSpacing = -0.04f; typeface = android.graphics.Typeface.create("sans-serif-light", 0)
        }
        date = TextView(this).apply {
            textSize = 14f; setTextColor(Color.rgb(153, 149, 143)); gravity = Gravity.CENTER
            setPadding(0, 12, 0, 0); letterSpacing = 0.08f
        }
        val hint = TextView(this).apply {
            text = "TAP TO RETURN"; textSize = 10f; setTextColor(Color.rgb(110, 108, 104))
            gravity = Gravity.CENTER; setPadding(0, 70, 0, 0); letterSpacing = 0.18f
        }
        root.addView(clock); root.addView(date); root.addView(hint)
        root.setOnClickListener { finish() }
        setContentView(root)
    }

    override fun onPause() { clock.removeCallbacks(tick); super.onPause() }
    override fun onResume() { super.onResume(); if (::clock.isInitialized) tick.run() }
    override fun onBackPressed() { finish() }
}
