package top.zainzh.rearscreen

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import top.zainzh.rearscreen.lab.LabIsolationConfirmDialog
import top.zainzh.rearscreen.lab.LabIsolationControlCard
import top.zainzh.rearscreen.lab.LabIsolationStatusBanner
import top.zainzh.rearscreen.lab.LabPostExportRestoreDialog
import top.zainzh.rearscreen.lab.LabReleaseIsolationSnapshot

@RunWith(AndroidJUnit4::class)
class LabReleaseIsolationComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComposeTestHostActivity>()

    @Test
    fun isolationFlowShowsConfirmationWithFallbackGuidanceAndPersistentRestoreBanner() {
        var confirmed = false
        var restored = false

        compose.setContent {
            var isolated by remember { mutableStateOf(false) }
            var showConfirm by remember { mutableStateOf(false) }
            val snapshot = LabReleaseIsolationSnapshot(
                installed = true,
                formalEnabled = !isolated,
                privilegedConnected = true,
                isolated = isolated,
                wasEnabledBefore = true,
                restoredAfterCapture = false,
                mode = if (isolated) "PM_DISABLE_USER" else "NONE",
                showConflictWarningBanner = false,
                showPersistentRestoreBanner = isolated,
                canToggleIsolation = true,
                lastError = null,
            )

            AppTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 3f, fontScale = 1.5f)) {
                    Column {
                        LabIsolationStatusBanner(
                            snapshot = snapshot,
                            dark = false,
                            onRestore = {
                                restored = true
                                isolated = false
                            },
                        )
                        LabIsolationControlCard(
                            snapshot = snapshot,
                            onRequestEnable = { showConfirm = true },
                            onRestore = {
                                restored = true
                                isolated = false
                            },
                        )
                    }
                    LabIsolationConfirmDialog(
                        show = showConfirm,
                        onConfirm = {
                            confirmed = true
                            showConfirm = false
                            isolated = true
                        },
                        onDismiss = { showConfirm = false },
                    )
                }
            }
        }

        compose.onNodeWithTag("lab_isolation_toggle").assertIsDisplayed().performClick()
        compose.onNodeWithTag("lab_isolation_confirm_dialog").assertIsDisplayed()
        compose.onNodeWithTag("lab_isolation_fallback_guidance").assertIsDisplayed()
        compose.onNodeWithTag("lab_isolation_confirm_button").performClick()

        assertTrue(confirmed)
        compose.onNodeWithTag("lab_isolation_restore_banner").assertIsDisplayed()
        compose.onNodeWithTag("lab_isolation_restore_button").performClick()
        assertTrue(restored)
    }

    @Test
    fun unprivilegedConflictWarningAndPostExportRestorePromptRenderInDarkMode() {
        var restoreAfterExport = false
        val conflictSnapshot = LabReleaseIsolationSnapshot(
            installed = true,
            formalEnabled = true,
            privilegedConnected = false,
            isolated = false,
            wasEnabledBefore = null,
            restoredAfterCapture = null,
            mode = "CONFLICT_WARN_ONLY",
            showConflictWarningBanner = true,
            showPersistentRestoreBanner = false,
            canToggleIsolation = false,
            lastError = null,
        )

        compose.setContent {
            var showPostExport by remember { mutableStateOf(true) }
            AppTheme {
                LabIsolationStatusBanner(
                    snapshot = conflictSnapshot,
                    dark = true,
                    onRestore = {},
                )
                LabPostExportRestoreDialog(
                    show = showPostExport,
                    onRestoreNow = {
                        restoreAfterExport = true
                        showPostExport = false
                    },
                    onKeepIsolated = { showPostExport = false },
                )
            }
        }

        compose.onNodeWithTag("lab_isolation_conflict_banner").assertIsDisplayed()
        compose.onNodeWithTag("lab_post_export_restore_dialog").assertIsDisplayed()
        compose.onNodeWithText("立即恢复正式版").performClick()
        assertTrue(restoreAfterExport)
    }
}
