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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.window.WindowDialog
import top.zainzh.rearscreen.AppActionPair
import top.zainzh.rearscreen.AppCard
import top.zainzh.rearscreen.AppDialogDecisionContent
import top.zainzh.rearscreen.AppPalette
import top.zainzh.rearscreen.AppRow
import top.zainzh.rearscreen.AppToggle

/**
 * Persistent top banner displayed while formal release isolation is active,
 * or non-destructive conflict warning when privilege is unavailable.
 */
@Composable
internal fun LabIsolationStatusBanner(
    snapshot: LabReleaseIsolationSnapshot,
    dark: Boolean,
    onRestore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val amberContainer = if (dark) Color(0x33F59E0B) else Color(0x1FD97706)
    val amberContent = if (dark) Color(0xFFFBBF24) else Color(0xFFB45309)

    when {
        snapshot.showPersistentRestoreBanner -> {
            AppCard(modifier = modifier.testTag("lab_isolation_restore_banner")) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(amberContainer)
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = "已隔离",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = amberContent,
                                maxLines = 1,
                            )
                        }
                        Text(
                            text = "正式版已临时停用（数据完整保留）",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AppPalette.text(),
                            modifier = Modifier
                                .weight(1f)
                                .semantics {
                                    heading()
                                    liveRegion = LiveRegionMode.Polite
                                },
                        )
                    }
                    Text(
                        text = "已暂停 ${snapshot.formalPackageName} 的后台服务与系统广播。测试结束后请点击下方按钮原样恢复。",
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = AppPalette.secondary(),
                    )
                    TextButton(
                        text = "立即恢复正式版",
                        onClick = onRestore,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("lab_isolation_restore_button"),
                        minHeight = 48.dp,
                        cornerRadius = 16.dp,
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                }
            }
        }

        snapshot.showConflictWarningBanner -> {
            AppCard(modifier = modifier.testTag("lab_isolation_conflict_banner")) {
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
                                .background(amberContainer)
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = "冲突提醒",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = amberContent,
                                maxLines = 1,
                            )
                        }
                        Text(
                            text = "检测到正式版正在启用",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AppPalette.text(),
                            modifier = Modifier
                                .weight(1f)
                                .semantics { heading() },
                        )
                    }
                    Text(
                        text = "正式版后台广播或通知监听可能干扰联调结果。请先在首页授权 Shizuku/Root 以启用一键无损隔离，或前往系统应用设置手动暂时停用正式版。",
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = AppPalette.secondary(),
                    )
                }
            }
        }
    }
}

/** Control card inside the lab workbench for toggling lossless formal release isolation. */
@Composable
internal fun LabIsolationControlCard(
    snapshot: LabReleaseIsolationSnapshot,
    onRequestEnable: () -> Unit,
    onRestore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AppCard(modifier = modifier.testTag("lab_isolation_control_card")) {
        when {
            !snapshot.installed -> {
                AppRow(
                    title = "正式版隔离",
                    summary = "未检测到正式版（${snapshot.formalPackageName}），无需隔离。",
                )
            }

            snapshot.canToggleIsolation -> {
                val summary = if (snapshot.isolated) {
                    "已临时停用正式版后台服务与广播，全部配置、壁纸与模组数据完整保留。"
                } else {
                    "临时停用正式版防止抢占背屏，不删除任何配置、壁纸与模组数据。"
                }
                AppToggle(
                    title = "正式版隔离",
                    summary = summary,
                    checked = snapshot.isolated,
                    modifier = Modifier.testTag("lab_isolation_toggle"),
                    onChange = { enable ->
                        if (enable) onRequestEnable() else onRestore()
                    },
                )
            }

            else -> {
                AppRow(
                    title = "正式版隔离",
                    summary = "连接 Shizuku 或 Root 后即可一键临时隔离正式版；当前仅提供冲突检测提醒。",
                )
            }
        }
    }
}

/** Anti-forgetfulness confirmation modal required before disabling the formal release package. */
@Composable
internal fun LabIsolationConfirmDialog(
    show: Boolean,
    formalPackageName: String = FORMAL_PACKAGE_NAME,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    WindowDialog(
        show = show,
        title = "确认临时隔离正式版？",
        onDismissRequest = onDismiss,
    ) {
        AppDialogDecisionContent(
            modifier = Modifier.testTag("lab_isolation_confirm_dialog"),
            footer = {
                AppActionPair(
                    secondary = "取消",
                    onSecondary = onDismiss,
                    primary = "确认临时隔离",
                    onPrimary = onConfirm,
                    secondaryModifier = Modifier.testTag("lab_isolation_confirm_cancel"),
                    primaryModifier = Modifier.testTag("lab_isolation_confirm_button"),
                )
            },
        ) {
            Text(
                text = "将通过 pm disable-user 临时停用正式版（$formalPackageName），彻底阻断其后台广播、充电动画与通知监听干扰。",
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = AppPalette.text(),
            )
            Text(
                text = "• 正式版全部设置、壁纸、规则与模组数据 100% 保留，不会被清除。\n• 联调期间首页顶部会常驻「立即恢复正式版」按钮。\n• 兜底恢复方式：即便先卸载了联调版，也可随时前往「系统设置 → 应用管理 → 映桥 → 启用」原样恢复正式版。",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = AppPalette.secondary(),
                modifier = Modifier.testTag("lab_isolation_fallback_guidance"),
            )
        }
    }
}

/** Post-export prompt reminding volunteers to restore the formal release when isolation is still active. */
@Composable
internal fun LabPostExportRestoreDialog(
    show: Boolean,
    onRestoreNow: () -> Unit,
    onKeepIsolated: () -> Unit,
) {
    WindowDialog(
        show = show,
        title = "是否立即恢复正式版？",
        onDismissRequest = onKeepIsolated,
    ) {
        AppDialogDecisionContent(
            modifier = Modifier.testTag("lab_post_export_restore_dialog"),
            footer = {
                AppActionPair(
                    secondary = "暂保持隔离",
                    onSecondary = onKeepIsolated,
                    primary = "立即恢复正式版",
                    onPrimary = onRestoreNow,
                    secondaryModifier = Modifier.testTag("lab_post_export_restore_later"),
                    primaryModifier = Modifier.testTag("lab_post_export_restore_confirm"),
                )
            },
        ) {
            Text(
                text = "联调采样包已准备完毕。当前正式版仍处于临时隔离态；若测试已结束，建议立即一键恢复日常使用。",
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = AppPalette.secondary(),
            )
        }
    }
}
