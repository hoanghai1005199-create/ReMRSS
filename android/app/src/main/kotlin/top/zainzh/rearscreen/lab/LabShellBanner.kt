package top.zainzh.rearscreen.lab

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import top.zainzh.rearscreen.AppCard
import top.zainzh.rearscreen.AppPalette

/**
 * Non-dismissible disclaimer banner shown only inside the `.compat` lab build.
 * Lives under `top.zainzh.rearscreen.lab` so R8 strips it completely when
 * `BuildConfig.LAB_DIAGNOSTICS == false`.
 */
@Composable
internal fun LabDisclaimerBanner(
    dark: Boolean,
    title: String,
    body: String,
    badgeLabel: String = "LAB",
    modifier: Modifier = Modifier,
) {
    // Amber conflict/caution semantic token permitted by MASTER.md.
    val badgeContainer = if (dark) Color(0x33F59E0B) else Color(0x1FD97706)
    val badgeContent = if (dark) Color(0xFFFBBF24) else Color(0xFFB45309)

    AppCard(modifier = modifier.testTag("lab_disclaimer_banner")) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(badgeContainer)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = badgeLabel,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = badgeContent,
                        maxLines = 1,
                    )
                }
                Text(
                    text = title,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AppPalette.text(),
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
            }
            Text(
                text = body,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = AppPalette.secondary(),
            )
        }
    }
}
