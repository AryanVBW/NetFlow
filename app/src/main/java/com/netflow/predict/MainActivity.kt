package com.netflow.predict

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.rememberNavController
import com.netflow.predict.ui.components.AuthOutcome
import com.netflow.predict.ui.components.DeviceAuth
import com.netflow.predict.ui.components.ProvideCurrentTime
import com.netflow.predict.ui.navigation.NetFlowAppShell
import com.netflow.predict.ui.screens.lock.LockScreen
import com.netflow.predict.ui.screens.onboarding.OnboardingRoute
import com.netflow.predict.ui.state.NavArgs
import com.netflow.predict.ui.theme.*
import com.netflow.predict.ui.viewmodel.MainViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Single activity. Shows nothing until preferences are loaded, then onboarding (first run)
 * or the app shell. Applies the theme to the system bars and enforces the app lock:
 * authentication on launch and after more than a minute in the background, and
 * FLAG_SECURE (no screenshots, blank recents thumbnail) while the lock is on.
 */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    private val mainViewModel: MainViewModel by viewModels()
    private val appLock: AppLockViewModel by viewModels()

    /** [NavArgs.EXTRA_DESTINATION] waiting to be opened by the app shell. */
    private val pendingDestination = mutableStateOf<String?>(null)

    private val credentialLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) appLock.onAuthenticated() else appLock.onAuthenticationFailed(message = null)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // A BiometricPrompt callback does not survive recreation; the credential screen's
        // result does (it is delivered to the re-registered launcher).
        if (savedInstanceState != null && !DeviceAuth.usesCredentialIntent) appLock.authenticating = false
        pendingDestination.value = if (savedInstanceState == null) {
            intent?.getStringExtra(NavArgs.EXTRA_DESTINATION)
        } else {
            savedInstanceState.getString(KEY_PENDING_DESTINATION)
        }

        setContent {
            val state by mainViewModel.state.collectAsStateWithLifecycle()
            val dark = state.theme.isDark()
            SystemBarsEffect(dark = dark)
            SecureWindowEffect(secure = state.appLockEnabled)
            LaunchedEffect(state.ready) {
                if (state.ready) {
                    appLock.initialize(lockEnabled = state.appLockEnabled)
                }
            }
            val sessionUnlocked by appLock.sessionUnlocked.collectAsStateWithLifecycle()
            val lockMessage by appLock.message.collectAsStateWithLifecycle()
            val locked = state.ready && state.appLockEnabled && !sessionUnlocked
            LaunchedEffect(locked) { if (locked) maybePromptAutomatically() }
            var onboardedThisSession by rememberSaveable { mutableStateOf(false) }
            val navController = rememberNavController()

            NetFlowTheme(theme = state.theme) {
                ProvideCurrentTime {
                    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
                        when {
                            !state.ready -> Unit
                            locked -> LockScreen(onUnlock = ::authenticate, message = lockMessage)
                            !state.onboardingComplete && !onboardedThisSession -> OnboardingRoute(
                                homeViewModel = hiltViewModel(),
                                onFinished = {
                                    onboardedThisSession = true
                                    mainViewModel.completeOnboarding()
                                },
                            )
                            else -> NetFlowAppShell(
                                navController = navController,
                                pendingDestination = pendingDestination.value,
                                onPendingDestinationHandled = { pendingDestination.value = null },
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(NavArgs.EXTRA_DESTINATION)?.let { pendingDestination.value = it }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_PENDING_DESTINATION, pendingDestination.value)
    }

    override fun onStart() {
        super.onStart()
        val lockEnabled = mainViewModel.state.value.let { it.ready && it.appLockEnabled }
        appLock.onForeground(now = SystemClock.elapsedRealtime(), lockEnabled = lockEnabled)
    }

    override fun onResume() {
        super.onResume()
        maybePromptAutomatically()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) appLock.onBackground(now = SystemClock.elapsedRealtime())
    }

    // ── App lock ─────────────────────────────────────────────────────────────

    private fun isLocked(): Boolean {
        val state = mainViewModel.state.value
        return state.ready && state.appLockEnabled && !appLock.sessionUnlocked.value
    }

    /** Shows the prompt once per lock, only while resumed, and never while one is showing. */
    private fun maybePromptAutomatically() {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (isLocked() && appLock.takeAutoPrompt()) authenticate()
    }

    private fun authenticate() {
        if (appLock.authenticating) return
        // Without a PIN, pattern or password there is nothing to verify against.
        if (!DeviceAuth.isDeviceSecure(this)) {
            appLock.onAuthenticated()
            return
        }
        appLock.authenticating = true
        val title = getString(R.string.lock_prompt_title)
        val subtitle = getString(R.string.lock_prompt_subtitle)
        if (DeviceAuth.usesCredentialIntent) {
            val intent = DeviceAuth.credentialIntent(context = this, title = title, description = subtitle)
            if (intent == null) {
                appLock.onAuthenticated()
                return
            }
            try {
                credentialLauncher.launch(intent)
            } catch (_: ActivityNotFoundException) {
                appLock.onAuthenticationFailed(message = getString(R.string.lock_unavailable))
            }
        } else {
            DeviceAuth.showBiometricPrompt(activity = this, title = title, subtitle = subtitle) { outcome ->
                when (outcome) {
                    AuthOutcome.Success, AuthOutcome.Unavailable -> appLock.onAuthenticated()
                    AuthOutcome.Cancelled -> appLock.onAuthenticationFailed(message = null)
                    is AuthOutcome.Error -> appLock.onAuthenticationFailed(message = outcome.message)
                }
            }
        }
    }

    // ── Window effects ───────────────────────────────────────────────────────

    /** Status and navigation bar icons follow the app theme, not the system theme. */
    @Composable
    private fun SystemBarsEffect(dark: Boolean) {
        DisposableEffect(dark) {
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.auto(
                    lightScrim = TransparentColor.toArgb(),
                    darkScrim = TransparentColor.toArgb(),
                ) { dark },
                navigationBarStyle = SystemBarStyle.auto(
                    lightScrim = SystemBarLightScrim.toArgb(),
                    darkScrim = SystemBarDarkScrim.toArgb(),
                ) { dark },
            )
            onDispose {}
        }
    }

    @Composable
    private fun SecureWindowEffect(secure: Boolean) {
        DisposableEffect(secure) {
            if (secure) {
                window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
            onDispose {}
        }
    }

    private companion object {
        const val KEY_PENDING_DESTINATION = "pending_destination"
    }
}

/**
 * App-lock session. Lives in the activity's ViewModel store, so it survives rotation while a
 * new process always starts locked.
 */
internal class AppLockViewModel : ViewModel() {

    private val _sessionUnlocked = MutableStateFlow(false)

    /** True once the owner is let in for this session (or the lock was off when it started). */
    val sessionUnlocked: StateFlow<Boolean> = _sessionUnlocked.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)

    /** Why the last attempt failed, shown on the lock screen. */
    val message: StateFlow<String?> = _message.asStateFlow()

    /** An authentication prompt or credential screen is showing. */
    var authenticating = false

    private var initialized = false
    private var autoPromptArmed = true
    private var backgroundedAt = NotBackgrounded

    /**
     * Called once preferences are loaded. With the lock off the session starts unlocked, so
     * turning the lock on later in Settings does not lock the user out mid-session.
     */
    fun initialize(lockEnabled: Boolean) {
        if (initialized) return
        initialized = true
        if (!lockEnabled) _sessionUnlocked.value = true
    }

    /** The activity stopped at [now] (elapsed realtime); prompts we launch ourselves don't count. */
    fun onBackground(now: Long) {
        if (!authenticating) backgroundedAt = now
    }

    /** Re-locks after more than [RelockAfterMs] away, when the lock is on. */
    fun onForeground(now: Long, lockEnabled: Boolean) {
        val since = backgroundedAt
        backgroundedAt = NotBackgrounded
        if (lockEnabled && since != NotBackgrounded && now - since > RelockAfterMs) {
            _sessionUnlocked.value = false
            _message.value = null
            autoPromptArmed = true
        }
    }

    /** True at most once per lock: whether to show the prompt without a tap. */
    fun takeAutoPrompt(): Boolean {
        if (authenticating || !autoPromptArmed) return false
        autoPromptArmed = false
        return true
    }

    /** The owner authenticated, or the device has no screen lock to check against. */
    fun onAuthenticated() {
        authenticating = false
        _sessionUnlocked.value = true
        _message.value = null
    }

    /** The prompt was dismissed or failed; [message] is shown on the lock screen when not null. */
    fun onAuthenticationFailed(message: String?) {
        authenticating = false
        _message.value = message
    }

    private companion object {
        const val NotBackgrounded = -1L
        const val RelockAfterMs = 60_000L
    }
}
