package com.opencode.android

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.opencode.android.data.repository.AppearanceRepository
import com.opencode.android.ui.theme.LocalOcColors
import com.opencode.android.ui.theme.OcAccent
import com.opencode.android.ui.theme.OcTheme


class MainActivity : ComponentActivity() {

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { isGranted ->
        if (!isGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Foreground service will not be able to show a notification on Android 13+.
            // Inform the user once; the runtime start path will surface a clearer error.
            Toast.makeText(
                this,
                "Notification permission is required to run the local OpenCode runtime.",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    override fun attachBaseContext(newBase: Context) {
        // Read cached locale tag (synchronous, no DataStore I/O on cold start)
        val prefs = newBase.getSharedPreferences("oc_appearance_cache", Context.MODE_PRIVATE)
        val cachedTag = prefs.getString("language_tag", null)
        val locale = if (cachedTag != null) {
            AppearanceRepository.tagToLocale(cachedTag)
        } else {
            // First launch: use system default, cache will be populated after DataStore read
            java.util.Locale.getDefault()
        }
        val config = Configuration(newBase.resources.configuration)
        config.setLocale(locale)
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            when (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)) {
                android.content.pm.PackageManager.PERMISSION_GRANTED -> { /* ok */ }
                else -> notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        setContent {
            val context = LocalContext.current
            val repo = remember { AppearanceRepository(context) }
            val dark by repo.darkTheme.collectAsState(initial = false)
            val accentIdx by repo.accentIndex.collectAsState(initial = 0)

            val view = LocalView.current
            if (!view.isInEditMode) {
                SideEffect {
                    val window = (view.context as Activity).window
                    WindowCompat.getInsetsController(window, view)
                        .isAppearanceLightStatusBars = !dark
                }
            }

            OcTheme(darkTheme = dark, accent = OcAccent.entries.getOrElse(accentIdx) { OcAccent.Green }.color) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = LocalOcColors.current.bg
                ) {
                    OpenCodeNavHost()
                }
            }
        }
    }
}
