package com.latiao.reader

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.hardware.SensorManager
import android.net.Uri
import android.os.Bundle
import android.view.OrientationEventListener
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.latiao.reader.ui.navigation.AppNav
import com.latiao.reader.ui.theme.ReaderAppTheme
import com.latiao.reader.util.NotificationHelper
import com.latiao.reader.util.ReaderPrefs
import com.latiao.reader.util.ThemeMode
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    /** 当前是否已经处于横屏（用于滞后判断，避免临界角度来回抖） */
    private var isLandscapeNow = false

    /** 重力旋转开关；关闭后方向交还系统设置 */
    private var autoRotateEnabled = true

    private lateinit var orientationListener: OrientationEventListener

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)

        val app = application as ReaderApplication
        isLandscapeNow = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        orientationListener = object : OrientationEventListener(this, SensorManager.SENSOR_DELAY_NORMAL) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                if (!autoRotateEnabled) return

                val angle = ((orientation % 360) + 360) % 360

                // 滞后处理：已是横屏时用更宽的区间维持横屏，避免临界角度反复翻转
                val wantLandscape = if (isLandscapeNow) {
                    angle in 55..125 || angle in 235..305
                } else {
                    angle in 60..120 || angle in 240..300
                }

                if (wantLandscape != isLandscapeNow) {
                    isLandscapeNow = wantLandscape
                    // 用 SENSOR_ 版本：只决定「横」还是「竖」，正反向交给系统按传感器挑
                    // 这样即使系统「自动旋转」是关的，我们强制设置的方向同样生效
                    requestedOrientation = if (wantLandscape) {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    } else {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    }
                }
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                app.settings.prefs.collect { prefs ->
                    autoRotateEnabled = prefs.autoRotate
                    if (prefs.autoRotate && orientationListener.canDetectOrientation()) {
                        isLandscapeNow =
                            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                        orientationListener.enable()
                    } else {
                        orientationListener.disable()
                        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    }
                }
            }
        }

        setContent {
            val prefs by app.settings.prefs.collectAsState(initial = ReaderPrefs())
            val darkTheme = when (prefs.themeMode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
            ReaderAppTheme(darkTheme = darkTheme, accentHex = prefs.accent) {
                AppNav()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    /** 从文件管理器 / 其他 app 直接打开书籍；或从下载通知点进来 */
    private fun handleIncomingIntent(intent: Intent?) {
        val bookId = intent?.getLongExtra(NotificationHelper.EXTRA_OPEN_BOOK_ID, -1L) ?: -1L
        if (bookId > 0) {
            (application as ReaderApplication).requestOpenBook(bookId)
        }
        if (intent?.getStringExtra(NotificationHelper.EXTRA_NOTIFICATION_TYPE) == "badge") {
            (application as ReaderApplication).requestOpenBadges()
        }
        val action = intent?.action
        val uri = intent?.data ?: intent?.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        if (uri != null && (action == Intent.ACTION_VIEW || action == Intent.ACTION_SEND)) {
            (application as ReaderApplication).pendingImport = uri
        }
    }
}
