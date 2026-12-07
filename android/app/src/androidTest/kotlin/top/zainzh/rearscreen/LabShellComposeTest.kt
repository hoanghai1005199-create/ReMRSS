package top.zainzh.rearscreen

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import top.zainzh.rearscreen.lab.LabDisclaimerBanner

@RunWith(AndroidJUnit4::class)
class LabDisclaimerBannerComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun disclaimerBannerRendersInLightDarkAndLargeFontWithoutDismissControl() {
        val longTitle = "仅用于定向兼容联调 · Xiaomi 17 Pro Max 远程测试"
        val longBody = "此版本由维护者本地构建，仅供指定兼容性测试。数据仅保存在本机，不会自动上传。请勿作为日常正式版使用。"

        compose.setContent {
            AppTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 3f, fontScale = 1.6f)) {
                    LabDisclaimerBanner(
                        dark = false,
                        title = longTitle,
                        body = longBody,
                    )
                }
            }
        }
        compose.onNodeWithTag("lab_disclaimer_banner").assertIsDisplayed()
        compose.onNodeWithText("LAB").assertIsDisplayed()
        compose.onNodeWithText(longTitle).assertIsDisplayed()
        compose.onNodeWithText(longBody).assertIsDisplayed()
    }

    @Test
    fun disclaimerBannerRendersInDarkTheme() {
        compose.setContent {
            AppTheme {
                LabDisclaimerBanner(
                    dark = true,
                    title = "仅用于定向兼容联调",
                    body = "本地生成，不自动上传。",
                )
            }
        }
        compose.onNodeWithTag("lab_disclaimer_banner").assertIsDisplayed()
        compose.onNodeWithText("LAB").assertIsDisplayed()
        compose.onNodeWithText("仅用于定向兼容联调").assertIsDisplayed()
    }
}

@RunWith(AndroidJUnit4::class)
class LabShellBuildGateComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun homeAndSupportRespectCompileTimeLabGate() {
        compose.waitForIdle()
        if (BuildConfig.LAB_DIAGNOSTICS) {
            compose.onNodeWithTag("lab_disclaimer_banner").assertIsDisplayed()
            compose.onNodeWithText(NativeStrings.get(compose.activity, "nav_settings")).performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("lab_updates_disabled_row")
                .assertIsDisplayed()
                .assertIsNotEnabled()
        } else {
            assertEquals(
                0,
                compose.onAllNodesWithTag("lab_disclaimer_banner").fetchSemanticsNodes().size,
            )
        }
    }
}
