package top.zainzh.rearscreen.lab

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog
import top.zainzh.rearscreen.AppActionPair
import top.zainzh.rearscreen.AppCard
import top.zainzh.rearscreen.AppDialogDecisionContent
import top.zainzh.rearscreen.AppDivider
import top.zainzh.rearscreen.AppPageContent
import top.zainzh.rearscreen.AppPalette
import top.zainzh.rearscreen.AppRow
import top.zainzh.rearscreen.AppSection

/** Summary entry card on the lab workbench leading to the 5-domain live overrides panel. */
@Composable
internal fun LabOverridesEntryCard(
    activeCount: Int,
    onOpenOverrides: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AppCard(modifier = modifier.testTag("lab_overrides_entry_card")) {
        AppRow(
            title = "现场实验开关",
            summary = if (activeCount == 0) {
                "选屏、输入、投屏视口、旋转与权限超时（当前全部默认）"
            } else {
                "已生效 $activeCount 项临时覆盖，将自动写入采样包清单"
            },
            value = if (activeCount > 0) "$activeCount" else null,
            modifier = Modifier.testTag("lab_overrides_entry_row"),
            action = onOpenOverrides,
        )
    }
}

private enum class OverridePickerDialog {
    DISPLAY_ID,
    TOUCH_DEVICE,
    INPUT_ROUTING,
    CAST_MODE,
    DENSITY_COMPAT,
    VIEWPORT,
    ROTATION,
    PRIVILEGE_BACKEND,
    TIMEOUT_MULTIPLIER,
}

/**
 * Five-domain live compatibility override panel strictly scoped to L2 `.compat` builds.
 * Top reset-all button restores every domain to clean defaults immediately.
 */
@Composable
internal fun LabOverridesScreen(
    overrides: LabCompatibilityOverrides,
    activeCount: Int,
    discoveredDisplayCandidates: List<Int> = emptyList(),
    discoveredTouchCandidates: List<String> = emptyList(),
    onUpdate: (LabCompatibilityOverrides) -> Unit,
    onResetAll: () -> Unit,
    onBack: () -> Unit,
    dark: Boolean = androidx.compose.foundation.isSystemInDarkTheme(),
    listState: LazyListState = remember { LazyListState() },
) {
    var activeDialog by remember { mutableStateOf<OverridePickerDialog?>(null) }
    val amberContainer = if (dark) Color(0x33F59E0B) else Color(0x1FD97706)
    val amberContent = if (dark) Color(0xFFFBBF24) else Color(0xFFB45309)

    AppPageContent(
        title = "现场实验开关",
        back = onBack,
        backTag = "lab_overrides_back",
        scrollState = listState,
    ) { modifier, header ->
        LazyColumn(
            modifier = modifier.testTag("lab_overrides_list"),
            state = listState,
            contentPadding = PaddingValues(20.dp, header + 12.dp, 20.dp, 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item("reset_header") {
                AppCard(Modifier.testTag("lab_overrides_header_card")) {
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
                            if (activeCount > 0) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(amberContainer)
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                ) {
                                    Text(
                                        text = "$activeCount 项已覆盖",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = amberContent,
                                        maxLines = 1,
                                    )
                                }
                            }
                            Text(
                                text = if (activeCount == 0) "当前全部为默认策略" else "所有非默认项将自动写入采样包",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AppPalette.text(),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("lab_overrides_active_summary")
                                    .semantics {
                                        heading()
                                        liveRegion = LiveRegionMode.Polite
                                    },
                            )
                        }
                        Text(
                            text = "仅覆盖 5 项兼容决策点且严格隔离在联调包内，不影响正式版配置。",
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = AppPalette.secondary(),
                        )
                        TextButton(
                            text = "一键全部恢复默认",
                            onClick = onResetAll,
                            enabled = activeCount > 0,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("lab_overrides_reset_all_button"),
                            minHeight = 48.dp,
                            cornerRadius = 16.dp,
                            colors = if (activeCount > 0) {
                                ButtonDefaults.textButtonColorsPrimary()
                            } else {
                                ButtonDefaults.textButtonColors()
                            },
                        )
                    }
                }
            }

            // 1. Display selection
            item("domain_display_title") { AppSection("1. 背屏选屏") }
            item("domain_display_card") {
                AppCard {
                    AppRow(
                        title = "强制背屏 Display 候选",
                        summary = "覆盖自动选屏策略以验证多屏机型显示 ID",
                        value = overrides.forcedRearDisplayId?.let { "ID $it" } ?: "默认自动",
                        modifier = Modifier.testTag("lab_override_display_row"),
                        action = { activeDialog = OverridePickerDialog.DISPLAY_ID },
                    )
                }
            }

            // 2. Touch input & routing
            item("domain_input_title") { AppSection("2. 触摸输入与路由") }
            item("domain_input_card") {
                AppCard {
                    AppRow(
                        title = "强制触摸输入设备节点",
                        summary = overrides.forcedTouchDevicePath ?: "默认自动匹配背屏触控节点",
                        value = if (overrides.forcedTouchDevicePath != null) "已指定" else "默认",
                        modifier = Modifier.testTag("lab_override_touch_device_row"),
                        action = { activeDialog = OverridePickerDialog.TOUCH_DEVICE },
                    )
                    AppDivider()
                    AppRow(
                        title = "输入路由 / 代理策略",
                        summary = "在直通触控与输入代理间快速切换验证",
                        value = inputRoutingLabel(overrides.inputRoutingOverride),
                        modifier = Modifier.testTag("lab_override_input_routing_row"),
                        action = { activeDialog = OverridePickerDialog.INPUT_ROUTING },
                    )
                }
            }

            // 3. Cast mode, density & viewport
            item("domain_cast_title") { AppSection("3. 投屏模式、密度与视口") }
            item("domain_cast_card") {
                AppCard {
                    AppRow(
                        title = "投屏模式覆盖",
                        summary = "强制直接投放或虚拟投放",
                        value = castModeLabel(overrides.castModeOverride),
                        modifier = Modifier.testTag("lab_override_cast_mode_row"),
                        action = { activeDialog = OverridePickerDialog.CAST_MODE },
                    )
                    AppDivider()
                    AppRow(
                        title = "应用布局密度适配覆盖",
                        summary = "临时强制开启或关闭布局密度重写",
                        value = triStateLabel(overrides.densityCompatOverride),
                        modifier = Modifier.testTag("lab_override_density_row"),
                        action = { activeDialog = OverridePickerDialog.DENSITY_COMPAT },
                    )
                    AppDivider()
                    AppRow(
                        title = "安全区 / 全屏视口覆盖",
                        summary = "在摄像头安全区与全屏视口间快速切换",
                        value = viewportLabel(overrides.viewportOverride),
                        modifier = Modifier.testTag("lab_override_viewport_row"),
                        action = { activeDialog = OverridePickerDialog.VIEWPORT },
                    )
                }
            }

            // 4. Rotation policy
            item("domain_rotation_title") { AppSection("4. 背屏旋转策略") }
            item("domain_rotation_card") {
                AppCard {
                    AppRow(
                        title = "方向锁定 / 跟随策略",
                        summary = "强制固定背屏旋转角或跟随主屏方向",
                        value = rotationLabel(overrides.rotationPolicyOverride),
                        modifier = Modifier.testTag("lab_override_rotation_row"),
                        action = { activeDialog = OverridePickerDialog.ROTATION },
                    )
                }
            }

            // 5. Privilege backend & verification timeout
            item("domain_privilege_title") { AppSection("5. 权限后端与核验超时") }
            item("domain_privilege_card") {
                AppCard {
                    AppRow(
                        title = "权限后端偏好覆盖",
                        summary = "仅在 Shizuku 与 Root 同时可用时生效",
                        value = privilegeBackendLabel(overrides.privilegeBackendOverride),
                        modifier = Modifier.testTag("lab_override_privilege_backend_row"),
                        action = { activeDialog = OverridePickerDialog.PRIVILEGE_BACKEND },
                    )
                    AppDivider()
                    AppRow(
                        title = "启动与读回核验超时放宽",
                        summary = "用于慢响应或异构系统核验排查",
                        value = "${overrides.verificationTimeoutMultiplier}x",
                        modifier = Modifier.testTag("lab_override_timeout_row"),
                        action = { activeDialog = OverridePickerDialog.TIMEOUT_MULTIPLIER },
                    )
                }
            }
        }
    }

    when (activeDialog) {
        OverridePickerDialog.DISPLAY_ID -> DisplayIdOverrideDialog(
            current = overrides.forcedRearDisplayId,
            candidates = discoveredDisplayCandidates,
            onSave = {
                onUpdate(overrides.copy(forcedRearDisplayId = it))
                activeDialog = null
            },
            onDismiss = { activeDialog = null },
        )

        OverridePickerDialog.TOUCH_DEVICE -> TouchDeviceOverrideDialog(
            current = overrides.forcedTouchDevicePath,
            candidates = discoveredTouchCandidates,
            onSave = {
                onUpdate(overrides.copy(forcedTouchDevicePath = it))
                activeDialog = null
            },
            onDismiss = { activeDialog = null },
        )

        OverridePickerDialog.INPUT_ROUTING -> EnumChoiceDialog(
            title = "输入路由 / 代理策略",
            options = InputRoutingOverride.values().toList(),
            selected = overrides.inputRoutingOverride,
            labelOf = ::inputRoutingLabel,
            onSelect = {
                onUpdate(overrides.copy(inputRoutingOverride = it))
                activeDialog = null
            },
            onDismiss = { activeDialog = null },
        )

        OverridePickerDialog.CAST_MODE -> EnumChoiceDialog(
            title = "投屏模式覆盖",
            options = CastModeOverride.values().toList(),
            selected = overrides.castModeOverride,
            labelOf = ::castModeLabel,
            onSelect = {
                onUpdate(overrides.copy(castModeOverride = it))
                activeDialog = null
            },
            onDismiss = { activeDialog = null },
        )

        OverridePickerDialog.DENSITY_COMPAT -> EnumChoiceDialog(
            title = "应用布局密度适配覆盖",
            options = TriStateOverride.values().toList(),
            selected = overrides.densityCompatOverride,
            labelOf = ::triStateLabel,
            onSelect = {
                onUpdate(overrides.copy(densityCompatOverride = it))
                activeDialog = null
            },
            onDismiss = { activeDialog = null },
        )

        OverridePickerDialog.VIEWPORT -> EnumChoiceDialog(
            title = "安全区 / 全屏视口覆盖",
            options = ViewportOverride.values().toList(),
            selected = overrides.viewportOverride,
            labelOf = ::viewportLabel,
            onSelect = {
                onUpdate(overrides.copy(viewportOverride = it))
                activeDialog = null
            },
            onDismiss = { activeDialog = null },
        )

        OverridePickerDialog.ROTATION -> EnumChoiceDialog(
            title = "背屏旋转策略",
            options = RotationPolicyOverride.values().toList(),
            selected = overrides.rotationPolicyOverride,
            labelOf = ::rotationLabel,
            onSelect = {
                onUpdate(overrides.copy(rotationPolicyOverride = it))
                activeDialog = null
            },
            onDismiss = { activeDialog = null },
        )

        OverridePickerDialog.PRIVILEGE_BACKEND -> EnumChoiceDialog(
            title = "权限后端偏好覆盖",
            options = PrivilegeBackendOverride.values().toList(),
            selected = overrides.privilegeBackendOverride,
            labelOf = ::privilegeBackendLabel,
            onSelect = {
                onUpdate(overrides.copy(privilegeBackendOverride = it))
                activeDialog = null
            },
            onDismiss = { activeDialog = null },
        )

        OverridePickerDialog.TIMEOUT_MULTIPLIER -> EnumChoiceDialog(
            title = "核验超时放宽倍率",
            options = listOf(1, 2, 3),
            selected = overrides.verificationTimeoutMultiplier,
            labelOf = { if (it == 1) "1x（默认）" else "${it}x 放宽" },
            onSelect = {
                onUpdate(overrides.copy(verificationTimeoutMultiplier = it))
                activeDialog = null
            },
            onDismiss = { activeDialog = null },
        )

        null -> Unit
    }
}

@Composable
private fun <T> EnumChoiceDialog(
    title: String,
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    WindowDialog(show = true, title = title, onDismissRequest = onDismiss) {
        AppDialogDecisionContent(
            footer = {
                TextButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    minHeight = 48.dp,
                    cornerRadius = 16.dp,
                )
            },
        ) {
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                options.forEachIndexed { index, item ->
                    if (index > 0) AppDivider()
                    val isSelected = item == selected
                    AppRow(
                        title = labelOf(item),
                        summary = null,
                        modifier = Modifier
                            .testTag("lab_override_choice_$index")
                            .selectable(
                                selected = isSelected,
                                role = Role.RadioButton,
                                onClick = { onSelect(item) },
                            ),
                        trailing = {
                            RadioButton(
                                selected = isSelected,
                                onClick = null,
                                modifier = Modifier.clearAndSetSemantics { },
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun DisplayIdOverrideDialog(
    current: Int?,
    candidates: List<Int>,
    onSave: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(current) { mutableStateOf(current?.toString().orEmpty()) }
    var invalid by remember { mutableStateOf(false) }

    WindowDialog(show = true, title = "强制背屏 Display ID", onDismissRequest = onDismiss) {
        AppDialogDecisionContent(
            footer = {
                AppActionPair(
                    secondary = "恢复默认",
                    onSecondary = { onSave(null) },
                    primary = "应用",
                    onPrimary = {
                        val trimmed = draft.trim()
                        if (trimmed.isEmpty()) {
                            onSave(null)
                        } else {
                            val parsed = trimmed.toIntOrNull()
                            if (parsed != null && parsed > 0) onSave(parsed) else invalid = true
                        }
                    },
                    secondaryModifier = Modifier.testTag("lab_display_override_reset"),
                    primaryModifier = Modifier.testTag("lab_display_override_apply"),
                )
            },
        ) {
            if (candidates.isNotEmpty()) {
                Column(Modifier.fillMaxWidth()) {
                    candidates.forEachIndexed { index, displayId ->
                        if (index > 0) AppDivider()
                        AppRow(
                            title = "候选 Display $displayId",
                            summary = null,
                            modifier = Modifier.testTag("lab_display_candidate_$displayId"),
                            action = { onSave(displayId) },
                        )
                    }
                }
            }
            TextField(
                value = draft,
                onValueChange = {
                    draft = it
                    invalid = false
                },
                label = "输入正整数 Display ID（留空为默认自动）",
                textStyle = MiuixTheme.textStyles.main.copy(color = AppPalette.text()),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("lab_display_override_input"),
            )
            if (invalid) {
                Text(
                    text = "请输入大于 0 的整数 Display ID。",
                    fontSize = 13.sp,
                    color = AppPalette.destructive(),
                )
            }
        }
    }
}

@Composable
private fun TouchDeviceOverrideDialog(
    current: String?,
    candidates: List<String>,
    onSave: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(current) { mutableStateOf(current.orEmpty()) }
    var invalid by remember { mutableStateOf(false) }

    WindowDialog(show = true, title = "强制触摸输入设备节点", onDismissRequest = onDismiss) {
        AppDialogDecisionContent(
            footer = {
                AppActionPair(
                    secondary = "恢复默认",
                    onSecondary = { onSave(null) },
                    primary = "应用",
                    onPrimary = {
                        val trimmed = draft.trim()
                        if (trimmed.isEmpty()) {
                            onSave(null)
                        } else if (trimmed.startsWith("/dev/input/")) {
                            onSave(trimmed)
                        } else {
                            invalid = true
                        }
                    },
                    secondaryModifier = Modifier.testTag("lab_touch_override_reset"),
                    primaryModifier = Modifier.testTag("lab_touch_override_apply"),
                )
            },
        ) {
            if (candidates.isNotEmpty()) {
                Column(Modifier.fillMaxWidth()) {
                    candidates.forEachIndexed { index, path ->
                        if (index > 0) AppDivider()
                        AppRow(
                            title = path,
                            summary = null,
                            modifier = Modifier.testTag("lab_touch_candidate_$index"),
                            action = { onSave(path) },
                        )
                    }
                }
            }
            TextField(
                value = draft,
                onValueChange = {
                    draft = it
                    invalid = false
                },
                label = "输入 /dev/input/eventX（留空为默认）",
                textStyle = MiuixTheme.textStyles.main.copy(color = AppPalette.text()),
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("lab_touch_override_input"),
            )
            if (invalid) {
                Text(
                    text = "设备节点路径必须以 /dev/input/ 开头。",
                    fontSize = 13.sp,
                    color = AppPalette.destructive(),
                )
            }
        }
    }
}

private fun inputRoutingLabel(value: InputRoutingOverride) = when (value) {
    InputRoutingOverride.DEFAULT -> "默认自动"
    InputRoutingOverride.FORCE_INPUT_PROXY -> "强制输入代理"
    InputRoutingOverride.FORCE_DIRECT_TOUCH -> "强制直通触控"
}

private fun castModeLabel(value: CastModeOverride) = when (value) {
    CastModeOverride.DEFAULT -> "默认自动"
    CastModeOverride.FORCE_DIRECT -> "强制直接投放"
    CastModeOverride.FORCE_VIRTUAL -> "强制虚拟投放"
}

private fun triStateLabel(value: TriStateOverride) = when (value) {
    TriStateOverride.DEFAULT -> "默认"
    TriStateOverride.FORCE_ON -> "强制开启"
    TriStateOverride.FORCE_OFF -> "强制关闭"
}

private fun viewportLabel(value: ViewportOverride) = when (value) {
    ViewportOverride.DEFAULT -> "默认"
    ViewportOverride.FORCE_SAFE_AREA -> "强制安全区"
    ViewportOverride.FORCE_FULL_VIEWPORT -> "强制全屏视口"
}

private fun rotationLabel(value: RotationPolicyOverride) = when (value) {
    RotationPolicyOverride.DEFAULT -> "默认"
    RotationPolicyOverride.LOCK_0 -> "锁定 0°"
    RotationPolicyOverride.LOCK_90 -> "锁定 90°"
    RotationPolicyOverride.LOCK_180 -> "锁定 180°"
    RotationPolicyOverride.LOCK_270 -> "锁定 270°"
    RotationPolicyOverride.FOLLOW_MAIN -> "跟随主屏"
}

private fun privilegeBackendLabel(value: PrivilegeBackendOverride) = when (value) {
    PrivilegeBackendOverride.DEFAULT -> "默认"
    PrivilegeBackendOverride.PREFER_SHIZUKU -> "优先 Shizuku"
    PrivilegeBackendOverride.PREFER_ROOT -> "优先 Root"
}
