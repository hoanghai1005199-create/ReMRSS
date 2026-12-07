package top.zainzh.rearscreen.lab

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.zainzh.rearscreen.AppCard
import top.zainzh.rearscreen.AppPalette

/**
 * Controlled single-incident capture card inside the `.compat` lab workbench.
 * Uses the permitted recording red indicator for active capture and caps sessions at 3 minutes / 5 MiB.
 */
@Composable
internal fun LabSessionCaptureCard(
    sessionState: LabSessionCaptureState,
    onStartCapture: () -> Unit,
    onStopCapture: () -> Unit,
    onAttachScreenshot: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    AppCard(modifier = modifier.testTag("lab_session_capture_card")) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (sessionState) {
                is LabSessionCaptureState.RECORDING -> {
                    val progress = (sessionState.elapsedMs.toFloat() / MAX_SESSION_CAPTURE_DURATION_MS.toFloat())
                        .coerceIn(0f, 1f)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(AppPalette.destructive()),
                        )
                        Text(
                            text = "正在单次录证",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AppPalette.text(),
                            modifier = Modifier
                                .weight(1f)
                                .semantics {
                                    heading()
                                    liveRegion = LiveRegionMode.Polite
                                },
                        )
                        Text(
                            text = "${formatCaptureDuration(sessionState.elapsedMs)} / 3:00",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = AppPalette.destructive(),
                            modifier = Modifier.testTag("lab_session_elapsed_text"),
                        )
                    }
                    Text(
                        text = buildString {
                            append("请立即复现一次具体问题，完成后点击停止；达到 3 分钟自动封顶。剩余 ")
                            append(formatCaptureDuration(sessionState.remainingMs))
                            if (sessionState.attachedScreenshotsCount > 0) {
                                append(" · 已附带 ${sessionState.attachedScreenshotsCount} 张可选截图（预览页默认不勾选）")
                            }
                        },
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = AppPalette.secondary(),
                        modifier = Modifier.testTag("lab_session_recording_summary"),
                    )
                    LinearProgressIndicator(
                        progress = progress,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("lab_session_progress"),
                    )
                    if (onAttachScreenshot != null) {
                        TextButton(
                            text = "附加当前背屏截图（可选，默认不选）",
                            onClick = onAttachScreenshot,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("lab_session_attach_screenshot_button"),
                            minHeight = 48.dp,
                            cornerRadius = 16.dp,
                            colors = ButtonDefaults.textButtonColors(),
                        )
                    }
                    TextButton(
                        text = "停止录证并预览",
                        onClick = onStopCapture,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("lab_session_stop_button"),
                        minHeight = 48.dp,
                        cornerRadius = 16.dp,
                        colors = ButtonDefaults.textButtonColorsPrimary().copy(
                            color = AppPalette.destructive(),
                            textColor = AppPalette.onDestructive(),
                        ),
                    )
                }

                LabSessionCaptureState.IDLE,
                is LabSessionCaptureState.COMPLETED,
                -> {
                    Text(
                        text = "单次录证",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = AppPalette.text(),
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = "围绕单次故障复现记录前后状态快照、同操作关联故障记录与定向脱敏日志；满 3 分钟自动停止，归档硬性封顶 5 MiB，可选截图默认不勾选。",
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = AppPalette.secondary(),
                    )
                    TextButton(
                        text = "开始单次录证",
                        onClick = onStartCapture,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("lab_session_start_button"),
                        minHeight = 48.dp,
                        cornerRadius = 16.dp,
                        colors = ButtonDefaults.textButtonColors(),
                    )
                }
            }
        }
    }
}

internal fun formatCaptureDuration(durationMs: Long): String {
    val totalSeconds = (durationMs.coerceAtLeast(0L)) / 1000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "%d:%02d".format(minutes, seconds)
}
