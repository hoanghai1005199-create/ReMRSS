"""联调采样包 manifest v1 的公开契约常量。"""

SCHEMA_VERSION = 1
CAPTURE_SOURCES = ("L2_LAB_APK", "L3_ADB_TOOL")
CAPTURE_MODES = ("DEVICE_PROBE", "SESSION_CAPTURE", "CRASH_AND_PRIVILEGE")
FILE_CATEGORIES = ("snapshot", "log", "diagnostics", "attachment")
ARCHIVE_DIRECTORIES = {
    "snapshots": "snapshot",
    "logs": "log",
    "diagnostics": "diagnostics",
    "attachments": "attachment",
}
FORMAL_PACKAGE_NAME = "top.zainzh.rearscreen"
RELEASE_ISOLATION_MODES = ("NONE", "PM_DISABLE_USER", "CONFLICT_WARN_ONLY")
REDACTION_POLICY_VERSION = 1
