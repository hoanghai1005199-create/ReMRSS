#!/usr/bin/env python3
"""End-to-end tests for the L3 ADB collector using a local fake adb executable."""

import json
import os
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
COLLECTOR = ROOT / "tools/adb_collector/remrss-adb-collect.sh"
WINDOWS_DIR = ROOT / "tools/adb_collector/windows"
PACKAGER = ROOT / "tools/package_adb_collector_windows.py"
sys.path.insert(0, str(ROOT / "tools"))
from lab_bundle.validator import validate_bundle  # noqa: E402


SENSITIVE_VALUES = (
    "private notification body",
    "clipboard secret phrase",
    "third-party purchase history",
    "volunteer@example.test",
    "Bearer secret-token-123",
    "access_token=secret-access-456",
    "Cookie: session=secret-cookie-789",
    "123456789012345",
    "A0000000000000",
    "13800138000",
    "AA:BB:CC:DD:EE:FF",
    "ro.serialno: UNIQUE-SERIAL-123",
    "android_id=unique-android-id",
)


FAKE_ADB = r'''#!/bin/sh
set -eu
printf '%s\n' "$*" >> "$FAKE_ADB_LOG"
case "$*" in
  "shell getprop ro.product.manufacturer") echo Xiaomi ;;
  "shell getprop ro.product.brand") echo Xiaomi ;;
  "shell getprop ro.product.model") echo "${FAKE_ADB_MODEL:-Redmi Test}" ;;
  "shell getprop ro.product.device") echo "${FAKE_ADB_DEVICE:-test_device}" ;;
  "shell getprop ro.product.name") echo test_market ;;
  "shell getprop ro.build.version.sdk") echo 35 ;;
  "shell getprop ro.build.version.release") echo 15 ;;
  "shell getprop ro.miui.ui.version.name") echo OS2.0 ;;
  "shell getprop ro.build.display.id") echo OS2.0.1.0 ;;
  "shell getprop ro.build.fingerprint") echo xiaomi/test/device:15/BUILD/123:user/release-keys ;;
  "shell getprop ro.serialno"|"shell getprop ro.boot.serialno"|"shell getprop ro.ril.oem.sno") echo UNIQUE-SERIAL-123 ;;
  "shell pm list packages -e")
    if [ "$(cat "$FAKE_ADB_STATE" 2>/dev/null || true)" = disabled ]; then
      printf 'package:top.zainzh.rearscreen.compat\npackage:moe.shizuku.privileged.api\n'
    else
      printf 'package:top.zainzh.rearscreen\npackage:top.zainzh.rearscreen.compat\npackage:moe.shizuku.privileged.api\n'
    fi ;;
  "shell pm list packages -d")
    if [ "$(cat "$FAKE_ADB_STATE" 2>/dev/null || true)" = disabled ]; then echo package:top.zainzh.rearscreen; else echo; fi ;;
  "shell pm list packages") printf 'package:top.zainzh.rearscreen\npackage:top.zainzh.rearscreen.compat\npackage:moe.shizuku.privileged.api\n' ;;
  "shell pm list packages -s") echo package:com.android.shell ;;
  "shell pm path top.zainzh.rearscreen") echo package:/data/app/formal/base.apk ;;
  "shell pm path moe.shizuku.privileged.api") echo package:/data/app/shizuku/base.apk ;;
  "shell pm list users") echo 'Users: UserInfo{0:Owner:13}';;
  "shell pm disable-user --user 0 top.zainzh.rearscreen")
    if [ "${FAKE_ADB_DISABLE_FAIL:-0}" = 1 ]; then echo 'disable failed' >&2; exit 18; fi
    printf disabled > "$FAKE_ADB_STATE"
    echo 'Package top.zainzh.rearscreen new state: disabled-user' ;;
  "shell pm enable top.zainzh.rearscreen")
    if [ "${FAKE_ADB_ENABLE_FAIL:-0}" = 1 ]; then echo 'enable failed' >&2; exit 19; fi
    printf enabled > "$FAKE_ADB_STATE"
    echo 'Package top.zainzh.rearscreen new state: enabled' ;;
  "shell dumpsys display")
    if [ "${FAKE_ADB_CHANGE_DISPLAY:-0}" = 1 ] && [ "$(grep -xc 'shell dumpsys display' "$FAKE_ADB_LOG")" -gt 1 ]; then
      cat <<'EOF'
Display Devices: 3
Display 0: type=INTERNAL, name=Main, 1220 x 2712, density 480
Display 1: type=INTERNAL, name=Rear display, 976 x 596, density 450
  mPrimaryClip=ClipData { text=clipboard secret phrase }
  android.text="private notification body"
  accountName="volunteer@example.test"
EOF
    else
      cat <<'EOF'
Display Devices: 2
Display 0: type=INTERNAL, name=Main, 1220 x 2712, density 480
Display 1: type=INTERNAL, name=Rear display, 976 x 596, density 450
  mPrimaryClip=ClipData { text=clipboard secret phrase }
  android.text="private notification body"
  accountName="volunteer@example.test"
EOF
    fi ;;
  "shell dumpsys window displays") cat <<'EOF'
WINDOW MANAGER DISPLAY CONTENTS
  mDisplayId=0
  Notification title="private notification body"
  Cookie: session=secret-cookie-789
EOF
  ;;
  "shell dumpsys input") cat <<'EOF'
INPUT MANAGER (dumpsys input)
  Device 1: Xiaomi_Touch_Input_1
    Viewport INTERNAL: displayId=1
  ro.serialno: UNIQUE-SERIAL-123
  AA:BB:CC:DD:EE:FF
  imei=123456789012345
  meid=A0000000000000
  phone=13800138000
EOF
  ;;
  "shell getevent -pl") cat <<'EOF'
add device 1: /dev/input/event1
  name: "Xiaomi_Touch_Input_1"
  ABS_MT_POSITION_X min 0, max 119999
  ABS_MT_POSITION_Y min 0, max 71999
  INPUT_PROP_DIRECT
  location: "secret"
  serial: "UNIQUE-SERIAL-123"
  mac=AA:BB:CC:DD:EE:FF
EOF
  ;;
  "shell dumpsys activity exit-info") cat <<'EOF'
Historical Process Exit
top.zainzh.rearscreen reason=CRASH timestamp=2026-12-07T00:00:00Z
com.third.party app=third-party purchase history
email=volunteer@example.test
EOF
  ;;
  "logcat -b crash -d"|"logcat -b crash -d -v threadtime") cat <<'EOF'
12-07 10:00:00.000  1000  1000 E AndroidRuntime: FATAL EXCEPTION: main
12-07 10:00:00.001  1000  1000 E AndroidRuntime: Process: com.third.party.wallet, PID: 2000
12-07 10:00:00.002  1000  1000 E AndroidRuntime: java.lang.RuntimeException: third-party purchase history
12-07 10:00:00.003  1000  1000 E AndroidRuntime: at com.third.party.wallet.PaymentActivity.onCreate(PaymentActivity.java:1)
12-07 10:00:00.010  1100  1100 E AndroidRuntime: FATAL EXCEPTION: main
12-07 10:00:00.011  1100  1100 E AndroidRuntime: Process: top.zainzh.rearscreen.compat, PID: 1100
12-07 10:00:00.012  1100  1100 E AndroidRuntime: java.lang.RuntimeException: ReMRSS failure
12-07 10:00:00.013  1100  1100 E AndroidRuntime: at top.zainzh.rearscreen.compat.MainActivity.onCreate(MainActivity.java:1)
12-07 10:00:00.014  1100  1100 E Shizuku: service crash context
EOF
    ;;
  "logcat -d -v threadtime -T 12-07 10:00:00.004"|"logcat -d -v threadtime") cat <<'EOF'
12-07 10:00:00.000  1000  1000 E AndroidRuntime: FATAL EXCEPTION: main
12-07 10:00:00.001  1000  1000 E AndroidRuntime: access_token=secret-access-456
12-07 10:00:00.002  2000  2000 I com.third.party: third-party purchase history
12-07 10:00:00.003  1000  1000 I ReMRSS: email volunteer@example.test
12-07 10:00:00.004  1000  1000 I WindowManager: android_id=unique-android-id
12-07 10:00:00.005  1000  1000 E AndroidRuntime: Bearer secret-token-123
EOF
  ;;
  "logcat -c") echo cleared ;;
  "logcat -t 1 -v threadtime") echo '12-07 10:00:00.004  1000  1000 I WindowManager: android_id=unique-android-id' ;;
  "shell service list") printf 'shizuku: [moe.shizuku.server.IShizukuService]\n' ;;
  "shell su -c id") echo 'uid=0(root) gid=0(root)' ;;
  "get-state") echo device ;;
  *) echo "unsupported fake adb invocation: $*" >&2; exit 17 ;;
esac
'''


class AdbCollectorTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="remrss-fake-adb-")
        self.root = Path(self.temp.name)
        self.adb = self.root / "adb"
        self.adb.write_text(FAKE_ADB, encoding="utf-8")
        self.adb.chmod(0o755)
        self.command_log = self.root / "adb-commands.txt"
        self.package_state = self.root / "package-state.txt"
        self.env = os.environ.copy()
        self.env.update(
            ADB_BIN=str(self.adb), FAKE_ADB_LOG=str(self.command_log),
            FAKE_ADB_STATE=str(self.package_state),
        )

    def tearDown(self):
        self.temp.cleanup()

    def run_collector(self, mode, *extra, input_text=""):
        output = self.root / ("output-" + mode.lower())
        result = subprocess.run(
            [str(COLLECTOR), "--mode", mode.lower(), "--output", str(output), *extra],
            input=input_text,
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            env=self.env,
            timeout=20,
        )
        self.assertEqual(result.returncode, 0, result.stdout)
        self.assertIn(str(output.resolve()), result.stdout)
        self.assertIn("脱敏摘要", result.stdout)
        self.assertIn("manifest.json", result.stdout)
        archives = list(output.glob("*.zip"))
        self.assertEqual(len(archives), 1, result.stdout)
        self.assertEqual(validate_bundle(archives[0]), [])
        with zipfile.ZipFile(archives[0]) as bundle:
            manifest = json.loads(bundle.read("manifest.json"))
        self.assertEqual(manifest["schemaVersion"], 1)
        self.assertEqual(manifest["captureSource"], "L3_ADB_TOOL")
        self.assertEqual(
            manifest["captureMode"],
            {"probe": "DEVICE_PROBE", "session": "SESSION_CAPTURE", "crash": "CRASH_AND_PRIVILEGE"}[mode.lower()],
        )
        with zipfile.ZipFile(archives[0]) as bundle:
            names = bundle.namelist()
            self.assertIn("manifest.json", names)
            self.assertTrue(any(name.startswith("snapshots/") for name in names))
            texts = []
            for name in names:
                if name.endswith("/"):
                    continue
                try:
                    texts.append(bundle.read(name).decode("utf-8"))
                except UnicodeDecodeError:
                    pass
        joined = "\n".join(texts)
        for secret in SENSITIVE_VALUES:
            self.assertNotIn(secret, joined, f"sensitive value leaked: {secret}")
        return result.stdout, archives[0]

    def test_device_probe_produces_schema_valid_redacted_bundle_and_inventory(self):
        output, archive = self.run_collector("probe", "--adb", str(self.adb))
        self.assertIn(str(archive.resolve()), output)
        self.assertIn("文件清单", output)
        calls = self.command_log.read_text(encoding="utf-8")
        self.assertIn("shell dumpsys display", calls)
        self.assertIn("shell dumpsys window displays", calls)
        self.assertIn("shell dumpsys input", calls)
        self.assertIn("shell getevent -pl", calls)
        self.assertNotIn("shell getprop ro.serialno\n", calls)

    def test_interactive_menu_defaults_to_probe(self):
        output_dir = self.root / "interactive-output"
        environment = self.env.copy()
        environment.pop("ADB_BIN", None)
        environment["PATH"] = str(self.root) + os.pathsep + environment["PATH"]
        result = subprocess.run(
            [str(COLLECTOR), "--output", str(output_dir), "--adb", str(self.adb)],
            input="1\n",
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            env=environment,
            timeout=20,
        )
        self.assertEqual(result.returncode, 0, result.stdout)
        self.assertIn("1) 一键机型测绘", result.stdout)
        self.assertIn(str(output_dir.resolve()), result.stdout)
        self.assertIn("文件清单", result.stdout)
        archives = list(output_dir.glob("*.zip"))
        self.assertEqual(len(archives), 1)
        self.assertEqual(validate_bundle(archives[0]), [])

    def test_probe_caps_collected_payload_and_records_truncation(self):
        large_line = subprocess.check_output(["sh", "-c", "printf '%1000s' x | tr ' ' x"], text=True)
        self.env["FAKE_ADB_LARGE_LINE"] = large_line
        original = self.adb.read_text(encoding="utf-8")
        original = original.replace(
            '"shell dumpsys input") cat <<\'EOF\'',
            '"shell dumpsys input") if [ -n "${FAKE_ADB_LARGE_LINE:-}" ]; then i=0; while [ "$i" -lt 4400 ]; do printf "diagnostic:%s\\n" "$FAKE_ADB_LARGE_LINE"; i=$((i + 1)); done; else cat <<\'EOF\'',
        ).replace(
            "EOF\n  ;;\n  \"shell getevent -pl\"",
            "EOF\nfi\n  ;;\n  \"shell getevent -pl\"",
        )
        self.adb.write_text(original, encoding="utf-8")
        output, archive = self.run_collector("probe")
        self.assertIn("脱敏摘要", output)
        self.assertLessEqual(archive.stat().st_size, 5 * 1024 * 1024)
        with zipfile.ZipFile(archive) as bundle:
            manifest = json.loads(bundle.read("manifest.json"))
            payload_size = sum(item["sizeBytes"] for item in manifest["files"])
        self.assertTrue(manifest["truncation"]["truncated"])
        self.assertLessEqual(payload_size, 4 * 1024 * 1024)
        self.assertTrue(any(gap["reason"] == "TRUNCATED" for gap in manifest["knownGaps"]))

    def test_session_capture_disables_then_restores_formal_release(self):
        output, _archive = self.run_collector("session", "--yes", input_text="\n")
        self.assertIn("恢复", output)
        calls = self.command_log.read_text(encoding="utf-8").splitlines()
        self.assertIn("shell pm disable-user --user 0 top.zainzh.rearscreen", calls)
        self.assertIn("shell pm enable top.zainzh.rearscreen", calls)
        self.assertNotIn("logcat -c", calls)
        with zipfile.ZipFile(_archive) as bundle:
            manifest = json.loads(bundle.read("manifest.json"))
        self.assertTrue(manifest["releaseIsolation"]["isolated"])
        self.assertTrue(manifest["releaseIsolation"]["restoredAfterCapture"])

    def test_session_capture_writes_real_unix_dumpsys_diff(self):
        self.env["FAKE_ADB_CHANGE_DISPLAY"] = "1"
        _output, archive = self.run_collector("session", "--yes", input_text="\n")
        with zipfile.ZipFile(archive) as bundle:
            diff = bundle.read("diagnostics/display-diff.txt").decode("utf-8")
        self.assertIn("---", diff)
        self.assertIn("+++", diff)
        self.assertIn("-Display Devices: 2", diff)
        self.assertIn("+Display Devices: 3", diff)

    def test_failed_formal_release_disable_is_not_reported_as_isolated(self):
        self.env["FAKE_ADB_DISABLE_FAIL"] = "1"
        _output, archive = self.run_collector("session", "--yes", input_text="\n")
        with zipfile.ZipFile(archive) as bundle:
            manifest = json.loads(bundle.read("manifest.json"))
        isolation = manifest["releaseIsolation"]
        self.assertFalse(isolation["isolated"])
        self.assertNotEqual("PM_DISABLE_USER", isolation["mode"])

    def test_formal_release_restore_failure_returns_nonzero(self):
        self.env["FAKE_ADB_ENABLE_FAIL"] = "1"
        output = self.root / "restore-failure"
        result = subprocess.run(
            [str(COLLECTOR), "--mode", "session", "--output", str(output), "--yes"],
            input="\n", text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            env=self.env, timeout=20,
        )
        self.assertNotEqual(0, result.returncode, result.stdout)
        self.assertIn("无法自动恢复正式版", result.stdout)

    def test_crash_logcat_drops_unrelated_application_blocks(self):
        _output, archive = self.run_collector("crash")
        with zipfile.ZipFile(archive) as bundle:
            crash_log = bundle.read("logs/crash-logcat.txt").decode("utf-8")
        self.assertIn("top.zainzh.rearscreen.compat", crash_log)
        self.assertIn("Shizuku: service crash context", crash_log)
        self.assertNotIn("com.third.party.wallet", crash_log)
        self.assertNotIn("third-party purchase history", crash_log)

    def test_session_capture_restores_formal_release_after_sigint_and_sigterm(self):
        for signum in (signal.SIGINT, signal.SIGTERM):
            with self.subTest(signal=signum.name):
                self.command_log.unlink(missing_ok=True)
                output = self.root / ("signal-" + signum.name.lower())
                process = subprocess.Popen(
                    [str(COLLECTOR), "--mode", "session", "--output", str(output), "--yes"],
                    stdin=subprocess.PIPE,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.STDOUT,
                    text=True,
                    env=self.env,
                )
                deadline = time.monotonic() + 10
                while time.monotonic() < deadline:
                    if self.command_log.exists() and "pm disable-user" in self.command_log.read_text(encoding="utf-8"):
                        break
                    if process.poll() is not None:
                        self.fail("collector exited before entering the guided session")
                    time.sleep(0.05)
                else:
                    process.kill()
                    self.fail("collector never started the session")
                process.send_signal(signum)
                process.communicate(timeout=10)
                calls = self.command_log.read_text(encoding="utf-8").splitlines()
                self.assertIn("shell pm enable top.zainzh.rearscreen", calls)

    def test_crash_and_privilege_mode_produces_schema_valid_redacted_bundle(self):
        output, _archive = self.run_collector("crash")
        calls = self.command_log.read_text(encoding="utf-8")
        self.assertIn("logcat -b crash -d", calls)
        self.assertIn("shell dumpsys activity exit-info", calls)
        self.assertIn("shell service list", calls)

    def test_windows_packager_builds_portable_archive_and_rejects_missing_binary(self):
        platform_tools = self.root / "platform-tools"
        platform_tools.mkdir()
        expected = ("adb.exe", "AdbWinApi.dll", "AdbWinUsbApi.dll", "NOTICE.txt")
        for name in expected:
            (platform_tools / name).write_text(name, encoding="utf-8")
        archive = self.root / "portable.zip"
        result = subprocess.run(
            [sys.executable, str(PACKAGER), "--platform-tools", str(platform_tools), "--output", str(archive)],
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
        )
        self.assertEqual(result.returncode, 0, result.stdout)
        with zipfile.ZipFile(archive) as package:
            names = set(package.namelist())
        for name in (
            "Start-ReMRSS-Collector.bat",
            "remrss-adb-collect.ps1",
            "README.txt",
            *("platform-tools/" + item for item in expected),
        ):
            self.assertIn(name, names)
        (platform_tools / "AdbWinApi.dll").unlink()
        failed = subprocess.run(
            [sys.executable, str(PACKAGER), "--platform-tools", str(platform_tools), "--output", str(archive)],
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
        )
        self.assertNotEqual(failed.returncode, 0)
        self.assertIn("AdbWinApi.dll", failed.stdout)
        self.assertTrue(archive.is_file(), "failed packaging must preserve the previous portable ZIP")
        with zipfile.ZipFile(archive) as package:
            self.assertIn("platform-tools/AdbWinApi.dll", package.namelist())

    def test_windows_launcher_and_powershell_contract_are_present(self):
        batch = WINDOWS_DIR / "Start-ReMRSS-Collector.bat"
        script = WINDOWS_DIR / "remrss-adb-collect.ps1"
        readme = WINDOWS_DIR / "README.txt"
        self.assertTrue(batch.is_file())
        self.assertTrue(script.is_file())
        self.assertTrue(readme.is_file())
        batch_text = batch.read_text(encoding="utf-8").lower()
        ps_text = script.read_text(encoding="utf-8").lower()
        readme_text = readme.read_text(encoding="utf-8")
        self.assertIn("remrss-adb-collect.ps1", batch_text)
        self.assertIn("platform-tools\\adb.exe", batch_text)
        for token in ("device_probe", "session_capture", "crash_and_privilege", "finally", "compress-archive", "manifest.json"):
            self.assertIn(token, ps_text)
        self.assertIn("联调采样包", readme_text)
        self.assertIn("不自动上传", readme_text)

    def test_windows_powershell_modes_emit_schema_valid_bundles_when_pwsh_exists(self):
        pwsh = shutil.which("pwsh")
        if not pwsh:
            self.skipTest("pwsh is not installed")
        self.env["FAKE_ADB_CHANGE_DISPLAY"] = "1"
        for mode in ("probe", "session", "crash"):
            with self.subTest(mode=mode):
                if mode == "session":
                    self.command_log.unlink(missing_ok=True)
                output = self.root / ("powershell-" + mode)
                result = subprocess.run(
                    [pwsh, "-NoProfile", "-File", str(WINDOWS_DIR / "remrss-adb-collect.ps1"),
                     "-Mode", mode, "-Output", str(output), "-AdbPath", str(self.adb), "-Yes"],
                    input="\n",
                    text=True,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.STDOUT,
                    env=self.env,
                    timeout=30,
                )
                self.assertEqual(result.returncode, 0, result.stdout)
                archives = list(output.glob("*.zip"))
                self.assertEqual(len(archives), 1, result.stdout)
                self.assertEqual(validate_bundle(archives[0]), [])
                self.assertIn(str(archives[0]), result.stdout)
                self.assertIn("文件清单", result.stdout)
                self.assertIn("脱敏摘要", result.stdout)
                with zipfile.ZipFile(archives[0]) as bundle:
                    manifest = json.loads(bundle.read("manifest.json"))
                self.assertEqual(manifest["captureSource"], "L3_ADB_TOOL")
                self.assertEqual(
                    manifest["captureMode"],
                    {"probe": "DEVICE_PROBE", "session": "SESSION_CAPTURE", "crash": "CRASH_AND_PRIVILEGE"}[mode],
                )
                if mode == "session":
                    with zipfile.ZipFile(archives[0]) as bundle:
                        manifest = json.loads(bundle.read("manifest.json"))
                    self.assertIn("diagnostics/window-diff.txt", {item["path"] for item in manifest["files"]})
                    with zipfile.ZipFile(archives[0]) as bundle:
                        diff = bundle.read("diagnostics/display-diff.txt").decode("utf-8")
                    self.assertIn("-Display Devices: 2", diff)
                    self.assertIn("+Display Devices: 3", diff)
                    self.assertTrue(manifest["releaseIsolation"]["isolated"])
                    self.assertTrue(manifest["releaseIsolation"]["restoredAfterCapture"])
                if mode == "crash":
                    with zipfile.ZipFile(archives[0]) as bundle:
                        names = set(bundle.namelist())
                        crash_log = bundle.read("logs/crash-logcat.txt").decode("utf-8")
                    self.assertTrue({
                        "logs/crash-logcat.txt", "diagnostics/exit-info.txt",
                        "snapshots/package-state.txt", "diagnostics/privilege-state.txt",
                    }.issubset(names))
                    self.assertIn("top.zainzh.rearscreen.compat", crash_log)
                    self.assertNotIn("com.third.party.wallet", crash_log)
                    self.assertNotIn("third-party purchase history", crash_log)
        calls = self.command_log.read_text(encoding="utf-8").splitlines()
        self.assertIn("shell pm disable-user --user 0 top.zainzh.rearscreen", calls)
        self.assertIn("shell pm enable top.zainzh.rearscreen", calls)

        output = self.root / "powershell-interactive"
        result = subprocess.run(
            [pwsh, "-NoProfile", "-File", str(WINDOWS_DIR / "remrss-adb-collect.ps1"),
             "-Output", str(output), "-AdbPath", str(self.adb)],
            input="1\n",
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            env=self.env,
            timeout=30,
        )
        self.assertEqual(result.returncode, 0, result.stdout)
        self.assertIn("一键机型测绘", result.stdout)
        archives = list(output.glob("*.zip"))
        self.assertEqual(len(archives), 1, result.stdout)
        self.assertEqual(validate_bundle(archives[0]), [])

    def test_windows_failed_restore_is_reported_with_nonzero_exit_when_pwsh_exists(self):
        pwsh = shutil.which("pwsh")
        if not pwsh:
            self.skipTest("pwsh is not installed")
        environment = self.env.copy()
        environment["FAKE_ADB_ENABLE_FAIL"] = "1"
        output = self.root / "powershell-restore-failure"
        result = subprocess.run(
            [pwsh, "-NoProfile", "-File", str(WINDOWS_DIR / "remrss-adb-collect.ps1"),
             "-Mode", "session", "-Output", str(output), "-AdbPath", str(self.adb), "-Yes"],
            input="\n", text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            env=environment, timeout=30,
        )
        self.assertNotEqual(0, result.returncode, result.stdout)
        self.assertIn("无法自动恢复正式版", result.stdout)

    def test_windows_failed_disable_is_not_reported_as_isolated_when_pwsh_exists(self):
        pwsh = shutil.which("pwsh")
        if not pwsh:
            self.skipTest("pwsh is not installed")
        environment = self.env.copy()
        environment["FAKE_ADB_DISABLE_FAIL"] = "1"
        output = self.root / "powershell-disable-failure"
        result = subprocess.run(
            [pwsh, "-NoProfile", "-File", str(WINDOWS_DIR / "remrss-adb-collect.ps1"),
             "-Mode", "session", "-Output", str(output), "-AdbPath", str(self.adb), "-Yes"],
            input="\n", text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            env=environment, timeout=30,
        )
        self.assertEqual(0, result.returncode, result.stdout)
        archives = list(output.glob("*.zip"))
        self.assertEqual(1, len(archives), result.stdout)
        with zipfile.ZipFile(archives[0]) as bundle:
            manifest = json.loads(bundle.read("manifest.json"))
        isolation = manifest["releaseIsolation"]
        self.assertFalse(isolation["isolated"])
        self.assertNotEqual("PM_DISABLE_USER", isolation["mode"])


if __name__ == "__main__":
    unittest.main(verbosity=2)
