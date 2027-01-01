package com.jiushuin.miniwindow.ui

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.core.view.WindowCompat
import com.jiushuin.miniwindow.data.PrefKeys
import com.jiushuin.miniwindow.feature.sidebar.SidebarAccessibilityService
import com.jiushuin.miniwindow.feature.sidebar.SidebarForegroundService

class MainActivity : ComponentActivity() {

    private val externalRoute = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.isNavigationBarContrastEnforced = false
        val sp = getSharedPreferences(PrefKeys.PREFS_NAME, Context.MODE_PRIVATE)
        if (sp.getInt(PrefKeys.KEEPALIVE_MODE, SidebarAccessibilityService.MODE_ID) == SidebarForegroundService.MODE_ID) {
            SidebarForegroundService.ensureStarted(this)
        }
        val hideFromRecent = sp.getBoolean(PrefKeys.EXCLUDE_FROM_RECENTS, false)
        runCatching {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            am?.appTasks?.firstOrNull()?.setExcludeFromRecents(hideFromRecent)
        }
        if (savedInstanceState == null) {
            externalRoute.value = intent?.getStringExtra(EXTRA_ROUTE)
        }

        setContent {
            MiniWindowApp(
                externalRoute = externalRoute.value,
                onExternalRouteConsumed = {
                    externalRoute.value = null
                    intent?.removeExtra(EXTRA_ROUTE)
                },
                onHideFromRecentChanged = { hidden ->
                    runCatching {
                        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                        am?.appTasks?.firstOrNull()?.setExcludeFromRecents(hidden)
                    }
                },
                onDarkThemeChanged = { darkTheme ->
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !darkTheme
                        isAppearanceLightNavigationBars = !darkTheme
                    }
                },
                onExitApp = { finish() }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        externalRoute.value = intent.getStringExtra(EXTRA_ROUTE)
    }

    companion object {
        const val EXTRA_ROUTE = "miniwindow_route"
        const val ROUTE_CHOOSE_QUICK_APPS = "choose_quick_apps"
        const val ROUTE_SORT_APPS = "sort_apps"

        fun createRouteIntent(context: Context, route: String): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_ROUTE, route)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
