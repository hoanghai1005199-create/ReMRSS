#!/usr/bin/env python3
"""验证 ReMRSS 联调采样包归档。"""

import argparse
import json
import sys

from lab_bundle.validator import validate_bundle


def main(argv=None):
    parser = argparse.ArgumentParser(description="验证联调采样包 ZIP 的 manifest、文件清单与隐私红线")
    parser.add_argument("bundle", help="联调采样包 .zip 路径")
    parser.add_argument("--json", action="store_true", help="以 JSON 数组输出违规详情")
    args = parser.parse_args(argv)

    errors = validate_bundle(args.bundle)
    if args.json:
        print(json.dumps(errors, ensure_ascii=False, indent=2))
    elif errors:
        for error in errors:
            print("ERROR: " + error, file=sys.stderr)
    else:
        print("联调采样包校验通过")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
