package com.skyphone.overlay.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout

/** Local-only tutorial. None of the demo controls can reach the service. */
fun Context.guide(stage: Int, next: () -> Unit, finish: () -> Unit): LinearLayout = stack().apply {
    put(stack(false).apply {
        put(label("Skyphone", 21, bold = true).apply { gravity = Gravity.START }, w = 0, weight = 1f)
        put(label(if (stage == 3) "完成" else "跳过", 16, muted).apply { action(click = finish) }, w = WRAP_CONTENT)
    })
    put(View(context), h = dp(20), weight = 1f)
    val hero = if (resources.configuration.screenHeightDp < 510) 146 else 264
    val title: String
    val description: String
    val cta: String
    if (stage == 0) {
        put(Brand(context, true), h = dp(hero))
        title = "你好，Skyphone"
        description = "说出或输入指令，让手机帮你完成。"
        cta = "试试看"
    } else {
        val demo = stack().apply {
            background = shape(soft, 36)
            setPadding(dp(12), dp(18), dp(12), dp(18))
            put(label("演示 · $stage / 3", 15, muted))
            put(View(context), h = dp(10), weight = 1f)
            when (stage) {
                1 -> put(stack(false).apply {
                    gravity = Gravity.END
                    put(Brand(context).apply {
                        action(paper, click = next)
                        elevation = dp(3).toFloat()
                        setPadding(dp(10), dp(10), dp(10), dp(10))
                        contentDescription = "展开演示悬浮球"
                    }, w = dp(56), h = dp(56))
                })
                2, 3 -> put(stack(false).apply {
                    background = shape(paper)
                    setPadding(dp(16), dp(6), dp(6), dp(6))
                    put(label(if (stage == 2) "打开设置" else "执行中", 17).apply {
                        gravity = Gravity.START
                    }, w = 0, weight = 1f)
                    put(icon(if (stage == 2) Glyph.SEND else Glyph.STOP,
                        if (stage == 2) "发送演示指令" else "停止演示", ink, next), w = dp(48), h = dp(48))
                })
            }
            put(View(context), h = dp(10), weight = 1f)
        }
        put(demo.apply { minimumHeight = dp(hero) })
        title = when (stage) { 1 -> "轻点悬浮球"; 2 -> "告诉它做什么"; else -> "随时停止" }
        description = when (stage) {
            1 -> "拖到屏幕边缘，轻点展开指令条。"
            2 -> "试着发送「打开设置」。"
            else -> "点方块停止，也可以从通知停止。"
        }
        cta = when (stage) { 1 -> "展开指令条"; 2 -> "模拟发送"; else -> "停止并开始使用" }
    }
    put(label(title, 30, bold = true), 22)
    put(label(description, 16, muted), 12)
    put(View(context), h = dp(32), weight = 1.6f)
    put(button(cta, true, next))
}
