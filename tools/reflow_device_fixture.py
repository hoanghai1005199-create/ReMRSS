#!/usr/bin/env python3
"""Validate and reduce a local L2/L3 lab archive to a repository-safe device fixture."""
import argparse
import json
import re
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
from lab_bundle.redaction import scan_sensitive_text  # noqa: E402
from lab_bundle.validator import validate_bundle  # noqa: E402

_TIMESTAMP = re.compile(r"\b\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:?\d{2})?\b")
_PATH = re.compile(r"(?<![\w.])/(?:[^/\s\"']+/)+[^/\s\"']*")
_FORBIDDEN_FIELD = re.compile(r'(?i)"(?:fingerprintHash|serial(?:Number)?|imei|meid|macAddress|timestamp|startedAtUtc|endedAtUtc|logcat)"\s*:')
_ALLOWED_DISPLAY_FLAGS = {
    "FLAG_DEFAULT", "FLAG_SECURE", "FLAG_PRESENTATION", "FLAG_PRIVATE", "FLAG_TRUSTED",
    "FLAG_OWN_CONTENT_ONLY", "FLAG_AUTO_MIRROR", "FLAG_CAN_SHOW_WITH_INSECURE_KEYGUARD",
    "FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS", "FLAG_SUPPORTS_PROTECTED_BUFFERS",
    "FLAG_DESTROY_CONTENT_ON_REMOVAL",
}
_DISPLAY_TYPES = {"UNKNOWN", "INTERNAL", "EXTERNAL", "VIRTUAL", "BUILT_IN", "HDMI", "WIFI", "OVERLAY"}


def _display_type(value):
    if isinstance(value, int) and not isinstance(value, bool) and 0 <= value <= 7:
        return value
    if isinstance(value, str):
        normalized = value.upper().replace("BUILT-IN", "BUILT_IN")
        if normalized in _DISPLAY_TYPES:
            return normalized
    return "UNKNOWN"


def _json(archive, names):
    for name in names:
        try:
            return json.loads(archive.read(name).decode("utf-8"))
        except KeyError:
            continue
        except (UnicodeDecodeError, json.JSONDecodeError) as error:
            raise ValueError(f"invalid structured snapshot {name}: {error}") from error
    return {}


def _text(archive, names):
    for name in names:
        try:
            return archive.read(name).decode("utf-8", errors="replace")
        except KeyError:
            continue
    return ""


def _number(obj, *keys):
    for key in keys:
        value = obj.get(key) if isinstance(obj, dict) else None
        if isinstance(value, (int, float)) and not isinstance(value, bool):
            return int(value)
    return 0


def _optional_number(obj, *keys):
    if not isinstance(obj, dict):
        return None
    for key in keys:
        value = obj.get(key)
        if isinstance(value, (int, float)) and not isinstance(value, bool):
            return int(value)
    return None


def _json_object(value):
    if isinstance(value, dict):
        return value
    if isinstance(value, str):
        try:
            parsed = json.loads(value)
        except json.JSONDecodeError:
            return {}
        return parsed if isinstance(parsed, dict) else {}
    return {}


def _quoted_display_name_and_structure(block):
    marker = re.search(r"(?:DisplayInfo|DisplayDeviceInfo)\s*\{\s*", block)
    if not marker:
        return None, block
    start = marker.end()
    if start >= len(block) or block[start] not in ("\"", "'"):
        return None, block
    quote = block[start]
    escaped = False
    for end in range(start + 1, len(block)):
        character = block[end]
        if escaped:
            escaped = False
        elif character == "\\":
            escaped = True
        elif character == quote:
            name = block[start + 1:end]
            return name, block[:start] + " " + block[end + 1:]
    return None, block[:start]


def _display_lines(text):
    displays = []
    compact = re.compile(r"Display\s+(\d+):(?!\s*(?:DisplayInfo|DisplayDeviceInfo)\b).*?type=(\w+).*?name=([^,]+),\s*(\d+)\s*x\s*(\d+),\s*density\s*(\d+)", re.I)
    for match in compact.finditer(text):
        kind = _display_type(match.group(2))
        displays.append({"displayId": int(match.group(1)), "width": int(match.group(4)),
                         "height": int(match.group(5)), "densityDpi": int(match.group(6)),
                         "type": kind, "flags": [], "isInternal": kind in (1, "INTERNAL", "BUILT_IN"),
                         "name": _safe_name(match.group(3))})
    if displays:
        return displays

    # Android dumpsys versions vary in labels; pair each Display block with its
    # DisplayDeviceInfo name and base logical dimensions instead of retaining raw text.
    blocks = re.split(r"(?m)(?=^\s*Display\s+\d+\s*[:{])", text)
    for block in blocks:
        display_name, structure = _quoted_display_name_and_structure(block)
        display_id = re.search(r"(?m)^\s*Display\s+(\d+)\b", structure)
        real_dimensions = re.search(r"\breal[=: ]+(\d+)\s*x\s*(\d+)", structure, re.I)
        dimensions = real_dimensions
        if dimensions is None and not re.search(r"\breal\b", structure, re.I):
            dimensions = re.search(r"(\d+)\s*x\s*(\d+)", structure)
        density = re.search(r"(?:density|logicalDensityDpi)[= :]+(\d+)", structure, re.I)
        if display_name is None:
            name = re.search(r"name[=: ]+[\"']?([^,\n\"']+)", structure, re.I)
            display_name = name.group(1) if name else ""
        type_match = re.search(r"type[=: ]+(INTERNAL|EXTERNAL|VIRTUAL|BUILT_IN|BUILT-IN)", structure, re.I)
        if not (display_id and dimensions):
            continue
        kind = _display_type(type_match.group(1)) if type_match else "UNKNOWN"
        displays.append({"displayId": int(display_id.group(1)), "width": int(dimensions.group(1)),
                         "height": int(dimensions.group(2)), "densityDpi": int(density.group(1)) if density else 0,
                         "type": kind, "flags": [], "isInternal": kind in (1, "INTERNAL", "BUILT_IN"),
                         "name": _safe_name(display_name)})
    return displays


def _associated_display(input_text, device_name):
    if not device_name:
        return None
    associated_ids = set()
    blocks = re.split(r"(?m)(?=^\s*Device\s+\d+:)", input_text)
    for block in blocks:
        header = re.search(r"(?m)^\s*Device\s+\d+:\s*(.+)$", block)
        if not header or _safe_name(header.group(1)) != device_name:
            continue
        viewport = re.search(r"Viewport\s+\w+:\s*displayId=(\d+)", block)
        if viewport:
            associated_ids.add(int(viewport.group(1)))
    return next(iter(associated_ids)) if len(associated_ids) == 1 else None


def _safe_name(value):
    value = re.sub(r"(?i)(?:/[^\s]+|(?:user|account|serial|fingerprint)[=:][^\s,]+)", "", value)
    value = re.sub(r"\b\d{4,}\b", "", value)
    return re.sub(r"\s+", " ", value).strip(" ,\"'")[:80]


def _extract(archive_path):
    with zipfile.ZipFile(archive_path) as archive:
        manifest = json.loads(archive.read("manifest.json"))
        tier = manifest["captureSource"]
        after_state = _json(archive, ["snapshots/after_state.json"])
        before_state = _json(archive, ["snapshots/before_state.json"])
        session_state = after_state or before_state
        props = _json(archive, ["snapshots/compatibility_raw.json", "snapshots/device-properties.json"])
        if not props:
            props = _json_object(session_state.get("compatibilityDiagnostics"))
        device = manifest["device"]
        profile = {key: device.get(key, props.get(key, "")) for key in
                   ("manufacturer", "brand", "model", "device", "sdkInt", "release", "miuiVersion")}
        for key in ("manufacturer", "brand", "model", "device", "release", "miuiVersion"):
            if isinstance(profile[key], str):
                profile[key] = _safe_name(profile[key])
        if not isinstance(profile["sdkInt"], int) or isinstance(profile["sdkInt"], bool):
            profile["sdkInt"] = 0
        for prop, key in (("ro.product.manufacturer", "manufacturer"), ("ro.product.brand", "brand"),
                          ("ro.product.model", "model"), ("ro.product.device", "device"),
                          ("ro.build.version.sdk", "sdkInt"), ("ro.build.version.release", "release"),
                          ("ro.miui.ui.version.name", "miuiVersion")):
            text = _text(archive, ["snapshots/device-properties.txt"])
            match = re.search(rf"(?m)^{re.escape(prop)}=(.*)$", text)
            if match:
                value = match.group(1).strip()
                profile[key] = int(value) if key == "sdkInt" and value.isdigit() else _safe_name(value)
        rear = _json(archive, ["snapshots/rear_display_state.json"])
        if not rear:
            rear = _json_object(session_state.get("rearDisplayState"))
        compat = props if isinstance(props, dict) else {}
        rear_state = rear.get("rearDisplayState", rear) if isinstance(rear, dict) else None
        if isinstance(rear_state, str):
            try:
                rear_state = json.loads(rear_state)
            except json.JSONDecodeError:
                rear_state = {}
        if not isinstance(rear_state, dict):
            rear_state = {}
        candidates = compat.get("displays", []) if isinstance(compat, dict) else []
        if not candidates:
            candidates = rear_state.get("displays", [])
        displays = []
        raw_display_names = {}
        for item in candidates:
            if not isinstance(item, dict):
                continue
            display_id = next((item[key] for key in ("displayId", "id")
                               if isinstance(item.get(key), int) and not isinstance(item.get(key), bool)
                               and item[key] >= 0), None)
            if display_id is None:
                continue
            raw_name = str(item.get("name", ""))
            raw_display_names[display_id] = raw_name
            display_type = _display_type(item.get("type", "UNKNOWN"))
            raw_flags = item.get("flags", [])
            flags = sorted({flag for flag in raw_flags
                            if isinstance(flag, str) and flag in _ALLOWED_DISPLAY_FLAGS}) if isinstance(raw_flags, list) else []
            displays.append({
                "displayId": display_id,
                "width": max(0, _number(item, "width", "logicalWidth")),
                "height": max(0, _number(item, "height", "logicalHeight")),
                "densityDpi": max(0, _number(item, "densityDpi", "density")),
                "type": display_type,
                "flags": flags,
                "isInternal": item.get("isInternal") is True or display_type in (1, "INTERNAL", "BUILT_IN"),
            })
        display_text = _text(archive, [
            "snapshots/dumpsys_after_display.txt", "snapshots/after-display.txt",
            "snapshots/after_display.txt", "snapshots/dumpsys_before_display.txt",
            "snapshots/before-display.txt", "snapshots/before_display.txt",
            "snapshots/dumpsys_display.txt", "snapshots/probe-display.txt",
        ])
        if not displays:
            displays = _display_lines(display_text)
            raw_display_names = {item["displayId"]: item["name"] for item in displays}
        geometry_obj = _json(archive, ["snapshots/camera_cutout_geometry.json"])
        if not geometry_obj:
            viewport_snapshot = _json_object(session_state.get("rearCastViewport"))
            if viewport_snapshot:
                geometry_obj = {"rearCastViewport": viewport_snapshot}
        viewport = geometry_obj.get("rearCastViewport", {}) if isinstance(geometry_obj, dict) else {}
        if not isinstance(viewport, dict):
            viewport = {}
        viewport_bounds = geometry_obj.get("viewportBounds") if isinstance(geometry_obj, dict) else None
        if not isinstance(viewport_bounds, dict):
            viewport_bounds = viewport.get("viewportBounds")
        if not isinstance(viewport_bounds, dict) and all(key in viewport for key in ("left", "top", "right", "bottom")):
            viewport_bounds = viewport
        if not isinstance(viewport_bounds, dict):
            viewport_bounds = {}
        width = _number(geometry_obj, "physicalWidth", "widthPx", "width") or _number(viewport, "physicalWidth", "widthPx", "width") or _number(rear_state, "width", "widthPx")
        height = _number(geometry_obj, "physicalHeight", "heightPx", "height") or _number(viewport, "physicalHeight", "heightPx", "height") or _number(rear_state, "height", "heightPx")
        if not width or not height:
            for item in displays:
                if (_number(rear, "rearDisplayId", "displayId") > 0 and item["displayId"] == _number(rear, "rearDisplayId", "displayId")) or item["isInternal"] and item["displayId"] > 0:
                    width, height = item["width"], item["height"]
                    break
        bounds = geometry_obj.get("cutoutBounds", [])
        safe_top = _optional_number(geometry_obj, "safeTopPx", "safeTop")
        safe_bottom = _optional_number(geometry_obj, "safeBottomPx", "safeBottom")
        if safe_top is None:
            safe_top = _optional_number(viewport_bounds, "top") or 0
        if safe_bottom is None:
            viewport_bottom = _optional_number(viewport_bounds, "bottom")
            safe_bottom = max(0, height - viewport_bottom) if viewport_bottom is not None else 0
        geometry = {"widthPx": width, "heightPx": height,
                    "safeTopPx": safe_top,
                    "safeBottomPx": safe_bottom,
                    "cutoutBounds": bounds}
        getevent = _text(archive, ["snapshots/input_devices_getevent.txt", "snapshots/getevent_pl.txt", "snapshots/getevent.txt"])
        input_text = _text(archive, [
            "snapshots/dumpsys_after_input.txt", "snapshots/after-input.txt",
            "snapshots/after_input.txt", "snapshots/dumpsys_before_input.txt",
            "snapshots/before-input.txt", "snapshots/before_input.txt",
            "snapshots/dumpsys_input.txt", "snapshots/probe-input.txt",
        ])
        devices = []
        display_ids = {item["displayId"] for item in displays}
        for index, block in enumerate(part for part in re.split(r"(?=add device \d+:)", getevent) if "add device " in part):
            name = re.search(r'name:\s*["\']?([^\n"\']+)', block)
            x = re.search(r"ABS_MT_POSITION_X.*?max\s+(\d+)", block)
            y = re.search(r"ABS_MT_POSITION_Y.*?max\s+(\d+)", block)
            device_name = _safe_name(name.group(1) if name else "")
            is_touchscreen = (
                "INPUT_PROP_DIRECT" in block
                or (x is not None and y is not None)
            )
            associated_display_id = _associated_display(input_text, device_name)
            if associated_display_id not in display_ids:
                associated_display_id = None
            devices.append({
                "eventPath": f"event#{index}",
                "name": f"Touch_{index + 1}" if is_touchscreen else f"Input_{index + 1}",
                "absXMax": max(0, int(x.group(1)) if x else 0),
                "absYMax": max(0, int(y.group(1)) if y else 0),
                "isTouchscreen": is_touchscreen,
                "associatedDisplayId": associated_display_id,
            })
        rear_id = _number(rear, "rearDisplayId", "displayId") or _number(rear_state, "selectedId")
        if rear_id <= 0 or rear_id not in display_ids:
            rear_id = next((item["displayId"] for item in displays if item["isInternal"] and
                            re.search(r"rear|sub.?screen|背屏|副屏", raw_display_names.get(item["displayId"], ""), re.I)), 0)
        if rear_id not in display_ids:
            rear_id = 0
        for item in displays:
            item["name"] = "Rear display" if item["displayId"] == rear_id and rear_id else f"Display {item['displayId']}"
        geometry["widthPx"] = geometry["widthPx"] if isinstance(geometry["widthPx"], int) and not isinstance(geometry["widthPx"], bool) and geometry["widthPx"] > 0 else 0
        geometry["heightPx"] = geometry["heightPx"] if isinstance(geometry["heightPx"], int) and not isinstance(geometry["heightPx"], bool) and geometry["heightPx"] > 0 else 0
        for key in ("safeTopPx", "safeBottomPx"):
            value = geometry[key]
            geometry[key] = value if isinstance(value, int) and not isinstance(value, bool) and 0 <= value <= geometry["heightPx"] else 0
        bounds = geometry["cutoutBounds"]
        valid_bounds = (
            isinstance(bounds, list)
            and len(bounds) == 4
            and all(isinstance(value, int) and not isinstance(value, bool) for value in bounds)
        )
        if valid_bounds:
            left, top, right, bottom = bounds
            valid_bounds = (
                0 <= left < right <= geometry["widthPx"]
                and 0 <= top < bottom <= geometry["heightPx"]
            )
        if not valid_bounds:
            geometry["cutoutBounds"] = []
        launchers = []
        excerpts = {"displayCount": len(displays), "inputDeviceCount": len(devices),
                    "rearDisplayId": rear_id or None}
        return {"fixtureSchemaVersion": 1, "sourceTier": tier, "deviceProfile": profile,
                "displays": displays, "geometry": geometry, "inputDevices": devices,
                "launchers": launchers, "sanitizedExcerpts": excerpts}


def _privacy_gate(sample):
    text = json.dumps(sample, ensure_ascii=False, sort_keys=True)
    findings = scan_sensitive_text(text)
    if _TIMESTAMP.search(text):
        findings.append("timestamp residue")
    if _FORBIDDEN_FIELD.search(text):
        findings.append("forbidden identity/log field")
    if _PATH.search(text):
        findings.append("absolute path residue")
    if re.search(r"(?i)\bserialno\b|\bimei\b|\bmeid\b|\btoken\b|\bclipboard\b|notification body", text):
        findings.append("forbidden sensitive marker")
    if findings:
        raise ValueError("fixture privacy gate rejected output: " + "; ".join(findings))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundle", type=Path)
    outputs = parser.add_mutually_exclusive_group(required=True)
    outputs.add_argument("--out", type=Path)
    outputs.add_argument("--out-dir", type=Path)
    args = parser.parse_args()
    errors = validate_bundle(args.bundle)
    if errors:
        parser.error("bundle contract validation failed: " + "; ".join(errors))
    try:
        sample = _extract(args.bundle)
        _privacy_gate(sample)
        if args.out_dir:
            model = str(sample["deviceProfile"].get("model") or "unknown")
            slug = re.sub(r"[^a-z0-9]+", "-", model.lower()).strip("-") or "unknown"
            output = args.out_dir / f"{slug}.json"
        else:
            output = args.out
        output.parent.mkdir(parents=True, exist_ok=True)
        output.write_text(json.dumps(sample, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    except (OSError, ValueError, zipfile.BadZipFile) as error:
        print(str(error), file=sys.stderr)
        return 1
    print(output)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
