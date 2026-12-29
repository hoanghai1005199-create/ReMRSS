#!/usr/bin/env python3
"""Build the zero-install Windows L3 ADB collector from official platform-tools."""

import argparse
import os
import shutil
import sys
import tempfile
import zipfile
from pathlib import Path


ROOT = Path(__file__).resolve().parent
WINDOWS_DIR = ROOT / "adb_collector" / "windows"
REQUIRED_PLATFORM_TOOLS = (
    "adb.exe",
    "AdbWinApi.dll",
    "AdbWinUsbApi.dll",
    "NOTICE.txt",
)
REQUIRED_COLLECTOR_FILES = (
    "Start-ReMRSS-Collector.bat",
    "remrss-adb-collect.ps1",
    "README.txt",
)


def parse_args(argv=None):
    parser = argparse.ArgumentParser(
        description="将官方 platform-tools 与 ReMRSS ADB 采集脚本打包为免安装 Windows ZIP。"
    )
    parser.add_argument(
        "--platform-tools",
        required=True,
        type=Path,
        help="本地官方精简 platform-tools 目录",
    )
    parser.add_argument("--output", required=True, type=Path, help="生成的便携 ZIP 路径")
    return parser.parse_args(argv)


def validate_inputs(platform_tools):
    if not platform_tools.is_dir():
        raise ValueError(f"platform-tools 目录不存在：{platform_tools}")
    missing = [name for name in REQUIRED_PLATFORM_TOOLS if not (platform_tools / name).is_file()]
    if missing:
        raise ValueError("platform-tools 缺少必需文件：" + ", ".join(missing))
    for name in REQUIRED_COLLECTOR_FILES:
        if not (WINDOWS_DIR / name).is_file():
            raise ValueError(f"采集器文件缺失：{WINDOWS_DIR / name}")
    if not (WINDOWS_DIR / "remrss-adb-collect.ps1").read_bytes().startswith(b"\xef\xbb\xbf"):
        raise ValueError("PowerShell 脚本必须使用 UTF-8 BOM，以兼容 Windows PowerShell 5.1。")
    try:
        (WINDOWS_DIR / "Start-ReMRSS-Collector.bat").read_text(encoding="ascii")
    except UnicodeDecodeError as error:
        raise ValueError("批处理启动器必须保持 ASCII 编码，避免修改调用方控制台代码页。") from error


def package(platform_tools, output):
    platform_tools = platform_tools.resolve()
    output = output.resolve()
    validate_inputs(platform_tools)
    output.parent.mkdir(parents=True, exist_ok=True)

    with tempfile.TemporaryDirectory(prefix="remrss-adb-portable-") as temporary:
        staging = Path(temporary)
        for name in REQUIRED_COLLECTOR_FILES:
            shutil.copy2(WINDOWS_DIR / name, staging / name)
        shutil.copytree(platform_tools, staging / "platform-tools")

        expected = set(REQUIRED_COLLECTOR_FILES)
        expected.update(
            "platform-tools/" + path.relative_to(staging / "platform-tools").as_posix()
            for path in (staging / "platform-tools").rglob("*")
            if path.is_file()
        )
        with tempfile.NamedTemporaryFile(
            prefix=f".{output.name}.", suffix=".tmp", dir=output.parent, delete=False
        ) as temporary_archive:
            temporary_archive_path = Path(temporary_archive.name)
        try:
            with zipfile.ZipFile(temporary_archive_path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
                for path in sorted(staging.rglob("*")):
                    if path.is_file():
                        archive.write(path, path.relative_to(staging).as_posix())

            with zipfile.ZipFile(temporary_archive_path, "r") as archive:
                actual = {name for name in archive.namelist() if not name.endswith("/")}
            missing_from_archive = sorted(expected - actual)
            unexpected = sorted(actual - expected)
            if missing_from_archive or unexpected:
                details = []
                if missing_from_archive:
                    details.append("缺失：" + ", ".join(missing_from_archive))
                if unexpected:
                    details.append("多余：" + ", ".join(unexpected))
                raise RuntimeError("便携 ZIP 清单校验失败；" + "；".join(details))
            os.replace(temporary_archive_path, output)
        finally:
            temporary_archive_path.unlink(missing_ok=True)

    return output


def main(argv=None):
    args = parse_args(argv)
    try:
        output = package(args.platform_tools, args.output)
    except (OSError, ValueError, RuntimeError, zipfile.BadZipFile) as error:
        print(f"打包失败：{error}", file=sys.stderr)
        return 1
    print(f"Windows 免安装便携包：{output}")
    print("已校验文件：Start-ReMRSS-Collector.bat、PowerShell 向导及完整 platform-tools 清单。")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
