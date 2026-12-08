"""确定性文本脱敏与联调采样包隐私红线扫描。"""

import re


def _field_redaction(marker):
    def replace(match):
        value = match.group("value")
        if len(value) >= 2 and value[0] == value[-1] and value[0] in {"\"", "'"}:
            replacement_value = value[0] + marker + value[-1]
        else:
            replacement_value = marker
        return match.group(1) + replacement_value

    return replace


_RULES = (
    ("authorization", re.compile(r"(?i)(\b(?:authorization\s*[\"']?\s*[:=]\s*[\"']?(?:bearer\s+)?|bearer\s+))[^\s,;}\"']+"), r"\1[REDACTED_TOKEN]"),
    ("cookie", re.compile(r"(?i)\b(?:set-cookie|cookie)\s*[:=]\s*[^\r\n]+"), "[REDACTED_COOKIE]"),
    ("credential_field", re.compile(r"(?i)(\b(?:access_token|refresh_token|token|password|passwd)\s*[\"']?\s*[:=]\s*[\"']?)([^\s,;}\"']+)([\"']?)"), r"\1[REDACTED_CREDENTIAL]\3"),
    ("email", re.compile(r"\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}\b", re.I), "[REDACTED_EMAIL]"),
    # A bare 13-digit value is commonly an Android timestamp in JSON. Keep it
    # intact so redaction cannot turn a numeric timestamp into invalid JSON;
    # 11-digit phone numbers and formatted international numbers still match.
    ("phone", re.compile(r"(?<!\w)(?!\d{13}(?!\d))(?:\+\d{1,3}[ -]?)?(?:\d[ -]?){9,14}\d(?!\w)"), "[REDACTED_PHONE]"),
    ("imei_meid", re.compile(r"(?i)\b(?:imei|meid)\s*[:=]?\s*[0-9a-f-]{14,18}\b"), "[REDACTED_DEVICE_ID]"),
    ("raw_serial_property", re.compile(r"(?i)\b(?:ro\.(?:boot\.)?serialno|ro\.ril\.oem\.sno|(?:device)?serial(?:number)?)\s*[:=]\s*[^\s,;}]+"), "[REDACTED_SERIAL]"),
    ("android_id", re.compile(r"(?i)\b(?:android_id|ssa_id)\s*[:=]\s*[^\s,;}]+"), "[REDACTED_DEVICE_ID]"),
    ("mac_address", re.compile(r"(?i)\b(?:[0-9a-f]{2}:){5}[0-9a-f]{2}\b"), "[REDACTED_MAC]"),
    ("account", re.compile(r"(?i)(\b(?:Account\s*\{\s*name|account(?:Name|_name)|user(?:Name|_name)|username)\s*[\"']?\s*[:=]\s*)(?P<value>\"(?:\\.|[^\"\\])*\"|'(?:\\.|[^'\\])*'|[^,}\r\n]+)"), _field_redaction("[REDACTED_ACCOUNT]")),
    ("notification_content", re.compile(r"(?i)(\b(?:android\.(?:text|bigText|subText|title|summaryText)|tickerText)\s*[\"']?\s*[:=]\s*)(?P<value>\"(?:\\.|[^\"\\])*\"|'(?:\\.|[^'\\])*'|[^,}\r\n]+)"), _field_redaction("[REDACTED_NOTIFICATION]")),
    ("clipboard_content", re.compile(r"(?i)(\b(?:mPrimaryClip|ClipData|clipboard(?:Content|Text)?)\s*[\"']?\s*(?:[=:]\s*|\{\s*))(?P<value>\"(?:\\.|[^\"\\])*\"|'(?:\\.|[^'\\])*'|[^,\r\n]+)"), _field_redaction("[REDACTED_CLIPBOARD]")),
)

_IMEI_BARE = re.compile(r"(?<!\d)\d{15}(?!\d)")
_MEID_BARE = re.compile(r"(?<![A-Fa-f0-9])[A-Fa-f0-9]{14}(?![A-Fa-f0-9])")
_LOGCAT_LINE = re.compile(
    r"^(?P<prefix>.*?)(?P<process>(?:[A-Za-z0-9_]+\.)+[A-Za-z0-9_.]+)?"
    r"\s*(?P<level>[VDIWEAF])/((?P<tag>[^:\s]+)):\s*(?P<body>.*)$"
)
_ALLOWED_PACKAGE_PREFIX = "top.zainzh.rearscreen"
_ALLOWED_APP_TAG_PREFIXES = (
    "ReMRSS", "MRSS", "RearScreen", "TaskService", "VirtualRear", "AiRearWallpaper", "RearCompatibility",
)
_ALLOWED_SYSTEM_TAGS = {
    "DisplayManager", "WindowManager", "ActivityTaskManager", "InputDispatcher",
    "AndroidRuntime", "Shizuku",
}
REDACTION_RULE_NAMES = (
    "authorization", "cookie", "credential_field", "email", "phone", "imei_meid", "raw_serial_property",
    "android_id", "mac_address", "account", "notification_content", "clipboard_content",
    "third_party_log",
)


def _is_relevant_log_line(line):
    match = _LOGCAT_LINE.match(line)
    if not match:
        return True
    package = match.group("process")
    tag = match.group("tag")
    if package and (package == _ALLOWED_PACKAGE_PREFIX or package.startswith(_ALLOWED_PACKAGE_PREFIX + ".")):
        return True
    if tag in _ALLOWED_SYSTEM_TAGS or tag.startswith(_ALLOWED_APP_TAG_PREFIXES):
        return True
    return False


def redact_text(text):
    """返回脱敏文本与各规则命中次数；重复处理结果稳定且幂等。"""
    if not isinstance(text, str):
        raise TypeError("text must be str")

    counts = {}
    lines = []
    for line in text.splitlines(keepends=True):
        if not _is_relevant_log_line(line.rstrip("\r\n")):
            counts["third_party_log"] = counts.get("third_party_log", 0) + 1
            continue
        lines.append(line)
    result = "".join(lines)

    result, count = _IMEI_BARE.subn("[REDACTED_DEVICE_ID]", result)
    if count:
        counts["imei_meid"] = counts.get("imei_meid", 0) + count
    result, count = _MEID_BARE.subn("[REDACTED_DEVICE_ID]", result)
    if count:
        counts["imei_meid"] = counts.get("imei_meid", 0) + count

    for rule, pattern, replacement in _RULES:
        result, count = pattern.subn(replacement, result)
        if count:
            counts[rule] = counts.get(rule, 0) + count

    findings = scan_sensitive_text(result)
    if findings:
        raise ValueError("redaction left sensitive content: " + "; ".join(findings))
    return result, counts


def scan_sensitive_text(text):
    """返回每条未脱敏隐私红线或无关第三方业务日志的说明。"""
    findings = []
    for rule, pattern, _replacement in _RULES:
        match = pattern.search(text)
        if match:
            # Field labels remain useful structural context after their payload is replaced.
            if rule in {"authorization", "notification_content", "clipboard_content", "account", "credential_field"} and "[REDACTED_" in match.group(0):
                continue
            findings.append("sensitive content: " + rule)
    if _IMEI_BARE.search(text):
        findings.append("sensitive content: imei_meid")
    if _MEID_BARE.search(text):
        findings.append("sensitive content: imei_meid")

    for line_number, line in enumerate(text.splitlines(), start=1):
        match = _LOGCAT_LINE.match(line)
        if match and not _is_relevant_log_line(line):
            package = match.group("process") or "unknown process"
            findings.append(f"unrelated third-party log at line {line_number}: {package}")
    return findings
