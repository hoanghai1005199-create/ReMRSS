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
    "com.example.wallet/.PrivateActivity",
    "local:private-identifier",
    "personal screen label",
    "third-party arbitrary diagnostic note",
    "FAKE_SERIAL",
    "REPLACEMENT_SERIAL",
    "Xiaomi_Touch_Input_1",
    "Xiaomi_Touch_Input_2",
    "secret",
    "secret-device-descriptor",
    "private-exit-message",
    "wallet focused window details",
    "com.personal.wallet/.PrivateActivity",
    "DO-NOT-SHARE-COUNT",
    "DO-NOT-SHARE-WINDOW",
    "/home/example/private",
    "ReMRSS failure",
    "third-party arbitrary diagnostic note",
)


FAKE_ADB = r'''#!/bin/sh
set -eu
if [ "${1:-}" = devices ]; then
  devices=${FAKE_ADB_DEVICES:-FAKE_SERIAL device}
  if [ "${FAKE_ADB_REPLACE_DEVICE_AFTER_DISABLE:-0}" = 1 ] && [ -n "${FAKE_ADB_DEVICES_FILE:-}" ] && [ -f "$FAKE_ADB_DEVICES_FILE" ]; then devices=$(cat "$FAKE_ADB_DEVICES_FILE"); fi
  printf 'List of devices attached\n%s\n' "$devices"
  exit 0
fi
if [ "${1:-}" = -s ]; then
  selected=$2
  shift 2
  devices=${FAKE_ADB_DEVICES:-FAKE_SERIAL device}
  if [ "${FAKE_ADB_REPLACE_DEVICE_AFTER_DISABLE:-0}" = 1 ] && [ -n "${FAKE_ADB_DEVICES_FILE:-}" ] && [ -f "$FAKE_ADB_DEVICES_FILE" ]; then devices=$(cat "$FAKE_ADB_DEVICES_FILE"); fi
  current=$(printf '%s\n' "$devices" | awk '$2 == "device" { print $1 }')
  if ! printf '%s\n' "$current" | grep -Fxq "$selected"; then
    echo 'error: selected device is unavailable' >&2
    exit 42
  fi
fi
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
    echo 'Package top.zainzh.rearscreen new state: disabled-user'
    if [ "${FAKE_ADB_REPLACE_DEVICE_AFTER_DISABLE:-0}" = 1 ]; then printf 'REPLACEMENT_SERIAL device\n' > "$FAKE_ADB_DEVICES_FILE"; fi ;;
  "shell pm enable top.zainzh.rearscreen")
    if [ "${FAKE_ADB_ENABLE_FAIL:-0}" = 1 ]; then echo 'enable failed' >&2; exit 19; fi
    printf enabled > "$FAKE_ADB_STATE"
    echo 'Package top.zainzh.rearscreen new state: enabled' ;;
  "shell dumpsys display")
    if [ "${FAKE_ADB_MULTI_TOUCH:-0}" = 1 ]; then
      cat <<'EOF'
Display Devices: 3 DO-NOT-SHARE-COUNT
Display 0: type=INTERNAL, name=Main, 1220 x 2712, density 480
mBaseDisplayInfo=DisplayInfo{"Rear 16 x 9, displayId 9, type EXTERNAL", displayId 1, type INTERNAL, real 976 x 596, density 450, uniqueId "local:private-identifier"}
Display 1: type=INTERNAL, name=Duplicate private label, 1 x 2, density 3
Display 2: type=EXTERNAL, name=Personal panel, 800 x 600, density 320
EOF
    elif [ "${FAKE_ADB_CHANGE_DISPLAY:-0}" = 1 ] && [ "$(grep -xc 'shell dumpsys display' "$FAKE_ADB_LOG")" -gt 1 ]; then
      cat <<'EOF'
Display Devices: 3
Display 0: type=INTERNAL, name=Main, 1220 x 2712, density 480
Display 1: type=INTERNAL, name=Rear display, 976 x 596, density 450
  mPrimaryClip=ClipData { text=clipboard secret phrase }
  android.text="private notification body"
  accountName="volunteer@example.test"
  DisplayDeviceInfo{"personal screen label": uniqueId="local:private-identifier", 976 x 596}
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
  "shell dumpsys window displays")
    cat <<'EOF'
WINDOW MANAGER DISPLAY CONTENTS
  mDisplayId=0 DO-NOT-SHARE-WINDOW
  Notification title="private notification body"
  mCurrentFocus=Window{123 u0 com.personal.wallet/.PrivateActivity}
  FocusedWindows: com.personal.wallet/.PrivateActivity wallet focused window details
EOF
    if [ "${FAKE_ADB_CHANGE_DISPLAY:-0}" = 1 ] && [ "$(grep -xc 'shell dumpsys window displays' "$FAKE_ADB_LOG")" -gt 1 ]; then
      echo '  Window{123 mFrame=[0,0][900,500] com.personal.wallet/.PrivateActivity}'
    else
      echo '  Window{123 mFrame=[0,0][976,596] com.personal.wallet/.PrivateActivity}'
    fi
    echo '  Cookie: session=secret-cookie-789' ;;

  "shell dumpsys input")
    if [ -n "${FAKE_ADB_LARGE_LINE:-}" ]; then
      i=0
      while [ "$i" -lt 120000 ]; do
        printf 'ABS_MT_POSITION_X min 0, max 119999\n'
        i=$((i + 1))
      done
    elif [ "${FAKE_ADB_MULTI_TOUCH:-0}" = 1 ]; then
      cat <<'EOF'
INPUT MANAGER (dumpsys input)
  Device 1: Xiaomi_Touch_Input_1
    Descriptor: secret-device-descriptor
    Viewport INTERNAL: displayId=1, uniqueId='local:private-identifier', valid=true
  Device 2: Xiaomi_Touch_Input_2
    Descriptor: secret-device-descriptor
    Viewport INTERNAL: displayId=2, uniqueId='local:private-identifier', valid=true
EOF
    else
      cat <<'EOF'
INPUT MANAGER (dumpsys input)
  Device 1: Xiaomi_Touch_Input_1
    Descriptor: secret-device-descriptor
    Viewport INTERNAL: displayId=1, uniqueId='local:private-identifier', valid=true
  ro.serialno: UNIQUE-SERIAL-123
  AA:BB:CC:DD:EE:FF
  imei=123456789012345
  meid=A0000000000000
  phone=13800138000
EOF
    fi ;;
  "shell getevent -pl")
    if [ "${FAKE_ADB_MULTI_TOUCH:-0}" = 1 ]; then
      cat <<'EOF'
add device 2: /dev/input/event2
  name: "Xiaomi_Touch_Input_2"
  ABS_MT_POSITION_X min 0, max 59999
  ABS_MT_POSITION_Y min 0, max 39999
  INPUT_PROP_DIRECT
add device 1: /dev/input/event1
  name: "Xiaomi_Touch_Input_1"
  location: "secret"
  ABS_MT_POSITION_X min 0, max 119999
  ABS_MT_POSITION_Y min 0, max 71999
  INPUT_PROP_DIRECT
EOF
    else
      cat <<'EOF'
add device 1: /dev/input/event1
  name: "Xiaomi_Touch_Input_1"
  location: "secret"
  ABS_MT_POSITION_X min 0, max 119999
  ABS_MT_POSITION_Y min 0, max 71999
  INPUT_PROP_DIRECT
  location: "secret"
  serial: "UNIQUE-SERIAL-123"
  mac=AA:BB:CC:DD:EE:FF
EOF
    fi ;;
  "shell dumpsys activity exit-info") cat <<'EOF'
Historical Process Exit
top.zainzh.rearscreen subreason=7 reason=4 (CRASH) subreason=0 (UNKNOWN) timestamp=2026-12-29 08:02:11.008 description=private-exit-message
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
12-07 10:00:00.010  1100  1100 E AndroidRuntime: java.lang.IllegalArgumentException: Process: top.zainzh.rearscreen, PID: 1300
12-07 10:00:00.010  1300  1300 E AndroidRuntime: FATAL EXCEPTION: interleaved third party
12-07 10:00:00.010  1300  1300 E AndroidRuntime: Process: top.zainzh.rearscreenother, PID: 1300
12-07 10:00:00.011  1100  1100 E AndroidRuntime: Process: top.zainzh.rearscreen.compat, PID: 1100
12-07 10:00:00.012  1100  1100 E AndroidRuntime: kotlin.UninitializedPropertyAccessException: ReMRSS failure
12-07 10:00:00.013  1100  1100 E AndroidRuntime: at top.zainzh.rearscreen.compat.MainActivity.onCreate(MainActivity.java:1)
12-07 10:00:00.014  1100  1100 E ReMRSS[/home/example/private]: private log label and free message
12-07 10:00:00.015  1100  1100 E Shizuku: service crash context
12-07 10:00:00.016  1100  1100 E Shizuku : padded private service context
12-07 10:00:00.017  1100  1100 E ReMRSS  : padded private app context
12-07 10:00:00.018  1100  1100 E ShizukuX : pseudo-tag private context
12-07 10:00:00.019  1100  1100 E Shizuku name: malformed private context
12-07 10:00:00.019  1100  1100 E Shizuku missing-colon private context
12-07 10:00:00.020  1200  1200 E AndroidRuntime: FATAL EXCEPTION: main
12-07 10:00:00.021  1200  1200 E AndroidRuntime: Process: top.zainzh.rearscreen.compat:modruntime, PID: 1200
12-07 10:00:00.022  1200  1200 E AndroidRuntime: android.view.InflateException
12-07 10:00:00.023  1200  1200 E AndroidRuntime: at top.zainzh.rearscreen.compat.Panel.<init>(Panel.java:1)
12-07 10:00:00.024  1200  1200 E AndroidRuntime: at top.zainzh.rearscreen.compat.Panel.build(Panel.java:2)
12-07 10:00:00.030  1400  1400 E AndroidRuntime: FATAL EXCEPTION: malformed identity
12-07 10:00:00.031  1400  1400 E AndroidRuntime: Process: top.zainzh.rearscreen, PID: 9999 PID: 1400
12-07 10:00:00.032  1400  1400 E AndroidRuntime: IllegalStateException: FATAL EXCEPTION from plugin at top.zainzh.rearscreen.Fake.foo(Plugin.java:1)
12-07 10:00:00.033  1400  1400 E AndroidRuntime: Process: top.zainzh.rearscreen, PID: 1400
12-07 10:00:00.034  1400  1400 E AndroidRuntime: at top.zainzh.rearscreen.Fake.foo(Plugin.java:2)
12-07 10:00:00.040  1500  1500 E AndroidRuntime: FATAL EXCEPTION: wrong first identity
12-07 10:00:00.041  1500  1500 E AndroidRuntime: Process: top.zainzh.rearscreen.Compat, PID: 1500
12-07 10:00:00.042  1500  1500 E AndroidRuntime: Process: top.zainzh.rearscreen.compat, PID: 1500
12-07 10:00:00.043  1500  1500 E AndroidRuntime: java.lang.RuntimeException: should not appear
12-07 10:00:00.025  1300  1300 E AndroidRuntime: FATAL EXCEPTION: third-party
12-07 10:00:00.026  1300  1300 E AndroidRuntime: Process: top.zainzh.rearscreenother, PID: 1300
12-07 10:00:00.027  1400  1400 E AndroidRuntime: Process: top.zainzh.rearscreen.compat, PID: 9999
EOF
    ;;
  "logcat -d -v threadtime -T 12-07 10:00:00.004"|"logcat -d -v threadtime") cat <<'EOF'
12-07 10:00:00.000  1000  1000 E AndroidRuntime: FATAL EXCEPTION: main
12-07 10:00:00.001  1000  1000 E AndroidRuntime: access_token=secret-access-456
12-07 10:00:00.002  2000  2000 I com.third.party: third-party purchase history
12-07 10:00:00.003  1000  1000 I ReMRSS: email volunteer@example.test
12-07 10:00:00.003  1000  1000 W WindowManager: third-party arbitrary diagnostic note com.example.wallet/.PrivateActivity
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
        (self.root / "devices.txt").write_text("FAKE_SERIAL device\n", encoding="utf-8")
        self.env = os.environ.copy()
        self.env.update(
            ADB_BIN=str(self.adb), FAKE_ADB_LOG=str(self.command_log),
            FAKE_ADB_STATE=str(self.package_state),
            FAKE_ADB_DEVICES_FILE=str(self.root / "devices.txt"),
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
            self.assertFalse(any(name.endswith(".raw") or "touch-name-map" in name for name in names))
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

    def test_requires_exactly_one_ready_device_before_any_device_operation(self):
        for listing in ("ONE offline\n", "ONE device\nTWO device\n", "ONE unauthorized\n"):
            with self.subTest(listing=listing):
                self.command_log.unlink(missing_ok=True)
                self.env["FAKE_ADB_DEVICES"] = listing
                result = subprocess.run(
                    [str(COLLECTOR), "--mode", "probe", "--output", str(self.root / "no-device")],
                    text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=self.env, timeout=10,
                )
                self.assertNotEqual(0, result.returncode, result.stdout)
                self.assertIn("恰好连接一台", result.stdout)
                self.assertFalse(self.command_log.exists())
        (self.root / "devices.txt").write_text("FAKE_SERIAL device\n", encoding="utf-8")

    def test_replacement_device_is_never_used_after_original_disconnect(self):
        self.env["FAKE_ADB_REPLACE_DEVICE_AFTER_DISABLE"] = "1"
        output = self.root / "replacement-device"
        result = subprocess.run(
            [str(COLLECTOR), "--mode", "session", "--output", str(output), "--yes"],
            input="\n", text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            env=self.env, timeout=15,
        )
        self.assertNotEqual(0, result.returncode, result.stdout)
        self.assertIn("原手机", result.stdout)
        self.assertNotIn("REPLACEMENT_SERIAL", result.stdout)
        calls = self.command_log.read_text(encoding="utf-8").splitlines()
        self.assertTrue(calls)
        self.assertNotIn("shell pm enable top.zainzh.rearscreen", calls)
        self.assertFalse(list(output.glob("*.zip")))

    def test_redacted_touch_names_remain_distinct_and_reflow_associations_survive(self):
        self.env["FAKE_ADB_MULTI_TOUCH"] = "1"
        _output, archive = self.run_collector("probe")
        reflow_output = self.root / "reflow-touch.json"
        result = subprocess.run(
            [sys.executable, str(ROOT / "tools/reflow_device_fixture.py"), str(archive), "--out", str(reflow_output)],
            text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=10,
        )
        self.assertEqual(0, result.returncode, result.stdout)
        fixture = json.loads(reflow_output.read_text(encoding="utf-8"))
        self.assertEqual((976, 596), (fixture["geometry"]["widthPx"], fixture["geometry"]["heightPx"]))
        self.assertEqual(
            [("event#0", 2), ("event#1", 1)],
            [(item["eventPath"], item["associatedDisplayId"]) for item in fixture["inputDevices"]],
        )
        self.assertTrue(all(item["isTouchscreen"] for item in fixture["inputDevices"]))
        self.assertNotIn("Xiaomi_Touch_Input", result.stdout)

        pwsh = shutil.which("pwsh")
        if pwsh:
            windows_output = self.root / "windows-multi-touch"
            windows_result = subprocess.run(
                [pwsh, "-NoProfile", "-File", str(WINDOWS_DIR / "remrss-adb-collect.ps1"),
                 "-Mode", "probe", "-Output", str(windows_output), "-AdbPath", str(self.adb)],
                text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=self.env, timeout=20,
            )
            self.assertEqual(0, windows_result.returncode, windows_result.stdout)
            windows_archive = next(windows_output.glob("*.zip"))
            windows_reflow = self.root / "windows-reflow-touch.json"
            windows_reflow_result = subprocess.run(
                [sys.executable, str(ROOT / "tools/reflow_device_fixture.py"), str(windows_archive), "--out", str(windows_reflow)],
                text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=10,
            )
            self.assertEqual(0, windows_reflow_result.returncode, windows_reflow_result.stdout)
            windows_fixture = json.loads(windows_reflow.read_text(encoding="utf-8"))
            self.assertEqual((976, 596), (windows_fixture["geometry"]["widthPx"], windows_fixture["geometry"]["heightPx"]))
            self.assertEqual(1, sum(item["displayId"] == 1 for item in windows_fixture["displays"]))
            self.assertEqual(
                [("event#0", 2), ("event#1", 1)],
                [(item["eventPath"], item["associatedDisplayId"]) for item in windows_fixture["inputDevices"]],
            )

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
        with zipfile.ZipFile(archive) as bundle:
            window_diff = bundle.read("diagnostics/window-diff.txt").decode("utf-8")
        self.assertIn("WindowGeometry mFrame=[0,0][976,596]", window_diff)
        self.assertIn("WindowGeometry mFrame=[0,0][900,500]", window_diff)
        reflow_output = self.root / "session-reflow.json"
        reflow = subprocess.run(
            [sys.executable, str(ROOT / "tools/reflow_device_fixture.py"), str(archive), "--out", str(reflow_output)],
            text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=10,
        )
        self.assertEqual(0, reflow.returncode, reflow.stdout)
        fixture = json.loads(reflow_output.read_text(encoding="utf-8"))
        self.assertEqual((976, 596), (fixture["geometry"]["widthPx"], fixture["geometry"]["heightPx"]))
        self.assertEqual("event#0", fixture["inputDevices"][0]["eventPath"])
        self.assertEqual(1, fixture["inputDevices"][0]["associatedDisplayId"])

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
        self.assertFalse(list(output.glob("*.zip")), "failed restore must not leave a success bundle")

    def assert_safe_short_tag_rows(self, crash_log):
        tag_rows = [
            line for line in crash_log.splitlines()
            if line.endswith(" Shizuku:") or line.endswith(" ReMRSS:")
        ]
        self.assertEqual([
            "12-07 10:00:00.015 E Shizuku:",
            "12-07 10:00:00.016 E Shizuku:",
            "12-07 10:00:00.017 E ReMRSS:",
        ], tag_rows)
        for private_marker in (
            "service crash context", "padded private", "malformed private",
            "pseudo-tag", "missing-colon",
        ):
            self.assertNotIn(private_marker, crash_log)

    def test_crash_logcat_drops_unrelated_application_blocks(self):
        _output, archive = self.run_collector("crash")
        with zipfile.ZipFile(archive) as bundle:
            crash_log = bundle.read("logs/crash-logcat.txt").decode("utf-8")
        self.assertIn("top.zainzh.rearscreen.compat", crash_log)
        self.assertNotIn("com.third.party.wallet", crash_log)
        self.assertNotIn("third-party purchase history", crash_log)
        with zipfile.ZipFile(archive) as bundle:
            exit_info = bundle.read("diagnostics/exit-info.txt").decode("utf-8")
        self.assertIn("reason=4 subreason=7 timestamp=2026-12-29T08:02:11.008", exit_info)
        self.assertNotIn("private-exit-message", exit_info)
        self.assert_safe_short_tag_rows(crash_log)
        self.assertIn("exception=kotlin.UninitializedPropertyAccessException", crash_log)
        self.assertIn("stack=top.zainzh.rearscreen.compat.MainActivity.onCreate", crash_log)
        self.assertIn("exception=android.view.InflateException", crash_log)
        self.assertIn("stack=top.zainzh.rearscreen.compat.Panel.<init>", crash_log)
        self.assertIn("appProcess=top.zainzh.rearscreen.compat:modruntime", crash_log)
        self.assertEqual(2, crash_log.count("fatal exception"))
        self.assertNotIn("rearscreenother", crash_log)
        self.assertNotIn("IllegalStateException", crash_log)
        self.assertNotIn("Fake.foo", crash_log)
        self.assertNotIn("should not appear", crash_log)
        self.assertNotIn("ReMRSS[", crash_log)
        self.assertNotIn("service crash context", crash_log)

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
        self.assertTrue(script.read_bytes().startswith(b"\xef\xbb\xbf"), "PowerShell 5.1 needs UTF-8 BOM for Chinese script text")
        batch.read_text(encoding="ascii")
        self.assertIn("exit /b %exit_code%", batch_text)
        self.assertIn("platform-tools\\adb.exe", batch_text)
        for token in ("device_probe", "session_capture", "crash_and_privilege", "finally", "createentryfromfile", "manifest.json"):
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
                output = self.root / (("[Lab]" if mode == "probe" else "powershell") + "-" + mode)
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
                    names = bundle.namelist()
                    package_text = "\n".join(
                        bundle.read(name).decode("utf-8")
                        for name in names
                        if not name.endswith("/")
                    )
                for secret in SENSITIVE_VALUES:
                    self.assertNotIn(secret, package_text, f"Windows bundle leaked sensitive value: {secret}")
                self.assertFalse(any(name.endswith(".raw") or "touch-name-map" in name for name in names))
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
                        exit_info = bundle.read("diagnostics/exit-info.txt").decode("utf-8")
                    self.assertTrue({
                        "logs/crash-logcat.txt", "diagnostics/exit-info.txt",
                        "snapshots/package-state.txt", "diagnostics/privilege-state.txt",
                    }.issubset(names))
                    self.assertIn("top.zainzh.rearscreen.compat", crash_log)
                    self.assertNotIn("com.third.party.wallet", crash_log)
                    self.assertNotIn("third-party purchase history", crash_log)
                    self.assertIn("reason=4 subreason=7 timestamp=2026-12-29T08:02:11.008", exit_info)
                    self.assertNotIn("private-exit-message", exit_info)
                    self.assert_safe_short_tag_rows(crash_log)
                    self.assertIn("exception=kotlin.UninitializedPropertyAccessException", crash_log)
                    self.assertIn("stack=top.zainzh.rearscreen.compat.MainActivity.onCreate", crash_log)
                    self.assertIn("exception=android.view.InflateException", crash_log)
                    self.assertIn("stack=top.zainzh.rearscreen.compat.Panel.<init>", crash_log)
                    self.assertIn("appProcess=top.zainzh.rearscreen.compat:modruntime", crash_log)
                    self.assertEqual(2, crash_log.count("fatal exception"))
                    self.assertNotIn("rearscreenother", crash_log)
                    self.assertNotIn("ReMRSS[", crash_log)
                    self.assertNotIn("service crash context", crash_log)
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

    def test_windows_requires_one_ready_device_and_never_switches_after_disconnect(self):
        pwsh = shutil.which("pwsh")
        if not pwsh:
            self.skipTest("pwsh is not installed")
        environment = self.env.copy()
        environment["FAKE_ADB_DEVICES"] = "ONE device\nTWO device"
        result = subprocess.run(
            [pwsh, "-NoProfile", "-File", str(WINDOWS_DIR / "remrss-adb-collect.ps1"),
             "-Mode", "probe", "-Output", str(self.root / "windows-no-device"), "-AdbPath", str(self.adb)],
            text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=environment, timeout=15,
        )
        self.assertNotEqual(0, result.returncode, result.stdout)
        self.assertIn("恰好连接一台", result.stdout)
        self.assertFalse(self.command_log.exists())

        environment["FAKE_ADB_DEVICES"] = "FAKE_SERIAL device"
        environment["FAKE_ADB_REPLACE_DEVICE_AFTER_DISABLE"] = "1"
        result = subprocess.run(
            [pwsh, "-NoProfile", "-File", str(WINDOWS_DIR / "remrss-adb-collect.ps1"),
             "-Mode", "session", "-Output", str(self.root / "windows-replacement"), "-AdbPath", str(self.adb), "-Yes"],
            input="\n", text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=environment, timeout=15,
        )
        self.assertNotEqual(0, result.returncode, result.stdout)
        self.assertIn("原手机", result.stdout)
        self.assertNotIn("REPLACEMENT_SERIAL", result.stdout)
        calls = self.command_log.read_text(encoding="utf-8").splitlines()
        self.assertNotIn("shell pm enable top.zainzh.rearscreen", calls)
        self.assertFalse(list((self.root / "windows-replacement").glob("*.zip")))


    def test_windows_uses_literal_lab_working_directory_and_adb_path(self):
        pwsh = shutil.which("pwsh")
        if not pwsh:
            self.skipTest("pwsh is not installed")
        lab = self.root / "[Lab]"
        lab.mkdir()
        adb = lab / "adb"
        adb.write_text(FAKE_ADB, encoding="utf-8")
        adb.chmod(0o755)
        environment = self.env.copy()
        environment.update(ADB_BIN=str(adb), FAKE_ADB_LOG=str(lab / "commands.txt"))
        result = subprocess.run(
            [pwsh, "-NoProfile", "-File", str(WINDOWS_DIR / "remrss-adb-collect.ps1"),
             "-Mode", "probe", "-AdbPath", str(adb)],
            cwd=lab, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            env=environment, timeout=20,
        )
        self.assertEqual(0, result.returncode, result.stdout)
        archives = list(lab.glob("*.zip"))
        self.assertEqual(1, len(archives), result.stdout)
        self.assertEqual([], validate_bundle(archives[0]))
        self.assertNotIn("System32", result.stdout)


if __name__ == "__main__":
    unittest.main(verbosity=2)
