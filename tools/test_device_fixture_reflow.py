#!/usr/bin/env python3
"""End-to-end reflow tests for real L2 and L3 archive layouts."""
import json
import hashlib
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
from lab_bundle.validator import build_bundle  # noqa: E402


def manifest(source):
    return {
        "schemaVersion": 1, "captureSource": source,
        "captureMode": "DEVICE_PROBE", "timeWindow": {
            "startedAtUtc": "2026-01-01T00:00:00Z", "endedAtUtc": "2026-01-01T00:00:01Z",
            "durationMs": 1000, "autoStopped": False, "stopReason": "complete",
        },
        "app": {"packageName": "top.zainzh.rearscreen.compat", "versionName": "1", "versionCode": 1,
                "buildType": "compatibility", "uriScheme": "remrss-compat"},
        "device": {"manufacturer": "Xiaomi", "brand": "Xiaomi", "model": "17 Pro Max",
                    "device": "pudding", "marketName": "17 Pro Max", "sdkInt": 35,
                    "release": "15", "miuiVersion": "OS2", "buildDisplay": "OS2.0",
                    "fingerprintHash": "a" * 64},
        "releaseIsolation": {"formalPackageName": "top.zainzh.rearscreen", "installed": True,
                              "isolated": False, "wasEnabledBefore": True, "restoredAfterCapture": True,
                              "mode": "NONE"},
        "activeOverrides": [], "files": [],
        "redaction": {"policyVersion": 1, "appliedRules": ["imei_meid"], "redactedCounts": {}},
        "truncation": {"truncated": False, "limitBytes": 1000, "actualBytes": 0, "droppedItems": []},
        "knownGaps": [], "correlatedOperationIds": [],
    }


def archives(folder):
    l2 = {
        "snapshots/compatibility_raw.json": json.dumps({"schema": 1, "display": {"selectedId": 1}}),
        "snapshots/rear_display_state.json": json.dumps({"rearDisplayState": json.dumps({"selectedId": 1, "displays": [{"id": 1, "width": 976, "height": 596, "density": 450, "type": 1, "flags": 0, "name": "Rear display", "unique": "secret-physical-id"}]})}),
        "snapshots/camera_cutout_geometry.json": json.dumps({"rearCastViewport": {"physicalWidth": 976, "physicalHeight": 596, "top": 28, "bottom": 0, "left": 0, "right": 0}}),
        "snapshots/dumpsys_display.txt": "Display 1: type=INTERNAL, name=Rear display, 976 x 596, density 450\n",
        "snapshots/dumpsys_window_displays.txt": "Display 1 windows: rear display\n",
        "snapshots/dumpsys_input.txt": "Device 8: Xiaomi_Touch_Input_1\n  Viewport INTERNAL: displayId=1\n",
        "snapshots/input_devices_getevent.txt": "add device 8: /dev/input/event8\n name: \"Xiaomi_Touch_Input_1\"\n ABS_MT_POSITION_X min 0, max 119999\n ABS_MT_POSITION_Y min 0, max 71999\n ABS_MT_SLOT min 0, max 9\n INPUT_PROP_DIRECT\n",
        "snapshots/launcher_candidates.txt": "com.example.launcher/.MainActivity\n/tmp/user/private/launcher.apk\n",
    }
    l3 = {
        "snapshots/device-properties.txt": "ro.product.manufacturer=Xiaomi\nro.product.brand=Xiaomi\nro.product.model=17 Pro\nro.product.device=pudding-pro\nro.build.version.sdk=35\nro.build.version.release=15\nro.miui.ui.version.name=OS2\nro.build.fingerprint=private/fingerprint/user/release-keys\n",
        "snapshots/probe-display.txt": "Display 0: type=INTERNAL, name=Main, 1200 x 2608, density 480\nDisplay 1: type=INTERNAL, name=Rear display, 976 x 596, density 450\n",
        "snapshots/probe-window-displays.txt": "Display 1 windows: rear display\n",
        "snapshots/probe-input.txt": "Device 8: Xiaomi_Touch_Input_1\n  Viewport INTERNAL: displayId=1\n",
        "snapshots/getevent.txt": "add device 8: /dev/input/event8\n name: \"Xiaomi_Touch_Input_1\"\n ABS_MT_POSITION_X min 0, max 119999\n ABS_MT_POSITION_Y min 0, max 71999\n ABS_MT_SLOT min 0, max 9\n INPUT_PROP_DIRECT\n",
        "snapshots/package-state.txt": "com.example.launcher/.MainActivity\n",
    }
    for source, files, name in (("L2_LAB_APK", l2, "l2.zip"), ("L3_ADB_TOOL", l3, "l3.zip")):
        bundle_manifest = manifest(source)
        if source == "L3_ADB_TOOL":
            bundle_manifest["device"]["model"] = "17 Pro"
        build_bundle(folder / name, bundle_manifest, files)


def run_reflow(bundle, destination, *, ok=True):
    result = subprocess.run([sys.executable, str(ROOT / "tools/reflow_device_fixture.py"),
                             str(bundle), "--out", str(destination)], capture_output=True, text=True)
    assert (result.returncode == 0) is ok, result.stdout + result.stderr
    return result


def main():
    with tempfile.TemporaryDirectory() as temporary:
        folder = Path(temporary)
        archives(folder)
        outputs = []
        for archive in (folder / "l2.zip", folder / "l3.zip"):
            out = folder / (archive.stem + ".json")
            run_reflow(archive, out)
            sample = json.loads(out.read_text())
            assert sample["fixtureSchemaVersion"] == 1
            assert sample["sourceTier"] in ("L2_LAB_APK", "L3_ADB_TOOL")
            assert sample["displays"] and sample["geometry"]["widthPx"] == 976
            assert sample["inputDevices"][0]["eventPath"] == "event#0"
            assert sample["inputDevices"][0]["associatedDisplayId"] == 1
            assert sample["sanitizedExcerpts"]["rearDisplayId"] == 1
            assert sample["launchers"] == ["com.example.launcher/.MainActivity"]
            content = out.read_text()
            for forbidden in ("/dev/input", "private/fingerprint", "2026-01-01T00:00", "event8"):
                assert forbidden not in content
            outputs.append(sample)
        assert outputs[0]["sourceTier"] == "L2_LAB_APK"
        assert outputs[1]["sourceTier"] == "L3_ADB_TOOL"
        assert {sample["deviceProfile"]["model"] for sample in outputs} == {"17 Pro Max", "17 Pro"}

        bad = folder / "bad.zip"
        with zipfile.ZipFile(bad, "w") as archive:
            archive.writestr("manifest.json", "{}")
        protected_out = folder / "must-not-exist.json"
        run_reflow(bad, protected_out, ok=False)
        assert not protected_out.exists()

        sensitive = folder / "sensitive.zip"
        payload = b"IMEI=123456789012345\n"
        bad_manifest = manifest("L3_ADB_TOOL")
        bad_manifest["files"] = [{"path": "snapshots/dumpsys_display.txt", "sizeBytes": len(payload),
                                  "sha256": hashlib.sha256(payload).hexdigest(), "category": "snapshot",
                                  "redacted": False, "optionalIncluded": False}]
        with zipfile.ZipFile(sensitive, "w") as archive:
            archive.writestr("manifest.json", json.dumps(bad_manifest))
            archive.writestr("snapshots/dumpsys_display.txt", payload)
        sensitive_out = folder / "sensitive.json"
        run_reflow(sensitive, sensitive_out, ok=False)
        assert not sensitive_out.exists()

        for sample_path in sorted((ROOT / "tools/fixtures/device_profiles").glob("*.json")):
            sample = json.loads(sample_path.read_text())
            assert sample["fixtureSchemaVersion"] == 1
            assert sample["displays"] and sample["inputDevices"]

        raw_path = ROOT / "lab-bundles-raw/volunteer.remrss-lab.zip"
        ignored = subprocess.run(["git", "check-ignore", "-q", str(raw_path)], cwd=ROOT).returncode == 0
        assert ignored, f"raw archive is not ignored: {raw_path}"
    print("PASS L2/L3 fixture reflow, privacy refusal, repository samples, and raw archive ignore")


if __name__ == "__main__":
    main()
