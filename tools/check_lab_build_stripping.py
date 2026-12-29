#!/usr/bin/env python3
"""Verify that the public release APK contains no compatibility-lab code or resources."""

import argparse
import os
from pathlib import Path
import re
import struct
import subprocess
import zipfile
import xml.etree.ElementTree as ET


LAB_PREFIX = "Ltop/zainzh/rearscreen/lab/"
LAB_RESOURCE_MARKERS = (
    b"lab_disclaimer_title",
    b"lab_disclaimer_body",
    b"lab_updates_disabled_summary",
    b"lab_probe_preview_privacy",
    b"lab_bundle_image_preview_unavailable",
    b"ic_launcher_compat",
    "Yingqiao Lab".encode(),
    "映桥 联调版".encode(),
    "映橋 聯調版".encode(),
)


def dex_class_descriptors(dex: bytes) -> set[str]:
    """Read class descriptors using DEX string/type/class definition tables."""
    if len(dex) < 112 or not dex.startswith(b"dex\n"):
        raise ValueError("Invalid DEX header")

    string_count, string_offset = struct.unpack_from("<II", dex, 56)
    type_count, type_offset = struct.unpack_from("<II", dex, 64)
    class_count, class_offset = struct.unpack_from("<II", dex, 96)
    if string_offset + string_count * 4 > len(dex):
        raise ValueError("DEX string table is out of bounds")
    if type_offset + type_count * 4 > len(dex):
        raise ValueError("DEX type table is out of bounds")
    if class_offset + class_count * 32 > len(dex):
        raise ValueError("DEX class table is out of bounds")

    strings: list[str] = []
    for index in range(string_count):
        data_offset = struct.unpack_from("<I", dex, string_offset + index * 4)[0]
        if data_offset >= len(dex):
            raise ValueError("DEX string data is out of bounds")
        cursor = data_offset
        while dex[cursor] & 0x80:
            cursor += 1
            if cursor >= len(dex):
                raise ValueError("Truncated DEX string length")
        cursor += 1
        end = dex.find(b"\0", cursor)
        if end < 0:
            raise ValueError("Unterminated DEX string")
        strings.append(dex[cursor:end].decode("utf-8", errors="replace"))

    types = [struct.unpack_from("<I", dex, type_offset + index * 4)[0] for index in range(type_count)]
    descriptors: set[str] = set()
    for index in range(class_count):
        class_index = struct.unpack_from("<I", dex, class_offset + index * 32)[0]
        if class_index >= len(types) or types[class_index] >= len(strings):
            raise ValueError("Invalid DEX class descriptor index")
        descriptors.add(strings[types[class_index]])
    return descriptors


def _find_aapt2() -> Path | None:
    sdk = Path(os.environ.get("ANDROID_HOME", Path(__file__).resolve().parents[1] / ".local/android-sdk"))
    build_tools = sdk / "build-tools"
    if not build_tools.is_dir():
        return None

    def version(path: Path) -> tuple[int, ...]:
        return tuple(int(part) for part in re.findall(r"\d+", path.name))

    candidates = sorted(build_tools.glob("*/aapt2"), key=lambda path: version(path.parent), reverse=True)
    return candidates[0] if candidates else None


def _run_aapt2(aapt2: Path, apk: Path, *args: str) -> str:
    result = subprocess.run([str(aapt2), "dump", *args, str(apk)], text=True,
                            capture_output=True, check=False)
    if result.returncode:
        raise RuntimeError(f"aapt2 dump {' '.join(args)} failed: {result.stderr.strip()}")
    return result.stdout


def _read_manifest(apk: Path, aapt2: Path | None) -> tuple[str, str, set[str], str]:
    with zipfile.ZipFile(apk) as archive:
        raw = archive.read("AndroidManifest.xml")

    if raw.lstrip().startswith(b"<"):
        root = ET.fromstring(raw)
        android = "{http://schemas.android.com/apk/res/android}"
        package = root.attrib.get("package", "")
        app = root.find("application")
        label = app.attrib.get(android + "label", "") if app is not None else ""
        values = [node.attrib.get(android + "scheme", "") for node in root.iter()]
        manifest_text = raw.decode("utf-8", errors="replace")
        return package, label, {value for value in values if value}, manifest_text

    if aapt2 is None:
        raise RuntimeError("Binary AndroidManifest.xml requires Android SDK build-tools aapt2")
    tree = _run_aapt2(aapt2, apk, "xmltree", "--file", "AndroidManifest.xml")
    badging = _run_aapt2(aapt2, apk, "badging")
    package_match = re.search(r"package: name='([^']+)'", badging)
    label_match = re.search(r"application-label:'([^']*)'", badging)
    if not package_match:
        package_match = re.search(r'\bpackage="([^"]+)"', tree)
    package = package_match.group(1) if package_match else ""
    label = label_match.group(1) if label_match else ""
    schemes = set(re.findall(r'(?:android:scheme(?:\([^)]*\))?\s*=\s*)"([^"]+)"', tree))
    return package, label, schemes, tree


def _apk_dex_descriptors(archive: zipfile.ZipFile) -> set[str]:
    dex_names = sorted((name for name in archive.namelist() if re.fullmatch(r"classes(?:\d+)?\.dex", name)),
                       key=lambda name: 1 if name == "classes.dex" else int(re.search(r"\d+", name).group()))
    if not dex_names:
        raise AssertionError("APK contains no DEX files")
    return set().union(*(dex_class_descriptors(archive.read(name)) for name in dex_names))


def _resource_table(apk: zipfile.ZipFile) -> bytes:
    try:
        return apk.read("resources.arsc")
    except KeyError as error:
        raise AssertionError("APK has no compiled resource table") from error


def _contains_resource_text(resource_table: bytes, text: str) -> bool:
    return text.encode("utf-8") in resource_table or text.encode("utf-16le") in resource_table


def check_apks(release_apk: Path, compat_apk: Path, use_sdk_tools: bool = True) -> None:
    release_apk, compat_apk = Path(release_apk), Path(compat_apk)
    aapt2 = _find_aapt2() if use_sdk_tools else None
    release_package, release_label, _, release_manifest = _read_manifest(release_apk, aapt2)
    compat_package, compat_label, compat_schemes, compat_manifest = _read_manifest(compat_apk, aapt2)

    if release_package != "top.zainzh.rearscreen":
        raise AssertionError(f"release applicationId is {release_package!r}, expected top.zainzh.rearscreen")
    if compat_package != "top.zainzh.rearscreen.compat":
        raise AssertionError(f"compatibility applicationId is {compat_package!r}, expected top.zainzh.rearscreen.compat")
    release_manifest_lower = release_manifest.lower()
    if ("top.zainzh.rearscreen.lab_diagnostics" in release_manifest_lower
            or ".labbundles" in release_manifest_lower
            or "rearscreen.lab" in release_manifest_lower):
        raise AssertionError("release Manifest contains a lab-only component or marker")
    if "mrss-compat" not in compat_schemes:
        raise AssertionError("compatibility Manifest does not declare the mrss-compat URI scheme")
    if "top.zainzh.rearscreen.lab_diagnostics" not in compat_manifest.lower():
        raise AssertionError("compatibility Manifest does not declare the LAB_DIAGNOSTICS marker")
    compat_manifest_lower = compat_manifest.lower()
    if "androidx.core.content.fileprovider" not in compat_manifest_lower or ".labbundles" not in compat_manifest_lower:
        raise AssertionError("compatibility Manifest does not declare the lab FileProvider")
    if "lab" not in compat_label.lower():
        raise AssertionError(f"compatibility app label is not visibly marked as lab: {compat_label!r}")

    with zipfile.ZipFile(release_apk) as release, zipfile.ZipFile(compat_apk) as compat:
        release_classes = _apk_dex_descriptors(release)
        compat_classes = _apk_dex_descriptors(compat)
        if any(descriptor.startswith(LAB_PREFIX) for descriptor in release_classes):
            raise AssertionError("release APK contains lab classes")
        if not any(descriptor.startswith(LAB_PREFIX) for descriptor in compat_classes):
            raise AssertionError("compatibility APK is missing its lab entry class")

        release_resources = _resource_table(release)
        leftovers = [marker.decode() for marker in LAB_RESOURCE_MARKERS
                     if _contains_resource_text(release_resources, marker.decode())]
        if leftovers:
            raise AssertionError("release APK contains lab-only resources: " + ", ".join(leftovers))
        compat_resources = _resource_table(compat)
        required = ("app_name_compatibility", "lab_disclaimer_title", "lab_disclaimer_body",
                    "lab_updates_disabled_summary", "lab_probe_preview_privacy",
                    "lab_bundle_image_preview_unavailable", "Yingqiao Lab", "映桥 联调版",
                    "映橋 聯調版", "ic_launcher_compat")
        missing = [marker for marker in required if not _contains_resource_text(compat_resources, marker)]
        if missing:
            raise AssertionError("compatibility APK is missing lab resources: " + ", ".join(missing))

    print(f"Lab build stripping OK: release={release_package} ({release_label}); "
          f"compatibility={compat_package} ({compat_label}); release lab classes/resources=0")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--release-apk", required=True, type=Path)
    parser.add_argument("--compat-apk", required=True, type=Path)
    args = parser.parse_args()
    check_apks(args.release_apk, args.compat_apk)


if __name__ == "__main__":
    main()
