package top.zainzh.rearscreen

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import top.zainzh.rearscreen.lab.InMemoryLabOverrideBackend
import top.zainzh.rearscreen.lab.LabCompatibilityOverrides
import top.zainzh.rearscreen.lab.LabOverrideStore
import top.zainzh.rearscreen.lab.LabOverridesScreen
import top.zainzh.rearscreen.lab.RotationPolicyOverride

@RunWith(AndroidJUnit4::class)
class LabOverridesComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComposeTestHostActivity>()

    @Test
    fun fiveDomainOverridesUpdateStoreAndOneTapResetRestoresDefaults() {
        val store = LabOverrideStore(InMemoryLabOverrideBackend())

        compose.setContent {
            var current by remember { mutableStateOf(store.current()) }
            var activeCount by remember { mutableStateOf(store.activeOverrides().size) }
            AppTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 3f, fontScale = 1.4f)) {
                    LabOverridesScreen(
                        overrides = current,
                        activeCount = activeCount,
                        discoveredDisplayCandidates = listOf(1, 2),
                        discoveredTouchCandidates = listOf("/dev/input/event4", "/dev/input/event7"),
                        onUpdate = { next ->
                            store.save(next)
                            current = store.current()
                            activeCount = store.activeOverrides().size
                        },
                        onResetAll = {
                            store.resetAll()
                            current = store.current()
                            activeCount = store.activeOverrides().size
                        },
                        onBack = {},
                    )
                }
            }
        }

        // Initially default: reset button disabled.
        compose.onNodeWithTag("lab_overrides_reset_all_button")
            .assertIsDisplayed()
            .assertIsNotEnabled()

        // Domain 1: Force display candidate 2.
        compose.onNodeWithTag("lab_override_display_row").performClick()
        compose.onNodeWithTag("lab_display_candidate_2").performClick()
        assertEquals(2, store.current().forcedRearDisplayId)

        // Domain 4: Rotation lock 90.
        compose.onNodeWithTag("lab_overrides_list")
            .performScrollToNode(hasTestTag("lab_override_rotation_row"))
        compose.onNodeWithTag("lab_override_rotation_row").performClick()
        compose.onNodeWithTag("lab_override_choice_2").performClick()
        assertEquals(RotationPolicyOverride.LOCK_90, store.current().rotationPolicyOverride)

        // Domain 5: Timeout multiplier 2x.
        compose.onNodeWithTag("lab_overrides_list")
            .performScrollToNode(hasTestTag("lab_override_timeout_row"))
        compose.onNodeWithTag("lab_override_timeout_row").performClick()
        compose.onNodeWithTag("lab_override_choice_1").performClick()
        assertEquals(2, store.current().verificationTimeoutMultiplier)
        assertEquals(3, store.activeOverrides().size)

        // Scroll back to top and tap one-tap reset all.
        compose.onNodeWithTag("lab_overrides_list")
            .performScrollToNode(hasTestTag("lab_overrides_reset_all_button"))
        compose.onNodeWithTag("lab_overrides_reset_all_button")
            .assertIsEnabled()
            .performClick()

        assertEquals(LabCompatibilityOverrides(), store.current())
        assertEquals(0, store.activeOverrides().size)
        compose.onNodeWithTag("lab_overrides_reset_all_button").assertIsNotEnabled()
    }

    @Test
    fun overridesPanelRendersCleanlyInDarkTheme() {
        compose.setContent {
            AppTheme {
                LabOverridesScreen(
                    overrides = LabCompatibilityOverrides(forcedRearDisplayId = 2, verificationTimeoutMultiplier = 3),
                    activeCount = 2,
                    dark = true,
                    onUpdate = {},
                    onResetAll = {},
                    onBack = {},
                )
            }
        }

        compose.onNodeWithTag("lab_overrides_header_card").assertIsDisplayed()
        compose.onNodeWithTag("lab_overrides_reset_all_button").assertIsEnabled()
    }
}
