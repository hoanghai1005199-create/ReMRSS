#!/usr/bin/env python3
"""Exercise the local-document commit guard with real temporary Git indexes."""

from pathlib import Path
import subprocess
import tempfile
import unittest

from check_private_plans import is_private_path

GUARD = Path(__file__).with_name("check_private_plans.py").resolve()
SDK_SAMPLE_PRIVATE_PATHS = [
    "sdk/sample/build/outputs/aar/sample.aar",
    "sdk/sample/standalone/app/build/outputs/apk/debug/app-debug.apk",
    "sdk/sample/standalone/build/reports/problems/problems-report.html",
    "sdk/sample/.gradle/8.10/checksums/checksums.lock",
    "sdk/sample/standalone/app/.kotlin/sessions/session123.bin",
    "build/platform-sdk-sample/outputs/apk/debug/platform-sdk-sample-debug.apk",
    "phone-identity.json",
    "sdk/sample/phone-identity.json",
]


class PrivateDocumentsTest(unittest.TestCase):
    def test_public_paths(self):
        for path in [
            "docs/usage.md", "BUILDING.md", "AGENTS.md", "design-system/mrss-native/MASTER.md",
            "build/other/output.bin",
        ]:
            with self.subTest(path=path):
                self.assertFalse(is_private_path(path))

    def test_private_paths(self):
        for path in [
            "dev-docs/design.md", "dev-docs/nested/notes.md", ".planning/task/a.md",
            "task_plan.md", "docs/findings.md", "nested/DEV-DOCS/log.md", "Progress.md",
            "remrss-lab-device-probe.zip", "backup.remrss-lab.zip", "remrss-adb-session.zip",
            "lab-bundles-raw/capture.zip", ".local/lab-bundles/capture.zip",
            "android/app/build/tmp/lab-overrides-bundle/capture.zip",
            "android/app/build/tmp/lab-overrides-bundle/capture-defaults.zip",
            "android/.kotlin/sessions/session123.bin",
            *SDK_SAMPLE_PRIVATE_PATHS,
        ]:
            with self.subTest(path=path):
                self.assertTrue(is_private_path(path))

    def run_guard(self, names):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            subprocess.run(["git", "init", "-q", str(root)], check=True)
            (root / ".gitignore").write_text("/dev-docs/\n.planning/\n")
            for name in names:
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("test\n")
            subprocess.run(["git", "-C", str(root), "add", "-f", "--", *names], check=True)
            return subprocess.run(["python3", str(GUARD)], cwd=root, capture_output=True, text=True)

    def test_public_index_passes(self):
        self.assertEqual(self.run_guard([
            "docs/usage.md", "BUILDING.md", "sdk/sample/build.gradle.kts",
            "sdk/sample/standalone/build.gradle.kts", "sdk/sample/standalone/app/build.gradle.kts",
        ]).returncode, 0)

    def test_force_added_development_document_fails(self):
        result = self.run_guard(["docs/usage.md", "dev-docs/design.md"])
        self.assertEqual(result.returncode, 1)
        self.assertIn("dev-docs/design.md", result.stderr)

    def test_planning_file_still_fails(self):
        self.assertEqual(self.run_guard([".planning/work/task_plan.md"]).returncode, 1)

    def test_raw_sample_archives_and_directories_fail_when_force_added(self):
        paths = [
            "remrss-lab-device-probe.zip", "backup.remrss-lab.zip", "remrss-adb-session.zip",
            "lab-bundles-raw/capture.zip", ".local/lab-bundles/capture.zip",
            "android/app/build/tmp/lab-overrides-bundle/capture.zip",
            "android/app/build/tmp/lab-overrides-bundle/capture-defaults.zip",
            "android/.kotlin/sessions/session123.bin",
            *SDK_SAMPLE_PRIVATE_PATHS,
        ]
        result = self.run_guard(paths)
        self.assertEqual(result.returncode, 1)
        for path in paths:
            with self.subTest(path=path):
                self.assertIn(path, result.stderr)

    def test_reflow_runner_does_not_load_private_environment_or_user_paths(self):
        source = (GUARD.parents[1] / "tools/test_device_fixture_reflow.py").read_text()
        self.assertNotRegex(source, r"/Users/[^/\s]+")
        self.assertNotIn(".local/", source)

    def test_gitignore_covers_raw_sample_archive_names_and_directories(self):
        root = GUARD.parents[1]
        paths = [
            "remrss-lab-device-probe.zip", "backup.remrss-lab.zip", "remrss-adb-session.zip",
            "lab-bundles-raw/capture.zip", ".local/lab-bundles/capture.zip",
            "android/app/build/tmp/lab-overrides-bundle/capture.zip",
            "android/app/build/tmp/lab-overrides-bundle/capture-defaults.zip",
            "android/.kotlin/sessions/session123.bin",
            *SDK_SAMPLE_PRIVATE_PATHS,
        ]
        for path in paths:
            with self.subTest(path=path):
                result = subprocess.run(
                    ["git", "check-ignore", "-q", str(root / path)], cwd=root,
                    capture_output=True,
                )
                self.assertEqual(0, result.returncode, path)

        for path in [
            "sdk/sample/build.gradle.kts",
            "sdk/sample/standalone/build.gradle.kts",
            "sdk/sample/standalone/app/build.gradle.kts",
            "sdk/sample/src/main/AndroidManifest.xml",
        ]:
            with self.subTest(path=path):
                result = subprocess.run(
                    ["git", "check-ignore", "--no-index", "-q", str(root / path)], cwd=root,
                    capture_output=True,
                )
                self.assertEqual(1, result.returncode, path)


if __name__ == "__main__":
    unittest.main()
