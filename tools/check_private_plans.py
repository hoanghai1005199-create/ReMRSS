#!/usr/bin/env python3
"""Reject local planning and development records in the Git index."""

from pathlib import PurePosixPath
import subprocess
import sys


def is_private_path(path):
    parts = [part.casefold() for part in PurePosixPath(path).parts]
    filename = parts[-1] if parts else ""
    raw_bundle = (
        filename.endswith(".remrss-lab.zip")
        or filename.endswith(".zip") and filename.startswith("remrss-lab-")
        or filename.endswith(".zip") and filename.startswith("remrss-adb-")
    )
    raw_bundle_directory = any(
        part == "lab-bundles-raw" or parts[index:index + 2] == [".local", "lab-bundles"]
        for index, part in enumerate(parts)
    )
    return (
        any(part in {".planning", "dev-docs"} for part in parts)
        or parts[-1] in {"task_plan.md", "findings.md", "progress.md"}
        or raw_bundle
        or raw_bundle_directory
    )


def main():
    result = subprocess.run(["git", "ls-files", "--cached", "-z"], capture_output=True)
    if result.returncode:
        sys.stderr.write(result.stderr.decode(errors="replace"))
        return result.returncode
    blocked = [
        raw.decode(errors="surrogateescape")
        for raw in result.stdout.split(b"\0")
        if raw and is_private_path(raw.decode(errors="surrogateescape"))
    ]
    if blocked:
        print("提交已阻止：暂存区包含仅供本地使用的开发记录或原始联调采样包。", file=sys.stderr)
        for path in blocked:
            print(f"  {path!r}", file=sys.stderr)
        print("请将开发文档放在 dev-docs/、任务规划放在 .planning/，并取消这些文件的 Git 跟踪。", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
