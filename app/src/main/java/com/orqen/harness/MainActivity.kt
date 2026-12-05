package com.orqen.harness

import android.content.Context
import android.os.Bundle
import android.content.ComponentCallbacks2
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.LayoutDirection.Ltr
import androidx.compose.ui.unit.LayoutDirection.Rtl
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.orqen.harness.ui.AppStrings
import com.orqen.harness.ui.LocaleHelper
import com.orqen.harness.ui.MainViewModel
import com.orqen.harness.ui.OrqenApp
import com.orqen.harness.ui.RecoveryScreen
import com.orqen.harness.ui.theme.AppThemeMode
import com.orqen.harness.ui.theme.OrqenTheme
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private var appliedLanguageCode: String? = null

    // Apply the in-app language to the Activity itself, not only to the Compose tree:
    // dialogs, dropdown menus and popups get their own window whose context is the Activity.
    override fun attachBaseContext(newBase: Context) {
        appliedLanguageCode = AppStrings.languageCode(newBase)
        super.attachBaseContext(AppStrings.context(newBase))
    }
    private val mainViewModel: MainViewModel by viewModels()
    private var inRecovery = false

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashGuard.install(this)
        if (savedInstanceState == null) CrashGuard.onLaunch(this)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (CrashGuard.shouldShowRecovery(this)) {
            inRecovery = true
            setContent {
                OrqenTheme(themeMode = AppThemeMode.DARK) {
                    RecoveryScreen(onTryAgain = {
                        CrashGuard.markHealthy(this)
                        inRecovery = false
                        recreate()
                    })
                }
            }
            return
        }
        setContent {
            LaunchedEffect(Unit) {
                delay(CrashGuard.HEALTHY_AFTER_MILLIS)
                CrashGuard.markHealthy(this@MainActivity)
            }
            val vm = mainViewModel
            val state by vm.state.collectAsStateWithLifecycle()
            LaunchedEffect(state.languageCode) {
                if (state.languageCode != appliedLanguageCode) recreate()
            }
            val context = LocalContext.current
            val localizedContext = remember(state.languageCode, context) {
                LocaleHelper.applyLanguage(context, state.languageCode)
            }
            val localizedConfiguration = localizedContext.resources.configuration
            val layoutDirection: LayoutDirection =
                if (localizedConfiguration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL) Rtl else Ltr
            CompositionLocalProvider(
                LocalContext provides localizedContext,
                LocalConfiguration provides localizedConfiguration,
                LocalLayoutDirection provides layoutDirection,
                LocalActivityResultRegistryOwner provides this,
            ) {
                OrqenTheme(themeMode = state.themeMode) {
                    OrqenApp(vm)
                }
            }
        }
    }

    /**
     * Every time Orqen comes back to the foreground the chat, the held completion and the APK
     * Build Manager are re-synced. This is what makes the result of a build that finished while
     * the app was backgrounded appear immediately instead of only after re-entering the project.
     */
    override fun onResume() {
        super.onResume()
        if (inRecovery) return
        mainViewModel.onAppForeground()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!inRecovery && level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            mainViewModel.releaseMemoryCaches()
        }
    }
}
