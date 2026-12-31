package com.netflow.predict.ui

import androidx.annotation.StringRes
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.netflow.predict.R
import com.netflow.predict.ui.screens.home.HomeScreen
import com.netflow.predict.ui.screens.lock.LockScreen
import com.netflow.predict.ui.screens.onboarding.OnboardingScreen
import com.netflow.predict.ui.state.HomeUiState
import com.netflow.predict.ui.state.MonitorStatus
import com.netflow.predict.ui.state.ThemePreference
import com.netflow.predict.ui.theme.NetFlowTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Compose UI tests for the stateless screens in their first-run states.
 * Run with: ./gradlew :app:connectedDebugAndroidTest
 */
@RunWith(AndroidJUnit4::class)
class ScreenStatesTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun string(@StringRes id: Int): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    // ── Onboarding ───────────────────────────────────────────────────────────

    @Test
    fun onboarding_showsDisclosureBeforeTheConsentAction() {
        composeTestRule.setContent {
            NetFlowTheme(theme = ThemePreference.DARK) {
                OnboardingScreen(consentDenied = false, onStartMonitoring = {}, onNotNow = {})
            }
        }

        composeTestRule.onNodeWithText(string(R.string.onboarding_disclosure_vpn_title)).assertIsDisplayed()
        composeTestRule.onNodeWithText(string(R.string.onboarding_disclosure_inspect_title)).assertIsDisplayed()
        composeTestRule.onNodeWithText(string(R.string.onboarding_disclosure_local_title)).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(string(R.string.onboarding_start)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun onboarding_startAndNotNowCallTheirActions() {
        var started = 0
        var skipped = 0
        composeTestRule.setContent {
            NetFlowTheme(theme = ThemePreference.LIGHT) {
                OnboardingScreen(
                    consentDenied = false,
                    onStartMonitoring = { started++ },
                    onNotNow = { skipped++ },
                )
            }
        }

        composeTestRule.onNodeWithText(string(R.string.onboarding_start)).performScrollTo().performClick()
        composeTestRule.onNodeWithText(string(R.string.onboarding_not_now)).performScrollTo().performClick()

        assertEquals(1, started)
        assertEquals(1, skipped)
    }

    @Test
    fun onboarding_explainsDeniedConsent() {
        composeTestRule.setContent {
            NetFlowTheme(theme = ThemePreference.DARK) {
                OnboardingScreen(consentDenied = true, onStartMonitoring = {}, onNotNow = {})
            }
        }

        composeTestRule.onNodeWithText(string(R.string.onboarding_consent_denied)).performScrollTo().assertIsDisplayed()
    }

    // ── Home ─────────────────────────────────────────────────────────────────

    @Test
    fun home_withNoDataShowsTheEmptyStateAndStartAction() {
        var started = 0
        composeTestRule.setContent {
            NetFlowTheme(theme = ThemePreference.DARK) {
                HomeScreen(
                    state = HomeUiState(loading = false, status = MonitorStatus.OFF),
                    consentDenied = false,
                    onStartMonitoring = { started++ },
                    onStopMonitoring = {},
                    onFixIssue = {},
                    onNavigateToActivity = {},
                    onNavigateToInsights = {},
                    onNavigateToApps = {},
                    onNavigateToApp = {},
                    onNavigateToConnection = {},
                    onNavigateToDomain = {},
                )
            }
        }

        composeTestRule.onNodeWithText(string(R.string.status_off)).assertIsDisplayed()
        composeTestRule.onNodeWithText(string(R.string.home_empty_title)).assertIsDisplayed()
        composeTestRule.onNodeWithText(string(R.string.home_start_monitoring)).performClick()

        assertEquals(1, started)
    }

    // ── Lock ─────────────────────────────────────────────────────────────────

    @Test
    fun lock_unlockButtonRequestsAuthentication() {
        var requests = 0
        composeTestRule.setContent {
            NetFlowTheme(theme = ThemePreference.SYSTEM) {
                LockScreen(onUnlock = { requests++ }, message = null)
            }
        }

        composeTestRule.onNodeWithText(string(R.string.lock_title)).assertIsDisplayed()
        composeTestRule.onNodeWithText(string(R.string.lock_unlock)).performClick()

        assertEquals(1, requests)
    }
}
