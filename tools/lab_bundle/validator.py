"""联调采样包构建与独立 ZIP 契约校验。"""

import hashlib
import json
import re
import zipfile
from datetime import datetime, timedelta
from pathlib import PurePosixPath

from .contract import (
    ARCHIVE_DIRECTORIES,
    CAPTURE_MODES,
    CAPTURE_SOURCES,
    FILE_CATEGORIES,
    FORMAL_PACKAGE_NAME,
    REDACTION_POLICY_VERSION,
    RELEASE_ISOLATION_MODES,
    SCHEMA_VERSION,
)
from .redaction import REDACTION_RULE_NAMES, redact_text, scan_sensitive_text


_SHA256 = re.compile(r"^[0-9a-fA-F]{64}$")
_ANDROID_PATH_ROOT = r"(?:dev|data|system|vendor|proc|sys|storage|sdcard|apex)"
_HOST_ABSOLUTE_PATH = re.compile(
    r"(?i)(?:"
    r"(?<![\w])(?:[a-z]:[\\/])[^\s\"'<>|]+|"
    r"(?<![\w/])\\\\[^\\/\s]+[\\/][^\\/\s]+(?:[\\/][^\s\"'<>|]*)?|"
    rf"(?<![\w:/])/(?!{_ANDROID_PATH_ROOT}(?:/|$))[^\s\"'<>|]+|"
    rf"file:///(?!{_ANDROID_PATH_ROOT}(?:/|$))[^\s\"'<>|]+|"
    rf"(?i:\b[\w.-]+\s*:\s*/)(?!/)(?!{_ANDROID_PATH_ROOT}(?:/|$))[^\s\"'<>|]+"
    r")"
)
_TOP_LEVEL = {
    "schemaVersion", "captureSource", "captureMode", "timeWindow", "app", "device",
    "releaseIsolation", "activeOverrides", "files", "redaction", "truncation",
    "knownGaps", "correlatedOperationIds",
}
def _object(value, field, required, errors):
    if not isinstance(value, dict):
        errors.append(f"{field} must be an object")
        return {}
    for key in sorted(required):
        if key not in value:
            errors.append(f"{field}.{key} is required")
    for key in sorted(set(value) - set(required)):
        errors.append(f"{field}.{key} is not permitted")
    return value


def _string(value, field, errors, nonempty=False):
    if not isinstance(value, str) or (nonempty and not value.strip()):
        errors.append(f"{field} must be a{' non-empty' if nonempty else ''} string")


def _integer(value, field, errors, minimum=None):
    if isinstance(value, bool) or not isinstance(value, int):
        errors.append(f"{field} must be an integer")
    elif minimum is not None and value < minimum:
        errors.append(f"{field} must be >= {minimum}")


def _boolean(value, field, errors):
    if not isinstance(value, bool):
        errors.append(f"{field} must be a boolean")


def _array(value, field, errors):
    if not isinstance(value, list):
        errors.append(f"{field} must be an array")
        return []
    return value


def _validate_manifest(manifest):
    errors = []
    root = _object(manifest, "manifest", _TOP_LEVEL, errors)
    if "schemaVersion" in root:
        if isinstance(root["schemaVersion"], bool) or not isinstance(root["schemaVersion"], int) or root["schemaVersion"] != SCHEMA_VERSION:
            errors.append(f"schemaVersion must be {SCHEMA_VERSION}")
    if "captureSource" in root and root["captureSource"] not in CAPTURE_SOURCES:
        errors.append("captureSource must be one of " + ", ".join(CAPTURE_SOURCES))
    if "captureMode" in root and root["captureMode"] not in CAPTURE_MODES:
        errors.append("captureMode must be one of " + ", ".join(CAPTURE_MODES))
    if root.get("captureSource") == "L2_LAB_APK" and root.get("captureMode") == "CRASH_AND_PRIVILEGE":
        errors.append("L2_LAB_APK does not support captureMode CRASH_AND_PRIVILEGE")

    time_window = _object(root.get("timeWindow"), "timeWindow", {
        "startedAtUtc", "endedAtUtc", "durationMs", "autoStopped", "stopReason",
    }, errors)
    for key in ("startedAtUtc", "endedAtUtc", "stopReason"):
        if key in time_window:
            _string(time_window[key], "timeWindow." + key, errors, nonempty=True)
            if key != "stopReason" and isinstance(time_window[key], str):
                try:
                    timestamp = datetime.fromisoformat(time_window[key].replace("Z", "+00:00"))
                except ValueError:
                    errors.append(f"timeWindow.{key} must be an ISO 8601 timestamp")
                else:
                    if timestamp.utcoffset() != timedelta(0):
                        errors.append(f"timeWindow.{key} must be UTC")
    if "durationMs" in time_window:
        _integer(time_window["durationMs"], "timeWindow.durationMs", errors, 0)
    if "autoStopped" in time_window:
        _boolean(time_window["autoStopped"], "timeWindow.autoStopped", errors)

    app = _object(root.get("app"), "app", {
        "packageName", "versionName", "versionCode", "buildType", "uriScheme",
    }, errors)
    for key in ("packageName", "versionName", "buildType", "uriScheme"):
        if key in app:
            _string(app[key], "app." + key, errors, nonempty=True)
    if "versionCode" in app:
        _integer(app["versionCode"], "app.versionCode", errors, 0)

    device = _object(root.get("device"), "device", {
        "manufacturer", "brand", "model", "device", "marketName", "sdkInt", "release",
        "miuiVersion", "buildDisplay", "fingerprintHash",
    }, errors)
    for key in ("manufacturer", "brand", "model", "device", "marketName", "release", "miuiVersion", "buildDisplay"):
        if key in device:
            _string(device[key], "device." + key, errors)
    if "sdkInt" in device:
        _integer(device["sdkInt"], "device.sdkInt", errors, 0)
    if "fingerprintHash" in device and (not isinstance(device["fingerprintHash"], str) or not _SHA256.fullmatch(device["fingerprintHash"])):
        errors.append("device.fingerprintHash must be a 64-character hexadecimal hash")

    isolation = _object(root.get("releaseIsolation"), "releaseIsolation", {
        "formalPackageName", "installed", "isolated", "wasEnabledBefore", "restoredAfterCapture", "mode",
    }, errors)
    if "formalPackageName" in isolation and isolation["formalPackageName"] != FORMAL_PACKAGE_NAME:
        errors.append("releaseIsolation.formalPackageName must be " + FORMAL_PACKAGE_NAME)
    for key in ("installed", "isolated"):
        if key in isolation:
            _boolean(isolation[key], "releaseIsolation." + key, errors)
    for key in ("wasEnabledBefore", "restoredAfterCapture"):
        if key in isolation and isolation[key] is not None:
            _boolean(isolation[key], "releaseIsolation." + key, errors)
    if "mode" in isolation and isolation["mode"] not in RELEASE_ISOLATION_MODES:
        errors.append("releaseIsolation.mode has an unsupported value")

    overrides = _array(root.get("activeOverrides"), "activeOverrides", errors)
    for index, override in enumerate(overrides):
        item = _object(override, f"activeOverrides[{index}]", {"domain", "key", "value"}, errors)
        for key in ("domain", "key"):
            if key in item:
                _string(item[key], f"activeOverrides[{index}].{key}", errors, nonempty=True)
        if "value" in item and not isinstance(item["value"], (str, int, float, bool, list, dict, type(None))):
            errors.append(f"activeOverrides[{index}].value has an unsupported JSON value")

    file_items = _array(root.get("files"), "files", errors)
    manifest_files = {}
    for index, file_item in enumerate(file_items):
        label = f"files[{index}]"
        item = _object(file_item, label, {"path", "sizeBytes", "sha256", "category", "redacted", "optionalIncluded"}, errors)
        if "path" in item:
            path = item["path"]
            if not isinstance(path, str) or not path:
                errors.append(f"{label}.path must be a non-empty string")
            elif not _safe_archive_path(path):
                errors.append(f"{label}.path is not a safe permitted archive path")
            elif path in manifest_files:
                errors.append(f"duplicate manifest file path: {path}")
            else:
                manifest_files[path] = item
        if "sizeBytes" in item:
            _integer(item["sizeBytes"], label + ".sizeBytes", errors, 0)
        if "sha256" in item and (not isinstance(item["sha256"], str) or not _SHA256.fullmatch(item["sha256"])):
            errors.append(f"{label}.sha256 must be a 64-character hexadecimal hash")
        if "category" in item and item["category"] not in FILE_CATEGORIES:
            errors.append(f"{label}.category has an unsupported value")
        for key in ("redacted", "optionalIncluded"):
            if key in item:
                _boolean(item[key], label + "." + key, errors)

    redaction = _object(root.get("redaction"), "redaction", {"policyVersion", "appliedRules", "redactedCounts"}, errors)
    if "policyVersion" in redaction:
        _integer(redaction["policyVersion"], "redaction.policyVersion", errors, 1)
        if redaction["policyVersion"] != REDACTION_POLICY_VERSION:
            errors.append(f"redaction.policyVersion must be {REDACTION_POLICY_VERSION}")
    if "appliedRules" in redaction:
        rules = _array(redaction["appliedRules"], "redaction.appliedRules", errors)
        if not rules:
            errors.append("redaction.appliedRules must be non-empty")
        for index, rule in enumerate(rules):
            _string(rule, f"redaction.appliedRules[{index}]", errors, nonempty=True)
    if "redactedCounts" in redaction and not isinstance(redaction["redactedCounts"], dict):
        errors.append("redaction.redactedCounts must be an object")
    elif isinstance(redaction.get("redactedCounts"), dict):
        for key, count in redaction["redactedCounts"].items():
            _string(key, "redaction.redactedCounts key", errors, nonempty=True)
            _integer(count, f"redaction.redactedCounts.{key}", errors, 0)

    truncation = _object(root.get("truncation"), "truncation", {"truncated", "limitBytes", "actualBytes", "droppedItems"}, errors)
    if "truncated" in truncation:
        _boolean(truncation["truncated"], "truncation.truncated", errors)
    for key in ("limitBytes", "actualBytes"):
        if key in truncation:
            _integer(truncation[key], "truncation." + key, errors, 0)
    if "droppedItems" in truncation:
        dropped = _array(truncation["droppedItems"], "truncation.droppedItems", errors)
        for index, item in enumerate(dropped):
            _string(item, f"truncation.droppedItems[{index}]", errors, nonempty=True)

    gaps = _array(root.get("knownGaps"), "knownGaps", errors)
    for index, gap in enumerate(gaps):
        item = _object(gap, f"knownGaps[{index}]", {"probe", "reason", "detail"}, errors)
        for key in ("probe", "reason", "detail"):
            if key in item:
                _string(item[key], f"knownGaps[{index}].{key}", errors, nonempty=True)

    operation_ids = _array(root.get("correlatedOperationIds"), "correlatedOperationIds", errors)
    for index, operation_id in enumerate(operation_ids):
        _string(operation_id, f"correlatedOperationIds[{index}]", errors, nonempty=True)

    return errors, manifest_files


def _safe_archive_path(path):
    if not isinstance(path, str):
        return False
    if "\\" in path or path.startswith("/") or re.match(r"(?i)^[a-z]:", path):
        return False
    parsed = PurePosixPath(path)
    if any(part in ("", ".", "..") for part in path.split("/")):
        return False
    if len(parsed.parts) < 2:
        return False
    directory = parsed.parts[0]
    return directory in ARCHIVE_DIRECTORIES and all(part not in (".", "..") for part in parsed.parts[1:])


def _validate_archive_path_category(path, category):
    directory = path.split("/", 1)[0]
    expected = ARCHIVE_DIRECTORIES.get(directory)
    return expected == category


def _json_string_values(value):
    if isinstance(value, str):
        yield value
    elif isinstance(value, dict):
        for key, nested in value.items():
            yield from _json_string_values(key)
            yield from _json_string_values(nested)
    elif isinstance(value, list):
        for nested in value:
            yield from _json_string_values(nested)


def validate_bundle(bundle_path):
    """校验采样包并返回可读错误列表；合法归档返回空列表。"""
    errors = []
    try:
        with zipfile.ZipFile(bundle_path, "r") as archive:
            names = archive.namelist()
            if names.count("manifest.json") != 1:
                errors.append("manifest.json must exist exactly once at the ZIP root")
                return errors
            file_names = [name for name in names if not name.endswith("/") and name != "manifest.json"]
            if len(file_names) != len(set(file_names)):
                errors.append("ZIP contains duplicate file paths")
            try:
                manifest = json.loads(archive.read("manifest.json").decode("utf-8"))
            except (UnicodeDecodeError, json.JSONDecodeError) as error:
                return [f"manifest.json is not valid UTF-8 JSON: {error}"]
            manifest_errors, declared_files = _validate_manifest(manifest)
            errors.extend(manifest_errors)
            if not isinstance(manifest, dict):
                return errors
            if any(_HOST_ABSOLUTE_PATH.search(value) for value in _json_string_values(manifest)):
                errors.append("manifest.json contains a host absolute path")
            manifest_for_privacy_scan = dict(manifest)
            redaction_metadata = manifest_for_privacy_scan.get("redaction")
            if isinstance(redaction_metadata, dict):
                redaction_metadata = dict(redaction_metadata)
                # These schema-validated keys are rule identifiers and integer counts, not user data.
                redaction_metadata.pop("appliedRules", None)
                redaction_metadata.pop("redactedCounts", None)
                manifest_for_privacy_scan["redaction"] = redaction_metadata
            manifest_text = json.dumps(manifest_for_privacy_scan, ensure_ascii=False)
            for finding in scan_sensitive_text(manifest_text):
                errors.append("manifest.json: " + finding)

            actual_files = set(file_names)
            declared_paths = set(declared_files)
            for path in sorted(actual_files - declared_paths):
                if _HOST_ABSOLUTE_PATH.search(path):
                    errors.append("archive contains an undeclared host absolute path")
                else:
                    errors.append(f"undeclared file in archive: {path}")
            for path in sorted(declared_paths - actual_files):
                if _HOST_ABSOLUTE_PATH.search(path):
                    errors.append("manifest declares a missing host absolute path")
                else:
                    errors.append(f"declared file is missing from archive: {path}")

            for path in sorted(actual_files & declared_paths):
                metadata = declared_files[path]
                data = archive.read(path)
                if isinstance(metadata.get("sizeBytes"), int) and not isinstance(metadata.get("sizeBytes"), bool):
                    if metadata["sizeBytes"] != len(data):
                        errors.append(f"{path}: sizeBytes does not match archive entry")
                if isinstance(metadata.get("sha256"), str) and _SHA256.fullmatch(metadata["sha256"]):
                    actual_hash = hashlib.sha256(data).hexdigest()
                    if metadata["sha256"].lower() != actual_hash:
                        errors.append(f"{path}: sha256 does not match archive entry")
                if metadata.get("category") in FILE_CATEGORIES and not _validate_archive_path_category(path, metadata["category"]):
                    errors.append(f"{path}: category does not match archive directory")
                category = metadata.get("category")
                is_json = path.lower().endswith(".json")
                text_required = category in {"snapshot", "log", "diagnostics"} or is_json
                if text_required:
                    try:
                        text = data.decode("utf-8")
                    except UnicodeDecodeError as error:
                        errors.append(f"{path}: text entry is not valid UTF-8: {error}")
                        continue
                    if is_json:
                        try:
                            parsed_json = json.loads(text)
                        except json.JSONDecodeError as error:
                            errors.append(f"{path}: JSON is not valid: {error}")
                        else:
                            if any(_HOST_ABSOLUTE_PATH.search(value) for value in _json_string_values(parsed_json)):
                                errors.append("archive JSON contains a host absolute path")
                    elif _HOST_ABSOLUTE_PATH.search(text):
                        errors.append("archive text contains a host absolute path")
                    for finding in scan_sensitive_text(text):
                        errors.append(f"{path}: {finding}")
                elif data and b"\x00" not in data:
                    try:
                        text = data.decode("utf-8")
                    except UnicodeDecodeError:
                        continue
                    if _HOST_ABSOLUTE_PATH.search(text):
                        errors.append("archive text contains a host absolute path")
                    for finding in scan_sensitive_text(text):
                        errors.append(f"{path}: {finding}")

            for entry in archive.infolist():
                if entry.is_dir():
                    directory = entry.filename.rstrip("/")
                    if not _safe_archive_path(directory + "/placeholder"):
                        errors.append("unpermitted archive directory")
                elif entry.filename != "manifest.json" and not _safe_archive_path(entry.filename):
                    errors.append("unpermitted archive path")
    except (OSError, zipfile.BadZipFile, ValueError) as error:
        errors.append(f"cannot read bundle ZIP: {error}")
    return errors


def build_bundle(output_path, manifest, files):
    """将 file mapping 写为标准 ZIP；根据实际数据生成 files 清单。"""
    if not isinstance(manifest, dict):
        raise TypeError("manifest must be a dict")
    if not isinstance(files, dict):
        raise TypeError("files must be a mapping of archive paths to bytes or text")
    prepared = {}
    inventory = []
    redacted_counts = {}
    for path, value in files.items():
        if not _safe_archive_path(path):
            raise ValueError("unsafe or unsupported archive path")
        if isinstance(value, str):
            data = value.encode("utf-8")
        elif isinstance(value, (bytes, bytearray, memoryview)):
            data = bytes(value)
        else:
            raise TypeError("file values must be bytes or text")
        redacted = False
        if b"\x00" not in data:
            try:
                text = data.decode("utf-8")
            except UnicodeDecodeError:
                pass
            else:
                text, counts = redact_text(text)
                data = text.encode("utf-8")
                redacted = True
                for rule, count in counts.items():
                    redacted_counts[rule] = redacted_counts.get(rule, 0) + count
        prepared[path] = data
        inventory.append({
            "path": path,
            "sizeBytes": len(data),
            "sha256": hashlib.sha256(data).hexdigest(),
            "category": ARCHIVE_DIRECTORIES[path.split("/", 1)[0]],
            "redacted": redacted,
            "optionalIncluded": False,
        })
    manifest_copy = dict(manifest)
    manifest_copy["files"] = inventory
    redaction = manifest_copy.get("redaction")
    if isinstance(redaction, dict):
        redaction = dict(redaction)
        rules = redaction.get("appliedRules")
        if isinstance(rules, list):
            redaction["appliedRules"] = list(dict.fromkeys(rules + list(REDACTION_RULE_NAMES)))
        counts = redaction.get("redactedCounts")
        if isinstance(counts, dict):
            combined_counts = dict(counts)
            for rule, count in redacted_counts.items():
                existing_count = combined_counts.get(rule, 0)
                if isinstance(existing_count, int) and not isinstance(existing_count, bool):
                    combined_counts[rule] = existing_count + count
            redaction["redactedCounts"] = combined_counts
        manifest_copy["redaction"] = redaction
    with zipfile.ZipFile(output_path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        archive.writestr("manifest.json", json.dumps(manifest_copy, ensure_ascii=False, indent=2) + "\n")
        for path, data in prepared.items():
            archive.writestr(path, data)
    return output_path
