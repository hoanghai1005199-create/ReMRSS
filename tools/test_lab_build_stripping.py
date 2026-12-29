#!/usr/bin/env python3
"""Fast standard-library tests for the release/compat APK stripping gate."""

from pathlib import Path
import struct
import tempfile
import unittest
import zipfile

import check_lab_build_stripping as gate


def fake_dex(descriptor: str) -> bytes:
    """Build the smallest DEX class table needed to exercise descriptor parsing."""
    encoded = descriptor.encode("utf-8")
    string_data = bytes([len(descriptor)]) + encoded + b"\0"
    string_ids_off = 0x70
    type_ids_off = string_ids_off + 4
    class_defs_off = type_ids_off + 4
    string_data_off = class_defs_off + 32
    dex = bytearray(string_data_off + len(string_data))
    dex[:8] = b"dex\n035\0"
    struct.pack_into("<I", dex, 56, 1)
    struct.pack_into("<I", dex, 60, string_ids_off)
    struct.pack_into("<I", dex, 64, 1)
    struct.pack_into("<I", dex, 68, type_ids_off)
    struct.pack_into("<I", dex, 96, 1)
    struct.pack_into("<I", dex, 100, class_defs_off)
    struct.pack_into("<I", dex, string_ids_off, string_data_off)
    struct.pack_into("<I", dex, type_ids_off, 0)
    struct.pack_into("<I", dex, class_defs_off, 0)
    dex[string_data_off:] = string_data
    return bytes(dex)


def fake_apk(path: Path, package: str, label: str, scheme: str, descriptors: list[str], lab_icon: bool,
             include_provider: bool | None = None, include_lab_marker: bool | None = None,
             extra_resources: tuple[str, ...] = (), omit_resources: tuple[str, ...] = (),
             resource_encoding: str = "utf-8") -> None:
    include_provider = lab_icon if include_provider is None else include_provider
    include_lab_marker = lab_icon if include_lab_marker is None else include_lab_marker
    metadata = (
        '<meta-data android:name="top.zainzh.rearscreen.LAB_DIAGNOSTICS" android:value="true"/>'
        if include_lab_marker else ''
    )
    provider = (
        '<provider android:name="androidx.core.content.FileProvider" '
        'android:authorities="${applicationId}.labbundles" android:exported="false"/>'
        if include_provider else ''
    )
    manifest = f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}">
      <application android:label="{label}" android:icon="{'@mipmap/ic_launcher_compat' if lab_icon else '@mipmap/ic_launcher'}">
        <activity android:name=".MainActivity"><intent-filter><data android:scheme="{scheme}"/></intent-filter></activity>
        {provider}
        {metadata}
      </application>
    </manifest>'''
    with zipfile.ZipFile(path, "w") as apk:
        apk.writestr("AndroidManifest.xml", manifest)
        for index, descriptor in enumerate(descriptors):
            apk.writestr(f"classes{'' if index == 0 else index + 1}.dex", fake_dex(descriptor))
        if lab_icon:
            resources = (
                "app_name_compatibility Yingqiao Lab 映桥 联调版 映橋 聯調版 "
                "lab_disclaimer_title lab_disclaimer_body lab_updates_disabled_summary "
                "lab_probe_preview_privacy lab_bundle_image_preview_unavailable "
                "ic_launcher_compat"
            )
        else:
            resources = "app_name Yingqiao"
        resources = " ".join(resource for resource in resources.split() if resource not in omit_resources)
        resources += " " + " ".join(extra_resources)
        apk.writestr("resources.arsc", resources.encode(resource_encoding))


class DexDescriptorTests(unittest.TestCase):
    def test_reads_class_descriptors_from_dex_class_defs(self):
        dex = fake_dex("Ltop/zainzh/rearscreen/lab/LabDiagnosticsEntry;")
        self.assertEqual({"Ltop/zainzh/rearscreen/lab/LabDiagnosticsEntry;"}, gate.dex_class_descriptors(dex))


class ApkContractTests(unittest.TestCase):
    def test_accepts_isolated_release_and_compatibility_apks(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            release, compat = root / "release.apk", root / "compat.apk"
            fake_apk(release, "top.zainzh.rearscreen", "Yingqiao", "mrss",
                     ["Ltop/zainzh/rearscreen/MainActivity;"], False)
            fake_apk(compat, "top.zainzh.rearscreen.compat", "Yingqiao Lab", "mrss-compat",
                     ["Ltop/zainzh/rearscreen/lab/LabDiagnosticsEntry;"], True)
            gate.check_apks(release, compat, use_sdk_tools=False)

    def test_requires_preview_copy_in_compatibility_resources(self):
        for marker in ("lab_probe_preview_privacy", "lab_bundle_image_preview_unavailable"):
            with self.subTest(marker=marker), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                release, compat = root / "release.apk", root / "compat.apk"
                fake_apk(release, "top.zainzh.rearscreen", "Yingqiao", "mrss",
                         ["Ltop/zainzh/rearscreen/MainActivity;"], False)
                fake_apk(compat, "top.zainzh.rearscreen.compat", "Yingqiao Lab", "mrss-compat",
                         ["Ltop/zainzh/rearscreen/lab/LabDiagnosticsEntry;"], True,
                         omit_resources=(marker,))
                with self.assertRaisesRegex(AssertionError, "compatibility APK is missing lab resources"):
                    gate.check_apks(release, compat, use_sdk_tools=False)

    def test_rejects_preview_copy_left_in_release_in_both_encodings(self):
        for marker in ("lab_probe_preview_privacy", "lab_bundle_image_preview_unavailable"):
            for encoding in ("utf-8", "utf-16le"):
                with self.subTest(marker=marker, encoding=encoding), tempfile.TemporaryDirectory() as temporary:
                    root = Path(temporary)
                    release, compat = root / "release.apk", root / "compat.apk"
                    fake_apk(release, "top.zainzh.rearscreen", "Yingqiao", "mrss",
                             ["Ltop/zainzh/rearscreen/MainActivity;"], False,
                             extra_resources=(marker,), resource_encoding=encoding)
                    fake_apk(compat, "top.zainzh.rearscreen.compat", "Yingqiao Lab", "mrss-compat",
                             ["Ltop/zainzh/rearscreen/lab/LabDiagnosticsEntry;"], True)
                    with self.assertRaisesRegex(AssertionError, "release APK contains lab-only resources"):
                        gate.check_apks(release, compat, use_sdk_tools=False)

    def test_rejects_lab_class_left_in_release(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            release, compat = root / "release.apk", root / "compat.apk"
            fake_apk(release, "top.zainzh.rearscreen", "Yingqiao", "mrss",
                     ["Ltop/zainzh/rearscreen/lab/LabDiagnosticsFeature;"], False)
            fake_apk(compat, "top.zainzh.rearscreen.compat", "Yingqiao Lab", "mrss-compat",
                     ["Ltop/zainzh/rearscreen/lab/LabDiagnosticsEntry;"], True)
            with self.assertRaisesRegex(AssertionError, "release APK contains lab classes"):
                gate.check_apks(release, compat, use_sdk_tools=False)

    def test_rejects_wrong_lab_update_scheme(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            release, compat = root / "release.apk", root / "compat.apk"
            fake_apk(release, "top.zainzh.rearscreen", "Yingqiao", "mrss", [], False)
            fake_apk(compat, "top.zainzh.rearscreen.compat", "Yingqiao Lab", "mrss",
                     ["Ltop/zainzh/rearscreen/lab/LabDiagnosticsEntry;"], True)
            with self.assertRaisesRegex(AssertionError, "mrss-compat"):
                gate.check_apks(release, compat, use_sdk_tools=False)

    def test_rejects_lab_components_in_release_manifest(self):
        for include_marker, include_provider in ((True, False), (False, True)):
            with self.subTest(marker=include_marker, provider=include_provider):
                with tempfile.TemporaryDirectory() as temporary:
                    root = Path(temporary)
                    release, compat = root / "release.apk", root / "compat.apk"
                    fake_apk(release, "top.zainzh.rearscreen", "Yingqiao", "mrss", [], False,
                             include_provider=include_provider, include_lab_marker=include_marker)
                    fake_apk(compat, "top.zainzh.rearscreen.compat", "Yingqiao Lab", "mrss-compat",
                             ["Ltop/zainzh/rearscreen/lab/LabDiagnosticsEntry;"], True)
                    with self.assertRaisesRegex(AssertionError, "release Manifest"):
                        gate.check_apks(release, compat, use_sdk_tools=False)

    def test_requires_compatibility_provider_and_diagnostics_marker(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            release, compat = root / "release.apk", root / "compat.apk"
            fake_apk(release, "top.zainzh.rearscreen", "Yingqiao", "mrss", [], False)
            fake_apk(compat, "top.zainzh.rearscreen.compat", "Yingqiao Lab", "mrss-compat",
                     ["Ltop/zainzh/rearscreen/lab/LabDiagnosticsEntry;"], True,
                     include_provider=False)
            with self.assertRaisesRegex(AssertionError, "FileProvider"):
                gate.check_apks(release, compat, use_sdk_tools=False)

            fake_apk(compat, "top.zainzh.rearscreen.compat", "Yingqiao Lab", "mrss-compat",
                     ["Ltop/zainzh/rearscreen/lab/LabDiagnosticsEntry;"], True,
                     include_lab_marker=False)
            with self.assertRaisesRegex(AssertionError, "LAB_DIAGNOSTICS"):
                gate.check_apks(release, compat, use_sdk_tools=False)


if __name__ == "__main__":
    unittest.main()
