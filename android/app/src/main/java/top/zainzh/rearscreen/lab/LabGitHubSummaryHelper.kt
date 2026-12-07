package top.zainzh.rearscreen.lab

import java.net.URLEncoder

data class LabGitHubSummary(val text: String, val issueUrl: String)

object LabGitHubSummaryHelper {
    private const val ISSUE_URL = "https://github.com/lhly/ReMRSS/issues/new"

    fun create(draft: LabBundleDraft, preview: LabBundlePreview): LabGitHubSummary {
        val summary = buildString {
            appendLine("联调机型测绘摘要")
            appendLine("采集模式：${draft.captureMode}")
            appendLine("设备：${draft.device.manufacturer} ${draft.device.model}（${draft.device.device}）")
            appendLine("系统：Android ${draft.device.release} / API ${draft.device.sdkInt} / ${draft.device.miuiVersion}")
            appendLine("联调版：${draft.app.versionName}（${draft.app.buildType}）")
            appendLine("已选文件：${preview.entries.count { it.selected }}，共 ${preview.totalSelectedBytes} 字节")
            appendLine("脱敏命中：${preview.redactionCounts.toSortedMap().entries.joinToString { "${it.key}=${it.value}" }.ifEmpty { "无" }}")
            appendLine("已知缺口：")
            if (draft.knownGaps.isEmpty()) appendLine("- 无")
            else draft.knownGaps.forEach { appendLine("- ${it.probe}: ${it.reason} (${it.detail})") }
            appendLine()
            append("采样包仅由志愿者自行选择渠道发送；此链接不包含或上传 ZIP 文件。")
        }
        val sanitized = LabRedactor.redact(summary).text
        val title = LabRedactor.redact("ReMRSS 联调机型测绘：${draft.device.model.ifBlank { "未知机型" }}").text
        val url = "$ISSUE_URL?title=${encode(title)}&body=${encode(sanitized)}"
        return LabGitHubSummary(sanitized, url)
    }

    private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8.name())
}
