#!/usr/bin/env python3
"""End-to-end reflow tests for real L2 and L3 archive layouts."""
import hashlib
import json
import os
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
from lab_bundle.validator import build_bundle, validate_bundle  # noqa: E402
from test_adb_collector import COLLECTOR, FAKE_ADB  # noqa: E402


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


def l2_engine_archives(folder):
    output = folder / "l2-engine"
    environment = os.environ.copy()
    environment["MRSS_FIXTURE_REFLOW_BUNDLE_DIR"] = str(output)
    result = subprocess.run(
        [
            "./android/gradlew", "-p", "android", ":app:testDebugUnitTest", "--rerun-tasks",
            "--tests", "top.zainzh.rearscreen.DeviceFixtureReflowRegressionTest.emitRealL2BundlesForReflowWhenRequested",
            "--console=plain",
        ],
        cwd=ROOT, env=environment,
        capture_output=True, text=True, timeout=240,
    )
    assert result.returncode == 0, result.stdout + result.stderr
    bundles = [output / "l2-probe.zip", output / "l2-session.zip"]
    assert all(path.is_file() for path in bundles), result.stdout + result.stderr
    return bundles


def l3_collector_archives(folder):
    adb = folder / "adb"
    adb.write_text(FAKE_ADB, encoding="utf-8")
    adb.chmod(0o755)
    environment = os.environ.copy()
    environment.update(
        ADB_BIN=str(adb), FAKE_ADB_LOG=str(folder / "adb-commands.txt"),
        FAKE_ADB_STATE=str(folder / "package-state.txt"), FAKE_ADB_MODEL="17 Pro",
        FAKE_ADB_DEVICE="pudding-pro",
        FAKE_ADB_CHANGE_DISPLAY="1",
    )
    bundles = []
    for mode in ("probe", "session"):
        output = folder / f"l3-{mode}"
        result = subprocess.run(
            [str(COLLECTOR), "--mode", mode, "--output", str(output), "--adb", str(adb), "--yes"],
            input="\n" if mode == "session" else "", text=True,
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=environment, timeout=30,
        )
        assert result.returncode == 0, result.stdout
        archives = list(output.glob("*.zip"))
        assert len(archives) == 1, result.stdout
        assert validate_bundle(archives[0]) == []
        with zipfile.ZipFile(archives[0]) as archive:
            packaged_manifest = json.loads(archive.read("manifest.json"))
        expected_mode = "DEVICE_PROBE" if mode == "probe" else "SESSION_CAPTURE"
        assert packaged_manifest["captureSource"] == "L3_ADB_TOOL"
        assert packaged_manifest["captureMode"] == expected_mode
        bundles.append(archives[0])
    return bundles


def l3_dumpsys_alias_archive(source, destination):
    with zipfile.ZipFile(source) as archive:
        source_manifest = json.loads(archive.read("manifest.json"))
        files = {}
        for name in archive.namelist():
            if name.endswith("/") or name == "manifest.json":
                continue
            target = {
                "snapshots/before-display.txt": "snapshots/dumpsys_before_display.txt",
                "snapshots/after-display.txt": "snapshots/dumpsys_after_display.txt",
                "snapshots/before-input.txt": "snapshots/dumpsys_before_input.txt",
                "snapshots/after-input.txt": "snapshots/dumpsys_after_input.txt",
            }.get(name, name)
            files[target] = archive.read(name)
    build_bundle(destination, source_manifest, files)
    return destination


def run_reflow(bundle, destination, *, ok=True):
    result = subprocess.run([sys.executable, str(ROOT / "tools/reflow_device_fixture.py"),
                             str(bundle), "--out", str(destination)], capture_output=True, text=True)
    assert (result.returncode == 0) is ok, result.stdout + result.stderr
    return result


def main():
    with tempfile.TemporaryDirectory() as temporary:
        folder = Path(temporary)
        l2_bundles = l2_engine_archives(folder)
        l3_bundles = l3_collector_archives(folder)
        alias_bundle = l3_dumpsys_alias_archive(l3_bundles[1], folder / "l3-session-dumpsys-alias.zip")
        bundles = l2_bundles + l3_bundles + [alias_bundle]
        outputs = []
        for archive in bundles:
            with zipfile.ZipFile(archive) as bundle:
                packaged_manifest = json.loads(bundle.read("manifest.json"))
            out = folder / (archive.parent.name + "-" + packaged_manifest["captureMode"].lower() + ".json")
            run_reflow(archive, out)
            sample = json.loads(out.read_text())
            assert sample["fixtureSchemaVersion"] == 1
            assert sample["sourceTier"] in ("L2_LAB_APK", "L3_ADB_TOOL")
            assert {item["displayId"] for item in sample["displays"]} >= {1}
            assert sample["geometry"]["widthPx"] == 976
            assert sample["geometry"]["heightPx"] == 596
            if sample["inputDevices"]:
                assert sample["inputDevices"][0]["eventPath"] == "event#0"
                assert sample["inputDevices"][0]["associatedDisplayId"] == 1
            elif packaged_manifest["captureMode"] == "DEVICE_PROBE":
                raise AssertionError(f"DEVICE_PROBE did not preserve a touchscreen: {archive}")
            assert sample["sanitizedExcerpts"]["rearDisplayId"] == 1
            expected_launchers = (
                ["com.example.launcher/.MainActivity"]
                if packaged_manifest["captureSource"] == "L2_LAB_APK"
                and packaged_manifest["captureMode"] == "DEVICE_PROBE"
                else []
            )
            assert sample["launchers"] == expected_launchers, (archive, sample["launchers"])
            if packaged_manifest["captureSource"] == "L2_LAB_APK":
                assert sample["geometry"]["safeTopPx"] == 28
                assert sample["geometry"]["safeBottomPx"] == 0
            else:
                assert sample["geometry"]["safeTopPx"] == 0
                assert sample["geometry"]["safeBottomPx"] == 0
            content = out.read_text()
            for forbidden in ("/dev/input", "2026-12-07T00:00", "event1", "event8"):
                assert forbidden not in content
            outputs.append(sample)
        assert {sample["sourceTier"] for sample in outputs} == {"L2_LAB_APK", "L3_ADB_TOOL"}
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
            geometry = sample["geometry"]
            assert 0 <= geometry["safeTopPx"] <= geometry["heightPx"]
            assert 0 <= geometry["safeBottomPx"] <= geometry["heightPx"]
            if sample_path.name == "17-pro-max.json":
                assert geometry["safeTopPx"] == 28
                assert geometry["safeBottomPx"] == 0
            if sample_path.name == "17-pro.json":
                assert geometry["safeTopPx"] == 0
                assert geometry["safeBottomPx"] == 0

        raw_path = ROOT / "lab-bundles-raw/volunteer.remrss-lab.zip"
        ignored = subprocess.run(["git", "check-ignore", "-q", str(raw_path)], cwd=ROOT).returncode == 0
        assert ignored, f"raw archive is not ignored: {raw_path}"
    print("PASS L2-engine/L3-collector DEVICE_PROBE and SESSION_CAPTURE reflow, privacy refusal, repository samples, and raw archive ignore")


if __name__ == "__main__":
    main()
