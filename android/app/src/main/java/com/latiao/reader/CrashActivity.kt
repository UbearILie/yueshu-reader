package com.latiao.reader

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.view.ViewGroup
import android.graphics.Color
import android.graphics.Typeface

/** 崩溃报告页：用最基础的 View 构建，即使 Compose 初始化失败也能显示。 */
class CrashActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val stackText = intent.getStringExtra("stack") ?: "（无堆栈信息）"

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val title = TextView(this).apply {
            text = "阅书 崩溃原因（请截图发回）"
            textSize = 16f
            setTextColor(Color.rgb(0xB0, 0x00, 0x20))
            setTypeface(null, Typeface.BOLD)
            setPadding(24, 36, 24, 16)
        }
        val scroll = ScrollView(this).apply {
            setPadding(24, 0, 24, 16)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        val body = TextView(this).apply {
            this.text = stackText
            textSize = 12f
            setTextColor(Color.rgb(0x20, 0x20, 0x20))
            setTextIsSelectable(true)
        }
        scroll.addView(body)
        val close = Button(this).apply {
            text = "关闭"
            setPadding(24, 12, 24, 36)
        }
        root.addView(title)
        root.addView(scroll)
        root.addView(close)
        setContentView(root)
        close.setOnClickListener { finish() }
    }
}
