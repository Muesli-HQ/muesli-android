package com.phequals7.muesli

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.engine.SherpaRecognizerHolder
import com.phequals7.muesli.meetings.RecoveryManager
import com.phequals7.muesli.model.ModelManager
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.theme.AppearanceController
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.ui.`import`.AudioImportSheet
import com.phequals7.muesli.ui.launch.LaunchWarmupScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

  companion object {
    /** iOS LaunchWarmupContainer: max time the warmup screen stays up. */
    private const val WARMUP_DISPLAY_CAP_MS = 5_000L
    const val ACTION_QUICK_NOTE = "com.phequals7.muesli.action.QUICK_NOTE"
    const val ACTION_START_MEETING = "com.phequals7.muesli.action.START_MEETING"
  }

  private var pendingImportUri by mutableStateOf<Uri?>(null)
  private var pendingShortcutAction by mutableStateOf<String?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    AppearanceController.ensureInitialized(this)
    enableEdgeToEdge()

    if (savedInstanceState == null) {
      handleIncomingAudioIntent(intent)
      handleShortcutIntent(intent)
      lifecycleScope.launch(Dispatchers.IO) {
        RecoveryManager.scanAndMarkInterrupted(applicationContext)
      }
    }

    // Restore the quick-capture bubble across app launches when enabled.
    val store = SharedStore(this)
    if (store.bubbleEnabled && android.provider.Settings.canDrawOverlays(this)) {
      startService(Intent(this, com.phequals7.muesli.bubble.BubbleService::class.java))
    }

    setContent {
      MuesliTheme {
        val isDark = AppearanceController.appearanceMode == "dark" ||
          (AppearanceController.appearanceMode != "light" && isSystemInDarkTheme())
        LaunchedEffect(isDark) {
          val barStyle = if (isDark) {
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
          } else {
            SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
          }
          enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        }
        Surface(
          modifier = Modifier.fillMaxSize(),
          color = MuesliTheme.colors.backgroundBase
        ) {
          val context = this@MainActivity
          val appStore = remember { SharedStore(context) }
          val shouldWarmup = remember {
            // Post-onboarding launches only, and only when the model exists
            // and isn't already warm (iOS shouldShowLaunchWarmup parity)
            appStore.isOnboardingCompleted &&
              ModelManager(context).isDownloaded() &&
              SherpaRecognizerHolder.warmState != SherpaRecognizerHolder.WarmState.READY
          }
          var showWarmup by remember { mutableStateOf(shouldWarmup) }
          var warmState by remember { mutableStateOf(SherpaRecognizerHolder.warmState) }

          LaunchedEffect(Unit) {
            if (!shouldWarmup) return@LaunchedEffect
            SherpaRecognizerHolder.prewarmAsync(context)
            val startedAt = System.currentTimeMillis()
            while (System.currentTimeMillis() - startedAt < WARMUP_DISPLAY_CAP_MS) {
              warmState = SherpaRecognizerHolder.warmState
              if (warmState == SherpaRecognizerHolder.WarmState.READY ||
                warmState == SherpaRecognizerHolder.WarmState.FAILED
              ) {
                break
              }
              delay(120)
            }
            showWarmup = false
          }

          Box {
            MainNavigation(
              pendingShortcutAction = if (!showWarmup) pendingShortcutAction else null,
              onShortcutActionConsumed = { pendingShortcutAction = null },
            )
            androidx.compose.animation.AnimatedVisibility(
              visible = showWarmup,
              exit = fadeOut(animationSpec = tween(320)),
            ) {
              LaunchWarmupScreen(
                warmState = warmState,
                modelName = SpeechModels.selected(context).shortName,
                versionText = "v${packageManager.getPackageInfo(packageName, 0).versionName} (${packageManager.getPackageInfo(packageName, 0).longVersionCode})"
              )
            }

            val importUri = pendingImportUri
            if (!showWarmup && importUri != null) {
              AudioImportSheet(
                store = appStore,
                initialUri = importUri,
                onImported = { pendingImportUri = null },
                onDismiss = { pendingImportUri = null },
              )
            }
          }
        }
      }
    }
  }

  override fun onResume() {
    super.onResume()
    com.phequals7.muesli.summaries.ChatGptAuthManager.notifyAppResumed()
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleIncomingAudioIntent(intent)
    handleShortcutIntent(intent)
  }

  private fun handleShortcutIntent(intent: Intent?) {
    val action = intent?.action ?: return
    if (action == ACTION_QUICK_NOTE || action == ACTION_START_MEETING) {
      pendingShortcutAction = action
    }
  }

  private fun handleIncomingAudioIntent(intent: Intent?) {
    val uri = extractAudioUri(intent) ?: return
    pendingImportUri = uri
  }

  private fun extractAudioUri(intent: Intent?): Uri? {
    if (intent == null) return null
    val uri = when (intent.action) {
      Intent.ACTION_VIEW -> {
        val data = intent.data ?: return null
        val scheme = data.scheme?.lowercase()
        if (scheme != "content" && scheme != "file") return null
        data
      }
      Intent.ACTION_SEND -> {
        IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) ?: return null
      }
      else -> return null
    }

    val mime = intent.type ?: runCatching { contentResolver.getType(uri) }.getOrNull()
    val isSupportedMime = mime == null || mime.startsWith("audio/") || mime.equals("video/mp4", ignoreCase = true)
    return if (isSupportedMime) uri else null
  }
}
