package com.skyphone.overlay.ui

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.skyphone.overlay.OverlayLog

class SecureTestActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        OverlayLog.i("SecureTestActivity opened with FLAG_SECURE")
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#111827"))
            setPadding(48, 48, 48, 48)
        }
        layout.addView(TextView(this).apply {
            text = "FLAG_SECURE 测试页面"
            textSize = 24f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        })
        layout.addView(TextView(this).apply {
            text = "此窗口已设置 WindowManager.LayoutParams.FLAG_SECURE。\n请通过悬浮面板或 ADB 触发「保存采屏帧」，验证 MediaProjection 是否输出黑帧。"
            textSize = 15f
            setTextColor(Color.parseColor("#D1D5DB"))
            gravity = Gravity.CENTER
            setPadding(0, 32, 0, 0)
        })
        setContentView(layout)
    }
}
