import hashlib
import json
import os
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

TOOLS_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS_DIR))

from lab_bundle.redaction import redact_text, scan_sensitive_text
from lab_bundle.validator import build_bundle, validate_bundle


class LabBundleValidatorTests(unittest.TestCase):
    def sample_manifest(self, capture_source="L2_LAB_APK", capture_mode="DEVICE_PROBE"):
        return {
            "schemaVersion": 1,
            "captureSource": capture_source,
            "captureMode": capture_mode,
            "timeWindow": {
                "startedAtUtc": "2026-12-07T01:00:00Z",
                "endedAtUtc": "2026-12-07T01:00:10Z",
                "durationMs": 10000,
                "autoStopped": False,
                "stopReason": "USER_STOP",
            },
            "app": {
                "packageName": "top.zainzh.rearscreen.compat",
                "versionName": "4.0.0-lab",
                "versionCode": 40000,
                "buildType": "compatibility",
                "uriScheme": "remrss-compat",
            },
            "device": {
                "manufacturer": "Xiaomi",
                "brand": "Xiaomi",
                "model": "2304FPN6DC",
                "device": "ishtar",
                "marketName": "Xiaomi 14 Pro",
                "sdkInt": 35,
                "release": "15",
                "miuiVersion": "OS2.0",
                "buildDisplay": "OS2.0.1.0.VNBCNXM",
                "fingerprintHash": "a" * 64,
            },
            "releaseIsolation": {
                "formalPackageName": "top.zainzh.rearscreen",
                "installed": True,
                "isolated": False,
                "wasEnabledBefore": True,
                "restoredAfterCapture": None,
                "mode": "NONE",
            },
            "activeOverrides": [],
            "files": [],
            "redaction": {
                "policyVersion": 1,
                "appliedRules": ["notification-content", "clipboard-content", "personal-identifiers", "third-party-logs"],
                "redactedCounts": {},
            },
            "truncation": {
                "truncated": False,
                "limitBytes": 5 * 1024 * 1024,
                "actualBytes": 0,
                "droppedItems": [],
            },
            "knownGaps": [],
            "correlatedOperationIds": [],
        }

    def make_bundle(self, manifest=None, files=None):
        manifest = manifest or self.sample_manifest()
        files = files or {}
        for path, content in files.items():
            data = content.encode("utf-8") if isinstance(content, str) else content
            manifest["files"].append({
                "path": path,
                "sizeBytes": len(data),
                "sha256": hashlib.sha256(data).hexdigest(),
                "category": {
                    "snapshots": "snapshot", "logs": "log",
                    "diagnostics": "diagnostics", "attachments": "attachment",
                }.get(path.split("/", 1)[0], "snapshot"),
                "redacted": True,
                "optionalIncluded": False,
            })
        handle, archive = tempfile.mkstemp(suffix=".zip")
        os.close(handle)
        with zipfile.ZipFile(archive, "w") as bundle:
            bundle.writestr("manifest.json", json.dumps(manifest))
            for path, content in files.items():
                bundle.writestr(path, content)
        self.addCleanup(lambda: Path(archive).unlink(missing_ok=True))
        return Path(archive)

    def assert_invalid(self, manifest=None, files=None, expected_fragment=None):
        errors = validate_bundle(self.make_bundle(manifest, files))
        self.assertTrue(errors, "bundle unexpectedly validated")
        if expected_fragment:
            self.assertTrue(any(expected_fragment in error for error in errors), errors)

    def test_valid_l2_and_l3_capture_modes(self):
        cases = [
            ("L2_LAB_APK", "DEVICE_PROBE"),
            ("L2_LAB_APK", "SESSION_CAPTURE"),
            ("L3_ADB_TOOL", "DEVICE_PROBE"),
            ("L3_ADB_TOOL", "SESSION_CAPTURE"),
            ("L3_ADB_TOOL", "CRASH_AND_PRIVILEGE"),
        ]
        for source, mode in cases:
            with self.subTest(source=source, mode=mode):
                errors = validate_bundle(self.make_bundle(self.sample_manifest(source, mode)))
                self.assertEqual([], errors)

    def test_missing_required_field_wrong_version_and_enums_are_rejected(self):
        manifest = self.sample_manifest()
        del manifest["knownGaps"]
        self.assert_invalid(manifest, expected_fragment="knownGaps")

        for key, value in (("schemaVersion", 2), ("schemaVersion", 1.0), ("captureSource", "OTHER"), ("captureMode", "UNKNOWN")):
            with self.subTest(key=key):
                manifest = self.sample_manifest()
                manifest[key] = value
                self.assert_invalid(manifest, expected_fragment=key)

        manifest = self.sample_manifest()
        del manifest["app"]["packageName"]
        self.assert_invalid(manifest, expected_fragment="app.packageName")

        manifest = self.sample_manifest("L2_LAB_APK", "CRASH_AND_PRIVILEGE")
        self.assert_invalid(manifest, expected_fragment="does not support")

    def test_non_object_manifest_returns_schema_error_without_crashing(self):
        handle, archive_path = tempfile.mkstemp(suffix=".zip")
        os.close(handle)
        self.addCleanup(lambda: Path(archive_path).unlink(missing_ok=True))
        with zipfile.ZipFile(archive_path, "w") as archive:
            archive.writestr("manifest.json", "[]")

        errors = validate_bundle(archive_path)
        self.assertTrue(any("manifest must be an object" in error for error in errors), errors)

    def test_archive_inventory_hash_size_and_paths_are_checked(self):
        archive = self.make_bundle()
        with zipfile.ZipFile(archive, "a") as bundle:
            bundle.writestr("logs/system.log", "Display 4 1080x1920")
        errors = validate_bundle(archive)
        self.assertTrue(any("undeclared file" in error for error in errors), errors)

        manifest = self.sample_manifest()
        manifest["files"] = [{
            "path": "logs/system.log", "sizeBytes": 1, "sha256": "0" * 64,
            "category": "log", "redacted": True, "optionalIncluded": False,
        }]
        self.assert_invalid(manifest, {"logs/system.log": "Display 4"}, expected_fragment="sizeBytes")

        manifest = self.sample_manifest()
        manifest["files"] = [{
            "path": "logs/system.log", "sizeBytes": len(b"Display 4"), "sha256": "0" * 64,
            "category": "log", "redacted": True, "optionalIncluded": False,
        }]
        self.assert_invalid(manifest, {"logs/system.log": "Display 4"}, expected_fragment="sha256")

        for path in ("../escape.txt", "/absolute.txt", "snapshots/../../escape.txt"):
            manifest = self.sample_manifest()
            manifest["files"] = [{
                "path": path, "sizeBytes": 0, "sha256": hashlib.sha256(b"").hexdigest(),
                "category": "snapshot", "redacted": True, "optionalIncluded": False,
            }]
            self.assert_invalid(manifest, {path: b""}, expected_fragment="path")

        self.assert_invalid(files={"misc/extra.txt": "Display 4"}, expected_fragment="safe permitted archive path")

        manifest = self.sample_manifest()
        manifest["device"]["model"] = "123456789012345"
        errors = validate_bundle(self.make_bundle(manifest))
        self.assertTrue(any("manifest.json" in error and "imei_meid" in error for error in errors), errors)

    def test_host_absolute_paths_are_rejected_without_echoing_them(self):
        samples = [
            "/Users/private-person/work/repo/file.txt",
            "/home/private-person/work/repo/file.txt",
            "/private/var/folders/private-person/cache/file.txt",
            "--- /opt/work/project/foo\n+++ /workspace/x",
            "file:///Users/private-person/repo/file.txt",
            "path:/Users/private-person/repo/file.txt",
            "path:/opt/private-person/repo/file.txt",
            "source:/Users/private-person/repo/file.txt",
            "output:/Users/private-person/repo/file.txt",
            r"C:\Users\private-person\repo\file.txt",
            r"\\private-host\Users\private-person\file.txt",
            "--- /Users/private-person/repo/file.txt\n+++ /Users/private-person/repo/file.txt",
        ]
        for value in samples:
            with self.subTest(value=value):
                errors = validate_bundle(self.make_bundle(files={"snapshots/diff.txt": value}))
                self.assertTrue(any("host absolute path" in error for error in errors), errors)
                self.assertNotIn("private-person", " ".join(errors))

        escaped_json = self.make_bundle(files={
            "diagnostics/sample.json": json.dumps({"path": "/Users/private-person/private-release"}).replace("/", r"\u002f")
        })
        errors = validate_bundle(escaped_json)
        self.assertTrue(any("host absolute path" in error for error in errors), errors)
        self.assertEqual(1, sum("host absolute path" in error for error in errors), errors)
        self.assertNotIn("private-person", " ".join(errors))

        manifest = self.sample_manifest()
        manifest["knownGaps"] = [{
            "probe": "display", "reason": "unavailable",
            "detail": r"\\private-host\Users\private-person\file.txt",
        }]
        errors = validate_bundle(self.make_bundle(manifest))
        self.assertTrue(any("host absolute path" in error for error in errors), errors)
        self.assertNotIn("private-person", " ".join(errors))

        manifest = self.sample_manifest()
        manifest["redaction"]["appliedRules"] = [r"source:/Users/private-person/private-rule"]
        manifest["redaction"]["redactedCounts"] = {r"\\private-host\Users\private-person\file.txt": 1}
        errors = validate_bundle(self.make_bundle(manifest))
        self.assertTrue(any("host absolute path" in error for error in errors), errors)
        self.assertNotIn("private-person", " ".join(errors))

        manifest = self.sample_manifest()
        manifest["app"]["versionName"] = "/Users/private-person/private-release"
        errors = validate_bundle(self.make_bundle(manifest))
        self.assertTrue(any("host absolute path" in error for error in errors), errors)
        self.assertNotIn("private-person", " ".join(errors))

        manifest = self.sample_manifest()
        manifest["app"]["versionName"] = r"C:\Users\private-person\private-release"
        errors = validate_bundle(self.make_bundle(manifest))
        self.assertTrue(any("host absolute path" in error for error in errors), errors)
        self.assertNotIn("private-person", " ".join(errors))

        archive = self.make_bundle()
        with zipfile.ZipFile(archive, "a") as bundle:
            bundle.writestr("/opt/private-person/secret.txt", "payload")
        errors = validate_bundle(archive)
        self.assertTrue(errors)
        self.assertNotIn("private-person", " ".join(errors))

    def test_android_absolute_paths_and_relative_diff_headers_remain_valid(self):
        files = {
            "snapshots/input.txt": "Android /dev/input/event1, /data/local/tmp, /storage/emulated/0, and /sdcard/Download/file\n",
            "snapshots/diff.txt": "--- a/snapshots/before.txt\n+++ b/snapshots/after.txt\nhttps://example.com/archive\noutput:https://example.com/file\nfile:///sdcard/Download/file\npath:/sdcard/Download/file\noutput:/data/local/tmp/file\n",
            "diagnostics/android-path.json": json.dumps({"path": "/sdcard/Download/file", "output": "output:https://example.com/file"}),
        }
        self.assertEqual([], validate_bundle(self.make_bundle(files=files)))

    def test_sensitive_notification_clipboard_accounts_hardware_and_third_party_logs_are_blocked(self):
        cases = [
            "NotificationRecord{extras={android.text=Meet me at 9}}",
            "mPrimaryClip=ClipData{Item{ text=private clipboard }}",
            "Account {name=alice@example.com, type=com.example}",
            "Authorization: Bearer abcdefghijklmnop",
            "IMEI=123456789012345",
            "wlan0 aa:bb:cc:dd:ee:ff",
            "ro.serialno=ABC123SERIAL",
            "com.example.bank D/Payment: account balance is 10",
            "I/Payment: account balance is 10",
        ]
        for value in cases:
            with self.subTest(value=value):
                errors = scan_sensitive_text(value)
                self.assertTrue(errors, f"sensitive text not detected: {value}")
                self.assert_invalid(files={"logs/evidence.log": value})

    def test_redaction_is_idempotent_and_preserves_debug_tokens(self):
        source = (
            "Display 4 1080x1920 top.zainzh.rearscreen.MainActivity bounds=[0,0][1080,1920]\n"
            "Authorization: Bearer abcdefghijklmnop user@example.com\n"
            "NotificationRecord{android.text=secret notification body}\n"
            "mPrimaryClip=ClipData{secret clipboard content}\n"
            "IMEI=123456789012345 ro.serialno=SERIAL-ABC"
        )
        redacted, counts = redact_text(source)
        redacted_again, _ = redact_text(redacted)
        self.assertEqual(redacted, redacted_again)
        self.assertTrue(counts)
        self.assertEqual([], scan_sensitive_text(redacted))
        for token in ("Display 4", "1080x1920", "top.zainzh.rearscreen", "bounds=[0,0][1080,1920]"):
            self.assertIn(token, redacted)

        structured = '{"android.text":"private, notification body","clipboardText":"private, clipboard"}'
        structured_redacted, _ = redact_text(structured)
        self.assertIn('"android.text":"[REDACTED_NOTIFICATION]"', structured_redacted)
        self.assertIn('"clipboardText":"[REDACTED_CLIPBOARD]"', structured_redacted)
        self.assertEqual([], scan_sensitive_text(structured_redacted))

    def test_redacted_text_can_be_packaged_and_validates(self):
        sanitized, _ = redact_text("Display 4 1080x1920 user@example.com")
        archive = self.make_bundle(files={"snapshots/display.txt": sanitized})
        self.assertEqual([], validate_bundle(archive))

    def test_text_entries_must_be_valid_utf8(self):
        errors = validate_bundle(self.make_bundle(files={"logs/evidence.log": b"invalid utf-8: \xff"}))
        self.assertTrue(any("logs/evidence.log" in error and "UTF-8" in error for error in errors), errors)

    def test_json_entries_must_be_valid_json(self):
        errors = validate_bundle(self.make_bundle(files={"diagnostics/failure.json": '{"timestampMs": 1700000000000'}))
        self.assertTrue(any("diagnostics/failure.json" in error and "JSON" in error for error in errors), errors)

    def test_failure_diagnostics_timestamp_survives_redaction_as_valid_json(self):
        manifest = self.sample_manifest("L3_ADB_TOOL", "CRASH_AND_PRIVILEGE")
        handle, archive = tempfile.mkstemp(suffix=".zip")
        os.close(handle)
        self.addCleanup(lambda: Path(archive).unlink(missing_ok=True))
        phone = "".join(map(chr, (49, 51, 56, 48, 48, 49, 51, 56, 48, 48, 48)))
        imei = "".join(map(chr, (49, 50, 51, 52, 53, 54, 55, 56, 57, 48, 49, 50, 51, 52, 53)))
        diagnostics = (
            '{"type":"FailureDiagnostics","timestampMs":1700000000000,'
            f'"phone":"{phone}","imei":"{imei}"' + "}"
        )
        build_bundle(archive, manifest, {"diagnostics/FailureDiagnostics.json": diagnostics})
        with zipfile.ZipFile(archive) as bundle:
            raw = bundle.read("diagnostics/FailureDiagnostics.json")
        parsed = json.loads(raw.decode("utf-8"))
        self.assertEqual(1700000000000, parsed["timestampMs"])
        self.assertIn("REDACTED_PHONE", parsed["phone"])
        self.assertEqual("[REDACTED_DEVICE_ID]", parsed["imei"])
        self.assertEqual([], validate_bundle(archive))

    def test_authorization_redaction_preserves_json_field_syntax(self):
        redacted, _ = redact_text('{"Authorization":"Bearer secret-value"}')

        self.assertEqual(
            {"Authorization": "Bearer [REDACTED_TOKEN]"},
            json.loads(redacted),
        )

    def test_redaction_covers_identity_hardware_and_unrelated_logs(self):
        phone = "Phone +" + str(1) + " " + str(415) + " " + str(555) + " " + str(1320)
        source = (
            "Authorization: Bearer token-value\n"
            "Cookie: session=private-cookie\n"
            "Contact alice@example.com\n"
            "Account {name=alice, type=mail}\n"
            "username=alice access_token=secret-value\n"
            "android_id=abcdef0123456789 ssa_id=0123456789abcdef\n"
            "ro.boot.serialno=SERIAL-42 ro.ril.oem.sno=OEM-43\n"
            "123456789012345 0123456789ABCD aa:bb:cc:dd:ee:ff\n"
            "com.example.bank D/Payment: private business event\n"
            "I/Payment: private unscoped business event\n"
            "com.android.server D/DisplayManager: Display 4 connected\n"
            + phone
        )
        redacted, counts = redact_text(source)
        self.assertEqual([], scan_sensitive_text(redacted))
        self.assertTrue(counts)
        self.assertNotIn("private business event", redacted)
        self.assertNotIn("private unscoped business event", redacted)
        self.assertIn("Display 4", redacted)
        self.assertGreater(counts.get("phone", 0), 0)
        self.assertEqual(redacted, redact_text(redacted)[0])

    def test_build_bundle_redacts_text_before_hashing_and_inventory(self):
        manifest = self.sample_manifest()
        handle, archive = tempfile.mkstemp(suffix=".zip")
        os.close(handle)
        self.addCleanup(lambda: Path(archive).unlink(missing_ok=True))
        build_bundle(archive, manifest, {"logs/evidence.log": "Display 4 user@example.com"})
        self.assertEqual([], validate_bundle(archive))
        with zipfile.ZipFile(archive) as bundle:
            body = bundle.read("logs/evidence.log").decode("utf-8")
            packaged_manifest = json.loads(bundle.read("manifest.json"))
        self.assertNotIn("user@example.com", body)
        self.assertGreater(packaged_manifest["redaction"]["redactedCounts"]["email"], 0)

    def test_redaction_rule_names_in_manifest_counts_do_not_trigger_privacy_scan(self):
        manifest = self.sample_manifest()
        manifest["redaction"]["appliedRules"] = ["authorization", "cookie", "android_id"]
        manifest["redaction"]["redactedCounts"] = {"authorization": 1, "cookie": 1, "android_id": 1}
        self.assertEqual([], validate_bundle(self.make_bundle(manifest)))

    def test_build_bundle_writes_manifest_inventory_and_validates(self):
        manifest = self.sample_manifest("L3_ADB_TOOL", "CRASH_AND_PRIVILEGE")
        handle, archive = tempfile.mkstemp(suffix=".zip")
        os.close(handle)
        self.addCleanup(lambda: Path(archive).unlink(missing_ok=True))
        build_bundle(archive, manifest, {"diagnostics/crash.txt": "AndroidRuntime: FATAL EXCEPTION"})
        self.assertEqual([], validate_bundle(archive))
        with zipfile.ZipFile(archive) as bundle:
            packaged_manifest = json.loads(bundle.read("manifest.json"))
        self.assertEqual("diagnostics/crash.txt", packaged_manifest["files"][0]["path"])
        self.assertEqual(hashlib.sha256(b"AndroidRuntime: FATAL EXCEPTION").hexdigest(), packaged_manifest["files"][0]["sha256"])

    def test_cli_exit_code_and_json_errors(self):
        valid = self.make_bundle()
        result = subprocess.run(
            [sys.executable, str(TOOLS_DIR / "validate_lab_bundle.py"), str(valid)],
            capture_output=True, text=True,
        )
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)

        invalid = self.make_bundle({"schemaVersion": 0})
        result = subprocess.run(
            [sys.executable, str(TOOLS_DIR / "validate_lab_bundle.py"), str(invalid), "--json"],
            capture_output=True, text=True,
        )
        self.assertNotEqual(0, result.returncode)
        self.assertIn("schemaVersion", result.stdout)


if __name__ == "__main__":
    unittest.main()
