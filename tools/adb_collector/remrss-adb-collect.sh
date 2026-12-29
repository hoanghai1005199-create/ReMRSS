#!/bin/sh
# ReMRSS L3 ADB 采集包：仅在本机采集、脱敏并打包，不会上传数据。

set -u
umask 77

FORMAL_PACKAGE=top.zainzh.rearscreen
LAB_PACKAGE_PREFIX=top.zainzh.rearscreen
MODE=
OUTPUT_DIR=
CONFIRM_ISOLATION=0
ADB=${ADB_BIN:-adb}
DEVICE_SERIAL=
DEVICE_LOST=0
WORK_DIR=
REDACTED_COUNTS_JSON='{}'
ISOLATED=0
ISOLATION_APPLIED=false
RESTORE_FAILED=0
RESTORED_AFTER_CAPTURE=null
WAS_ENABLED_BEFORE=null
ISOLATION_INSTALLED=false
ISOLATION_MODE=NONE
STARTED_EPOCH=0
STARTED_AT=
PAYLOAD_BYTES=0
PAYLOAD_BUDGET=4194304
TRUNCATED=false
DROPPED_ITEMS_JSON=

usage() {
    cat <<'EOF'
用法：remrss-adb-collect.sh [--mode probe|session|crash] [--output 目录] [--adb 路径] [--yes]
不指定 --mode 时显示交互菜单。--yes 仅用于明确同意录证期间临时停用正式版。
EOF
}

while [ "$#" -gt 0 ]; do
    case "$1" in
        --mode)
            [ "$#" -ge 2 ] || { usage >&2; exit 2; }
            MODE=$2
            shift 2
            ;;
        --output)
            [ "$#" -ge 2 ] || { usage >&2; exit 2; }
            OUTPUT_DIR=$2
            shift 2
            ;;
        --adb)
            [ "$#" -ge 2 ] || { usage >&2; exit 2; }
            ADB=$2
            shift 2
            ;;
        --yes)
            CONFIRM_ISOLATION=1
            shift
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            printf '未知参数：%s\n' "$1" >&2
            usage >&2
            exit 2
            ;;
    esac
done

if [ -z "$MODE" ]; then
    printf 'ReMRSS ADB 采集包\n  1) 一键机型测绘\n  2) 引导式单次录证\n  3) 启动崩溃与权限链路\n请选择 [1-3]: '
    IFS= read -r choice || exit 2
    case "$choice" in
        1) MODE=probe ;;
        2) MODE=session ;;
        3) MODE=crash ;;
        *) printf '无效选择。\n' >&2; exit 2 ;;
    esac
fi

case "$MODE" in
    probe) CAPTURE_MODE=DEVICE_PROBE ;;
    session) CAPTURE_MODE=SESSION_CAPTURE ;;
    crash) CAPTURE_MODE=CRASH_AND_PRIVILEGE ;;
    *) printf '不支持的模式：%s\n' "$MODE" >&2; exit 2 ;;
esac

command -v "$ADB" >/dev/null 2>&1 || {
    printf '找不到 adb；请安装 ADB 或使用 ADB_BIN / --adb 指定。\n' >&2
    exit 2
}

# Resolve exactly one ready device before creating a bundle or changing app state.
device_list=$("$ADB" devices 2>/dev/null) || {
    printf '无法读取 ADB 设备列表；请检查 USB 调试连接后重试。\n' >&2
    exit 2
}
DEVICE_SERIAL=$(printf '%s\n' "$device_list" | awk 'NR > 1 && $2 == "device" { count++; serial = $1 } END { if (count == 1) print serial; else exit 1 }') || {
    printf '需要恰好连接一台已就绪的 Android 设备；请断开多余设备或先完成手机授权后重试。\n' >&2
    exit 2
}
adb_call() {
    "$ADB" -s "$DEVICE_SERIAL" "$@"
}
check_pinned_device() {
    state=$(adb_call get-state 2>/dev/null) || state=
    if [ "$state" != device ]; then
        DEVICE_LOST=1
        printf '连接的原设备已不可用。请重新连接原手机并允许 USB 调试；不要连接其他手机代替。若正式版未恢复，请在原手机“设置 → 应用”中重新启用 ReMRSS。\n' >&2
        return 1
    fi
}

if [ -z "$OUTPUT_DIR" ]; then
    OUTPUT_DIR=$PWD
fi
mkdir -p "$OUTPUT_DIR" || exit 2
OUTPUT_DIR=$(cd "$OUTPUT_DIR" && pwd -P)
STAMP=$(date -u '+%Y%m%dT%H%M%SZ')
WORK_DIR=$OUTPUT_DIR/remrss-adb-$STAMP-$$
mkdir "$WORK_DIR" || { printf '采集工作目录已存在或无法创建；未更改现有文件。\n' >&2; exit 2; }
mkdir "$WORK_DIR/snapshots" "$WORK_DIR/logs" "$WORK_DIR/diagnostics" "$WORK_DIR/attachments" || exit 2
GAPS_FILE=$WORK_DIR/.known-gaps.json
FILES_FILE=$WORK_DIR/.files.json
TOUCH_MAP=$WORK_DIR/.touch-name-map
FILES_LIST=$WORK_DIR/.archive-files
: > "$GAPS_FILE"
: > "$FILES_FILE"
: > "$TOUCH_MAP"
: > "$FILES_LIST"

json_escape() {
    printf '%s' "$1" | awk 'BEGIN { ORS="" } { gsub(/\\/, "\\\\"); gsub(/"/, "\\\""); gsub(/\r/, "\\r"); gsub(/\t/, "\\t"); printf "%s\\n", $0 }' | sed 's/\\n$//'
}

add_gap() {
    probe=$(json_escape "$1")
    if grep -Fq "\"probe\":\"$probe\"" "$GAPS_FILE" 2>/dev/null; then
        return
    fi
    reason=$(json_escape "$2")
    detail=$(json_escape "$3")
    if [ -s "$GAPS_FILE" ]; then printf ',\n' >> "$GAPS_FILE"; fi
    printf '{"probe":"%s","reason":"%s","detail":"%s"}' "$probe" "$reason" "$detail" >> "$GAPS_FILE"
}

redact_file() {
    input=$1
    output=$2
    # 整行丢弃通知正文与剪贴板内容；其余隐私字段只替换值，保留结构标签。
    awk -v touch_map="$TOUCH_MAP" '
        function safe_touch_name(raw_name, key, token) {
            gsub(/^[[:space:]]+|[[:space:]]+$/, "", raw_name)
            if (raw_name ~ /^Touch_[0-9]+$/) return raw_name
            if (raw_name in touch_names) return touch_names[raw_name]
            token = "Touch_" ++touch_count
            touch_names[raw_name] = token
            printf "%s\t%s\n", raw_name, token >> touch_map
            close(touch_map)
            return token
        }
        BEGIN {
            while ((getline mapping_line < touch_map) > 0) {
                split(mapping_line, mapping_parts, "\t")
                if (mapping_parts[1] != "") {
                    touch_names[mapping_parts[1]] = mapping_parts[2]
                    touch_count++
                }
            }
            close(touch_map)
        }
        /add device [0-9]+:/ { pending_touch = 1 }
        /^[[:space:]]*name:[[:space:]]*/ && pending_touch {
            raw_name = $0
            sub(/^[^\"]*\"/, "", raw_name)
            sub(/\".*/, "", raw_name)
            token = safe_touch_name(raw_name)
            sub(/name:[[:space:]]*.*/, "name: \"" token "\"")
            pending_touch = 0
        }
        /^[[:space:]]*Device[[:space:]]+[0-9]+:/ {
            raw_name = $0
            sub(/^[^:]*:[[:space:]]*/, "", raw_name)
            token = safe_touch_name(raw_name)
            sub(/:.*/, ": " token)
        }
        /^[[:space:]]*Display[[:space:]]+[0-9]+:/ {
            if (match($0, /name=[^,]+/)) {
                display_name = substr($0, RSTART + 5, RLENGTH - 5)
                if (tolower(display_name) ~ /(rear|sub.?screen|背屏|副屏)/) {
                    sub(/name=[^,]+/, "name=Rear display")
                } else {
                    sub(/name=[^,]+/, "name=[REDACTED_NAME]")
                }
            }
        }
        { print }
    ' "$input" | sed -E \
        -e '/(authorization|bearer)[[:space:]]*[:= ]/Id' \
        -e '/(ro\.(boot\.)?serialno|ro\.ril\.oem\.sno|serial(number)?|android_id|ssa_id|cookie|set-cookie)[[:space:]]*[:=]/Id' \
        -e '/(android\.(text|bigText|subText|title|summaryText)|tickerText|Notification.*(title|text|content))/Id' \
        -e '/(mPrimaryClip|ClipData|clipboard(Content|Text)?)/Id' \
        -e '/^[[:space:]]*location:[[:space:]]*/Id' \
        -e 's/(mCurrentFocus[=:][[:space:]]*).*/\1[REDACTED_FOREGROUND_ACTIVITY]/Ig' \
        -e 's/(DisplayDeviceInfo\{)\"[^\"]*\"/\1\"[REDACTED_NAME]\"/Ig' \
        -e 's/(uniqueId[=:][[:space:]]*)[\"]?[^,}\"]+[\"]?/\1[REDACTED_DISPLAY_ID]/Ig' \
        -e 's/(Bearer[[:space:]]+)[^[:space:],;}]+/\1[REDACTED_TOKEN]/Ig' \
        -e 's/((access_token|refresh_token|token|password|passwd)["[:space:]]*[:=]["[:space:]]*)[^[:space:],;}]+/\1[REDACTED_CREDENTIAL]/Ig' \
        -e 's/(Cookie|Set-Cookie)[[:space:]]*[:=][[:space:]]*[^[:space:],;}]+/\1=[REDACTED_COOKIE]/Ig' \
        -e 's/[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/[REDACTED_EMAIL]/g' \
        -e 's/([+]?[0-9][ -]?){9,14}[0-9]/[REDACTED_PHONE]/g' \
        -e 's/((imei|meid)[[:space:]]*[:=]?[[:space:]]*)[0-9A-Fa-f-]{14,18}/\1[REDACTED_DEVICE_ID]/Ig' \
        -e 's/(ro\.(boot\.)?serialno|ro\.ril\.oem\.sno|(device)?serial(number)?)[[:space:]]*[:=][[:space:]]*[^[:space:],;}]+/\1=[REDACTED_SERIAL]/Ig' \
        -e 's/(android_id|ssa_id)[[:space:]]*[:=][[:space:]]*[^[:space:],;}]+/\1=[REDACTED_DEVICE_ID]/Ig' \
        -e 's/([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}/[REDACTED_MAC]/g' \
        -e 's/(Account[[:space:]]*\{[[:space:]]*name|account(Name|_name)|user(Name|_name)|username)["[:space:]]*[:=]["[:space:]]*([^,}]+)/\1=[REDACTED_ACCOUNT]/Ig' \
        -e 's/[A-Fa-f0-9]{14}/[REDACTED_DEVICE_ID]/g' \
        -e 's/[0-9]{15}/[REDACTED_DEVICE_ID]/g' > "$output"
}

record_file() {
    relative=$1
    source=$WORK_DIR/$relative
    safe=$WORK_DIR/.safe.$$
    redact_file "$source" "$safe"
    mv "$safe" "$source"
    size=$(wc -c < "$source" | tr -d ' ')
    remaining=$((PAYLOAD_BUDGET - PAYLOAD_BYTES))
    if [ "$size" -gt "$remaining" ]; then
        LC_ALL=C awk -v limit="$remaining" '{ bytes = length($0) + 1; if (used + bytes > limit) exit; print; used += bytes }' "$source" > "$source.capped"
        mv "$source.capped" "$source"
        if [ -n "$DROPPED_ITEMS_JSON" ]; then DROPPED_ITEMS_JSON="$DROPPED_ITEMS_JSON,"; fi
        escaped_relative=$(json_escape "$relative")
        DROPPED_ITEMS_JSON="${DROPPED_ITEMS_JSON}\"$escaped_relative\""
        TRUNCATED=true
        add_gap "$relative" "TRUNCATED" "5 MiB 采样包封顶保护已截断此文件的后续内容。"
    fi
    size=$(wc -c < "$source" | tr -d ' ')
    PAYLOAD_BYTES=$((PAYLOAD_BYTES + size))
    if [ -s "$FILES_FILE" ]; then printf ',\n' >> "$FILES_FILE"; fi
    category=${relative%%/*}
    case "$category" in snapshots) category=snapshot ;; logs) category=log ;; diagnostics) category=diagnostics ;; attachments) category=attachment ;; esac
    size=$(wc -c < "$source" | tr -d ' ')
    if command -v sha256sum >/dev/null 2>&1; then
        file_hash=$(sha256sum "$source" | awk '{print $1}')
    elif command -v shasum >/dev/null 2>&1; then
        file_hash=$(shasum -a 256 "$source" | awk '{print $1}')
    else
        printf '缺少 sha256sum 或 shasum，无法生成契约要求的文件摘要。\n' >&2
        exit 2
    fi
    path_json=$(json_escape "$relative")
    printf '{"path":"%s","sizeBytes":%s,"sha256":"%s","category":"%s","redacted":true,"optionalIncluded":false}' \
        "$path_json" "$size" "$file_hash" "$category" >> "$FILES_FILE"
    printf '%s\n' "$relative" >> "$FILES_LIST"
}

project_structured_file() {
    kind=$1
    input=$2
    output=$3
    awk -v kind="$kind" -v touch_map="$TOUCH_MAP" '
        function trim(value) {
            gsub(/^[[:space:]]+|[[:space:]]+$/, "", value)
            return value
        }
        function touch_token(raw_name, key, token) {
            raw_name = trim(raw_name)
            if (raw_name ~ /^Touch_[0-9]+$/ || raw_name ~ /^Input_[0-9]+$/) return raw_name
            if (raw_name in touch_names) return touch_names[raw_name]
            token = (tolower(raw_name) ~ /(touch|digitizer|stylus)/ ? "Touch_" : "Input_") ++touch_count
            touch_names[raw_name] = token
            printf "%s\t%s\n", raw_name, token >> touch_map
            close(touch_map)
            return token
        }
        BEGIN {
            while ((getline map_line < touch_map) > 0) {
                split(map_line, map_parts, "\t")
                if (map_parts[1] != "") { touch_names[map_parts[1]] = map_parts[2]; touch_count++ }
            }
            close(touch_map)
        }
        kind == "display" {
            if (match($0, /Display Devices:[[:space:]]*[0-9]+/)) {
                count = substr($0, index($0, "Display Devices:") + 16)
                sub(/^[[:space:]]*/, "", count)
                sub(/[^0-9].*$/, "", count)
                print "Display Devices: " count
                next
            }
            if ($0 ~ /^[[:space:]]*Display[[:space:]]+[0-9]+:/ || $0 ~ /DisplayInfo\{/) {
                fields = $0
                raw_name = ""
                if (match($0, /DisplayInfo\{"[^\"]*"/)) {
                    raw_name = substr($0, RSTART + 13, RLENGTH - 14)
                    fields = substr($0, RSTART + RLENGTH)
                } else if (match($0, /^[[:space:]]*Display[[:space:]]+[0-9]+:/)) {
                    fields = substr($0, RSTART + RLENGTH)
                }
                id = ""
                if (match(fields, /displayId[=:[:space:]]+[0-9]+/)) {
                    id = substr(fields, RSTART, RLENGTH)
                    sub(/^[^0-9]*/, "", id)
                } else if (match($0, /Display[[:space:]]+[0-9]+/)) {
                    id = substr($0, RSTART, RLENGTH)
                    sub(/^[^0-9]*/, "", id)
                }
                display_type = "UNKNOWN"
                if (match(fields, /type[=:[:space:]]+[A-Za-z_]+/)) {
                    display_type = substr(fields, RSTART, RLENGTH)
                    sub(/^.*[=:[:space:]]+/, "", display_type)
                    if (display_type !~ /^(INTERNAL|EXTERNAL|OVERLAY|VIRTUAL|UNKNOWN|BUILT_IN)$/) display_type = "UNKNOWN"
                }
                raw_name = ""
                if (match($0, /name=[^,}]+/)) raw_name = substr($0, RSTART + 5, RLENGTH - 5)
                else if (match($0, /DisplayInfo\{\"[^\"]+/)) raw_name = substr($0, RSTART + 13, RLENGTH - 13)
                safe_name = (tolower(raw_name) ~ /(rear|sub.?screen|背屏|副屏)/ ? "Rear display" : "[REDACTED_NAME]")
                width = ""
                height = ""
                if (match(fields, /[0-9]+[[:space:]]*x[[:space:]]*[0-9]+/)) {
                    dimensions = substr(fields, RSTART, RLENGTH)
                    width = dimensions
                    sub(/[[:space:]]*x.*$/, "", width)
                    sub(/^[0-9]+[[:space:]]*x[[:space:]]*/, "", dimensions)
                    height = dimensions
                }
                density = ""
                if (match(fields, /density(Dpi)?[=:[:space:]]+[0-9]+/)) {
                    density = substr(fields, RSTART, RLENGTH)
                    sub(/^[^0-9]*/, "", density)
                }
                if (id != "" && width != "" && height != "" && density != "" && !seen_display[id]) {
                    print "Display " id ": type=" display_type ", name=" safe_name ", " width " x " height ", density " density
                    seen_display[id] = 1
                }
                next
            }
            next
        }
        kind == "window" {
            if ($0 ~ /^[[:space:]]*WINDOW MANAGER DISPLAY CONTENTS/) { print "WINDOW MANAGER DISPLAY CONTENTS"; next }
            if (match($0, /mDisplayId[=:][[:space:]]*[0-9]+/)) {
                display_id = substr($0, RSTART, RLENGTH)
                sub(/^.*[=:][[:space:]]*/, "", display_id)
                print "mDisplayId=" display_id
                next
            }
            if ($0 ~ /^[[:space:]]*mCurrentFocus[=:]/) { print "mCurrentFocus=[REDACTED_FOREGROUND_ACTIVITY]"; next }
            if ($0 ~ /^[[:space:]]*FocusedWindows:/) { print "FocusedWindows: [REDACTED]"; next }
            if (match($0, /(mFrame|frame|bounds)=[[]-?[0-9]+,[[:space:]]*-?[0-9]+[]][[]-?[0-9]+,[[:space:]]*-?[0-9]+[]]/)) {
                print "WindowGeometry " substr($0, RSTART, RLENGTH)
                next
            }
            if (match($0, /(mFrame|frame|bounds)=Rect\(-?[0-9]+,-?[0-9]+[[:space:]]*-[[:space:]]*-?[0-9]+,-?[0-9]+\)/)) {
                print "WindowGeometry " substr($0, RSTART, RLENGTH)
                next
            }
            next
        }
        kind == "input" {
            if ($0 ~ /^[[:space:]]*Device[[:space:]]+[0-9]+:/) {
                raw_name = $0
                device_number = $0
                sub(/^[^0-9]*/, "", device_number)
                sub(/[^0-9].*$/, "", device_number)
                sub(/^[^:]*:[[:space:]]*/, "", raw_name)
                print "Device " device_number ": " touch_token(raw_name)
                next
            }
            if ($0 ~ /Viewport[[:space:]][^:]+:[[:space:]]*displayId[=:[:space:]]*[0-9]+/) {
                display_id = $0
                sub(/^.*displayId[=:[:space:]]*/, "", display_id)
                sub(/[^0-9].*$/, "", display_id)
                print "Viewport INTERNAL: displayId=" display_id
                next
            }
            if (match($0, /ABS_MT_POSITION_[XY]/)) {
                axis = substr($0, RSTART, RLENGTH)
                minimum = $0
                if (match(minimum, /min[[:space:]]*[0-9]+/)) { minimum = substr(minimum, RSTART, RLENGTH); sub(/^[^0-9]*/, "", minimum) } else next
                maximum = $0
                if (match(maximum, /max[[:space:]]*[0-9]+/)) { maximum = substr(maximum, RSTART, RLENGTH); sub(/^[^0-9]*/, "", maximum) } else next
                print axis " min " minimum ", max " maximum
                next
            }
            if ($0 ~ /INPUT_PROP_DIRECT/) { print "INPUT_PROP_DIRECT"; next }
            next
        }
        kind == "getevent" {
            if ($0 ~ /^[[:space:]]*add device[[:space:]]+[0-9]+:/) {
                device_id = $0
                sub(/^[^0-9]*/, "", device_id)
                sub(/[^0-9].*$/, "", device_id)
                pending_touch = 1
                print "add device " device_id ":"
                next
            }
            if ($0 ~ /^[[:space:]]*name:[[:space:]]*/ && pending_touch) {
                raw_name = $0
                sub(/^[^\"]*\"/, "", raw_name)
                sub(/\".*/, "", raw_name)
                print "  name: \"" touch_token(raw_name) "\""
                pending_touch = 0
                next
            }
            if (match($0, /ABS_MT_POSITION_[XY]/)) {
                axis = substr($0, RSTART, RLENGTH)
                minimum = $0
                if (match(minimum, /min[[:space:]]*[0-9]+/)) { minimum = substr(minimum, RSTART, RLENGTH); sub(/^[^0-9]*/, "", minimum) } else next
                maximum = $0
                if (match(maximum, /max[[:space:]]*[0-9]+/)) { maximum = substr(maximum, RSTART, RLENGTH); sub(/^[^0-9]*/, "", maximum) } else next
                print axis " min " minimum ", max " maximum
                next
            }
            if ($0 ~ /INPUT_PROP_DIRECT/) { print "  INPUT_PROP_DIRECT"; next }
            next
        }
        kind == "exit" {
            if ($0 ~ /Historical Process Exit/) { print "Historical Process Exit"; next }
            if ($0 ~ /top[.]zainzh[.]rearscreen/) {
                reason_start = match($0, /(^|[[:space:]])reason=/)
                reason = ""
                if (reason_start > 0) {
                    reason_tail = substr($0, RSTART + RLENGTH)
                    if (match(reason_tail, /^[0-9]+/)) reason = substr(reason_tail, RSTART, RLENGTH)
                    else if (match(reason_tail, /^(CRASH|ANR|USER_REQUESTED|LOW_MEMORY|SIGNALED|INITIALIZATION_FAILURE|PERMISSION_CHANGE|EXCESSIVE_RESOURCE_USAGE|USER_STOPPED|DEPENDENCY_DIED|OTHER)/)) reason = substr(reason_tail, RSTART, RLENGTH)
                }
                if (reason != "") {
                    subreason = ""
                    if (match($0, /subreason=[0-9]+/)) { subreason = substr($0, RSTART, RLENGTH); sub(/^subreason=/, "", subreason) }
                    timestamp = ""
                    if (match($0, /timestamp=[0-9]{4}-[0-9]{2}-[0-9]{2}[ T][0-9]{2}:[0-9]{2}:[0-9]{2}([.][0-9]+)?Z?/)) {
                        timestamp = substr($0, RSTART, RLENGTH)
                        sub(/^timestamp=/, "", timestamp)
                        sub(/[[:space:]]/, "T", timestamp)
                    }
                    print "ReMRSS exit reason=" reason " subreason=" subreason " timestamp=" timestamp
                }
            }
            next
        }
    ' "$input" > "$output"
}

capture_structured_file() {
    description=$1
    target=$2
    kind=$3
    shift 3
    if adb_call "$@" > "$target.raw" 2>/dev/null; then
        project_structured_file "$kind" "$target.raw" "$target"
    else
        add_gap "$description" "COMMAND_FAILED" "无法采集结构化设备信息。"
        : > "$target"
    fi
    rm -f "$target.raw"
}

capture_to_file() {
    description=$1
    target=$2
    shift 2
    if adb_call "$@" > "$target.raw" 2>/dev/null; then
        :
    else
        add_gap "$description" "COMMAND_FAILED" "ADB 命令未能采集此项：$*"
    fi
    redact_file "$target.raw" "$target"
    rm -f "$target.raw"
}

get_property() {
    property_name=$1
    if property_value=$(adb_call shell getprop "$property_name" 2>/dev/null); then
        property_value=$(printf '%s\n' "$property_value" | tr -d '\r' | head -n 1)
        if [ -z "$property_value" ]; then
            add_gap "getprop $property_name" "EMPTY_VALUE" "设备未提供此属性。"
        fi
        printf '%s\n' "$property_value"
    else
        add_gap "getprop $property_name" "COMMAND_FAILED" "无法读取设备属性。"
        printf '\n'
    fi
}

package_install_state() {
    package_path=$(adb_call shell pm path "$1" 2>/dev/null) || {
        add_gap "pm path $1" "COMMAND_FAILED" "无法确认此应用是否已安装。"
        printf 'unknown\n'
        return
    }
    case "$package_path" in
        package:*) printf 'installed\n' ;;
        *) printf 'missing\n' ;;
    esac
}

package_enablement_state() {
    if disabled_packages=$(adb_call shell pm list packages -d 2>/dev/null); then
        if printf '%s\n' "$disabled_packages" | grep -q "^package:$1$"; then
            printf 'disabled\n'
        else
            printf 'enabled\n'
        fi
    else
        add_gap "disabled package status $1" "COMMAND_FAILED" "无法确认此应用当前是否启用。"
        printf 'unknown\n'
    fi
}

capture_package_state() {
    file=$1
    : > "$file"
    if installed_packages=$(adb_call shell pm list packages 2>/dev/null); then
        printf '%s\n' "$installed_packages" | sed -n 's/^package://p' | awk '/^top\.zainzh\.rearscreen([.]|$)/ || $0 == "moe.shizuku.privileged.api"' > "$file.packages"
    else
        add_gap "installed package inventory" "COMMAND_FAILED" "无法读取 ReMRSS 与 Shizuku 安装状态。"
        : > "$file.packages"
    fi
    if ! grep -q '^top\.zainzh\.rearscreen$' "$file.packages"; then
        printf 'top.zainzh.rearscreen installed=false state=missing\n' >> "$file"
    fi
    if ! grep -q '^moe\.shizuku\.privileged\.api$' "$file.packages"; then
        printf 'moe.shizuku.privileged.api installed=false state=missing\n' >> "$file"
    fi
    if disabled_packages=$(adb_call shell pm list packages -d 2>/dev/null); then
        disabled_status_available=true
    else
        disabled_status_available=false
        add_gap "disabled package inventory" "COMMAND_FAILED" "无法读取应用启停状态。"
        disabled_packages=
    fi
    while IFS= read -r package; do
        [ -n "$package" ] || continue
        if [ "$disabled_status_available" = false ]; then
            state=unknown
        elif printf '%s\n' "$disabled_packages" | grep -q "^package:$package$"; then
            state=disabled
        else
            state=enabled
        fi
        printf '%s installed=true state=%s\n' "$package" "$state" >> "$file"
    done < "$file.packages"
    rm -f "$file.packages"
}

capture_privilege_state() {
    file=$1
    : > "$file"
    if service_list=$(adb_call shell service list 2>/dev/null); then
        if printf '%s\n' "$service_list" | grep -qi shizuku; then
            printf 'Shizuku service=available\n' >> "$file"
        else
            printf 'Shizuku service=unavailable\n' >> "$file"
        fi
    else
        printf 'Shizuku service=unavailable\n' >> "$file"
        add_gap "Shizuku service" "COMMAND_FAILED" "无法查询 Shizuku/binder 服务状态。"
    fi
    if root_probe=$(adb_call shell su -c id 2>/dev/null); then
        if printf '%s\n' "$root_probe" | grep -q 'uid=0'; then
            printf 'Root probe=available\n' >> "$file"
        else
            printf 'Root probe=unavailable\n' >> "$file"
        fi
    else
        printf 'Root probe=unavailable\n' >> "$file"
        add_gap "Root availability" "COMMAND_FAILED" "无法完成只读 Root 状态探测。"
    fi
}

capture_snapshot_set() {
    prefix=$1
    capture_structured_file "dumpsys display $prefix" "$WORK_DIR/snapshots/${prefix}-display.txt" display shell dumpsys display
    capture_structured_file "dumpsys window displays $prefix" "$WORK_DIR/snapshots/${prefix}-window-displays.txt" window shell dumpsys window displays
    capture_structured_file "dumpsys input $prefix" "$WORK_DIR/snapshots/${prefix}-input.txt" input shell dumpsys input
}

formal_install_state=$(package_install_state "$FORMAL_PACKAGE")
formal_installed=false
if [ "$formal_install_state" = installed ]; then formal_installed=true; fi
ISOLATION_INSTALLED=$formal_installed
if [ "$formal_installed" = true ]; then
    case "$(package_enablement_state "$FORMAL_PACKAGE")" in
        enabled) WAS_ENABLED_BEFORE=true ;;
        disabled) WAS_ENABLED_BEFORE=false ;;
        *) WAS_ENABLED_BEFORE=null ;;
    esac
fi

restore_formal_release() {
    if [ "$ISOLATED" -eq 1 ]; then
        if adb_call shell pm enable "$FORMAL_PACKAGE" >/dev/null 2>&1; then
            if enabled_packages=$(adb_call shell pm list packages -e 2>/dev/null) && printf '%s\n' "$enabled_packages" | grep -q "^package:$FORMAL_PACKAGE$"; then
                ISOLATED=0
                RESTORED_AFTER_CAPTURE=true
                printf '已恢复并确认正式版已启用：%s\n' "$FORMAL_PACKAGE" >&2
                return 0
            fi
            RESTORED_AFTER_CAPTURE=false
            RESTORE_FAILED=1
            printf '错误：pm enable 已返回成功，但未能确认正式版已启用。请重新连接原手机并允许 USB 调试后重试；若仍失败，请在原手机 Android 设置 → 应用中重新启用 ReMRSS。\n' >&2
            return 1
        else
            RESTORED_AFTER_CAPTURE=false
            RESTORE_FAILED=1
            printf '错误：无法自动恢复正式版。请重新连接原手机并允许 USB 调试后重试；若仍失败，请在原手机 Android 设置 → 应用中重新启用 ReMRSS。\n' "$FORMAL_PACKAGE" >&2
            return 1
        fi
    fi
    return 0
}

handle_signal() {
    signal_status=$1
    exit "$signal_status"
}
handle_exit() {
    exit_status=$?
    restore_formal_release
    restore_status=$?
    if [ -n "$WORK_DIR" ] && [ -d "$WORK_DIR" ]; then rm -rf "$WORK_DIR"; fi
    trap - EXIT
    if [ "$exit_status" -eq 0 ] && [ "$restore_status" -ne 0 ]; then
        exit_status=1
    fi
    exit "$exit_status"
}
trap 'handle_signal 130' INT
trap 'handle_signal 143' TERM
trap 'handle_exit' EXIT

if [ "$MODE" = session ] && [ "$formal_installed" = true ] && [ "$WAS_ENABLED_BEFORE" = true ]; then
    if [ "$CONFIRM_ISOLATION" -ne 1 ]; then
        printf '单次录证将临时停用正式版，结束时自动恢复。是否继续？[y/N] '
        IFS= read -r answer || answer=
        case "$answer" in y|Y|yes|YES) ;; *) printf '已取消，未更改正式版状态。\n'; exit 1 ;; esac
    fi
    # Arm cleanup before the state-changing command so a signal arriving just
    # after Android applies the change still triggers the restoring command.
    ISOLATED=1
    if adb_call shell pm disable-user --user 0 "$FORMAL_PACKAGE" >/dev/null 2>&1; then
        if [ "$(package_enablement_state "$FORMAL_PACKAGE")" = disabled ]; then
            ISOLATION_APPLIED=true
            ISOLATION_MODE=PM_DISABLE_USER
            printf '录证期间已临时隔离正式版。\n'
        else
            ISOLATION_MODE=CONFLICT_WARN_ONLY
            add_gap "formal release isolation" "STATE_UNCONFIRMED" "pm disable-user 已成功返回，但未能确认正式版处于停用状态。"
        fi
    else
        ISOLATION_MODE=CONFLICT_WARN_ONLY
        add_gap "formal release isolation" "COMMAND_FAILED" "pm disable-user 未确认成功；采集后仍会执行 pm enable 恢复。"
    fi
elif [ "$MODE" = session ] && [ "$formal_installed" = true ]; then
    ISOLATION_MODE=CONFLICT_WARN_ONLY
fi

STARTED_EPOCH=$(date -u '+%s')
STARTED_AT=$(date -u '+%Y-%m-%dT%H:%M:%SZ')
check_pinned_device || exit 1

manufacturer=$(get_property ro.product.manufacturer)
brand=$(get_property ro.product.brand)
model=$(get_property ro.product.model)
device_name=$(get_property ro.product.device)
market_name=$(get_property ro.product.name)
sdk=$(get_property ro.build.version.sdk)
release=$(get_property ro.build.version.release)
miui=$(get_property ro.miui.ui.version.name)
build_display=$(get_property ro.build.display.id)
fingerprint=$(get_property ro.build.fingerprint)
if command -v sha256sum >/dev/null 2>&1; then
    fingerprint_hash=$(printf '%s' "$fingerprint" | sha256sum | awk '{print $1}')
elif command -v shasum >/dev/null 2>&1; then
    fingerprint_hash=$(printf '%s' "$fingerprint" | shasum -a 256 | awk '{print $1}')
else
    printf '缺少 SHA-256 命令，无法生成脱敏设备指纹。\n' >&2
    exit 2
fi

case "$MODE" in
    probe)
        {
            printf 'manufacturer=%s\n' "$manufacturer"
            printf 'brand=%s\n' "$brand"
            printf 'model=%s\n' "$model"
            printf 'device=%s\n' "$device_name"
            printf 'marketName=%s\n' "$market_name"
            printf 'sdkInt=%s\n' "$sdk"
            printf 'release=%s\n' "$release"
            printf 'miuiVersion=%s\n' "$miui"
            printf 'buildDisplay=%s\n' "$build_display"
            printf 'fingerprintHash=%s\n' "$fingerprint_hash"
        } > "$WORK_DIR/snapshots/device-properties.txt"
        capture_snapshot_set probe
        capture_structured_file "getevent -pl" "$WORK_DIR/snapshots/getevent.txt" getevent shell getevent -pl
        capture_package_state "$WORK_DIR/snapshots/package-state.txt"
        capture_privilege_state "$WORK_DIR/snapshots/privilege-state.txt"
        for relative in snapshots/device-properties.txt snapshots/probe-display.txt snapshots/probe-window-displays.txt snapshots/probe-input.txt snapshots/getevent.txt snapshots/package-state.txt snapshots/privilege-state.txt; do record_file "$relative"; done
        ;;
    session)
        capture_snapshot_set before
        capture_structured_file "getevent -pl session" "$WORK_DIR/snapshots/getevent.txt" getevent shell getevent -pl
        LOGCAT_BASELINE=$(adb_call logcat -t 1 -v threadtime 2>/dev/null | awk 'NF { print $1 " " $2; exit }')
        if [ -z "$LOGCAT_BASELINE" ]; then
            add_gap "logcat baseline" "UNAVAILABLE" "无法读取录证开始时的 logcat 时间标记；最终日志可能包含较早记录。"
        fi
        printf '请现在复现一次问题；完成后按回车结束本次录证。\n'
        IFS= read -r _ || true
        check_pinned_device || exit 1
        capture_snapshot_set after
        if [ -n "$LOGCAT_BASELINE" ]; then
            set -- logcat -d -v threadtime -T "$LOGCAT_BASELINE"
        else
            set -- logcat -d -v threadtime
        fi
        logcat_raw=$WORK_DIR/.session-logcat.raw
        if adb_call "$@" > "$logcat_raw" 2>/dev/null; then
            awk '
            {
                tag = $6
                sub(/:$/, "", tag)
                if (tag == "DisplayManager" || tag == "WindowManager" || tag == "ActivityTaskManager" || tag == "InputDispatcher" || tag == "Shizuku") print $1, $2, $5, tag ":"
                else if (tag ~ /^ReMRSS/ || tag ~ /^MRSS/ || tag == "top.zainzh.rearscreen" || tag ~ /^top.zainzh.rearscreen\./) print $1, $2, $5, "ReMRSS:"
            }
            ' "$logcat_raw" > "$WORK_DIR/logs/filtered-logcat.txt"
        else
            : > "$WORK_DIR/logs/filtered-logcat.txt"
            add_gap "session logcat" "COMMAND_FAILED" "无法读取复现时间窗内的 logcat"
        fi
        rm -f "$logcat_raw"
        (cd "$WORK_DIR/snapshots" && diff -u before-display.txt after-display.txt) > "$WORK_DIR/diagnostics/display-diff.txt" || true
        (cd "$WORK_DIR/snapshots" && diff -u before-window-displays.txt after-window-displays.txt) > "$WORK_DIR/diagnostics/window-diff.txt" || true
        (cd "$WORK_DIR/snapshots" && diff -u before-input.txt after-input.txt) > "$WORK_DIR/diagnostics/input-diff.txt" || true
        restore_formal_release
        if [ "$RESTORE_FAILED" -eq 1 ]; then exit 1; fi
        for relative in snapshots/before-display.txt snapshots/before-window-displays.txt snapshots/before-input.txt snapshots/after-display.txt snapshots/after-window-displays.txt snapshots/after-input.txt snapshots/getevent.txt logs/filtered-logcat.txt diagnostics/display-diff.txt diagnostics/window-diff.txt diagnostics/input-diff.txt; do record_file "$relative"; done
        ;;
    crash)
        capture_structured_file "dumpsys activity exit-info" "$WORK_DIR/diagnostics/exit-info.txt" exit shell dumpsys activity exit-info
        capture_package_state "$WORK_DIR/snapshots/package-state.txt"
        capture_privilege_state "$WORK_DIR/diagnostics/privilege-state.txt"
        crash_raw=$WORK_DIR/.crash-logcat.raw
        if adb_call logcat -b crash -d -v threadtime > "$crash_raw" 2>/dev/null; then
            awk '
                function is_our_process(name) {
                    return name == "top.zainzh.rearscreen" || name == "top.zainzh.rearscreen.compat" ||
                        name == "top.zainzh.rearscreen.debug" || name == "top.zainzh.rearscreen.rootdebug" ||
                        name == "top.zainzh.rearscreen.uxdebug" || name == "top.zainzh.rearscreen:modruntime" ||
                        name == "top.zainzh.rearscreen.compat:modruntime" || name == "top.zainzh.rearscreen.debug:modruntime" ||
                        name == "top.zainzh.rearscreen.rootdebug:modruntime" || name == "top.zainzh.rearscreen.uxdebug:modruntime"
                }
                function flush_crash(pid, i, payload, exception, method, prefix) {
                    if (!our_process[pid]) return
                    prefix = crash_date[pid] " " crash_time[pid] " " crash_level[pid] " AndroidRuntime:"
                    print prefix " fatal exception"
                    print prefix " appProcess=" process_name[pid]
                    for (i = process_line_index[pid] + 1; i <= block_count[pid]; i++) {
                        payload = block[pid, i]
                        if (exception == "" && match(payload, /^[A-Za-z_][A-Za-z0-9_.$]*(Exception|Error)(:|$)/)) {
                            exception = substr(payload, RSTART, RLENGTH)
                            sub(/:$/, "", exception)
                        }
                        if (method == "" && match(payload, /^at[[:space:]]+top[.]zainzh[.]rearscreen([.](compat|debug|rootdebug|uxdebug))?(:modruntime)?[.][A-Za-z0-9_.$]+[.]([A-Za-z0-9_$]+|<init>)\(/)) {
                            method = substr(payload, RSTART, RLENGTH)
                            sub(/^at[[:space:]]+/, "", method)
                            sub(/\($/, "", method)
                        }
                    }
                    if (exception != "") print prefix " exception=" exception
                    if (method != "") print prefix " stack=" method
                }
                {
                    if (!match($0, /^([0-9][0-9]-[0-9][0-9]|[0-9]{4}-[0-9][0-9]-[0-9][0-9])[[:space:]]+[0-9][0-9]:[0-9][0-9]:[0-9][0-9]([.][0-9]+)?[[:space:]]+[0-9]+[[:space:]]+[0-9]+[[:space:]]+[VDIWEAF][[:space:]]+[A-Za-z0-9_.-]+[[:blank:]]*:/)) next
                    payload = substr($0, RLENGTH + 1)
                    tag = $6
                    sub(/:$/, "", tag)
                    sub(/^[[:space:]]*/, "", payload)
                    if (tag == "AndroidRuntime") {
                        pid = $3
                        if (payload ~ /^FATAL EXCEPTION:/) {
                            if (active[pid]) flush_crash(pid)
                            active[pid] = 1
                            crash_date[pid] = $1
                            crash_time[pid] = $2
                            crash_level[pid] = $5
                            process_name[pid] = ""
                            our_process[pid] = 0
                            identity_seen[pid] = 0
                            block_count[pid] = 1
                            block[pid, 1] = payload
                        } else if (active[pid]) {
                            block[pid, ++block_count[pid]] = payload
                            if (!identity_seen[pid] && payload ~ /^Process:/) {
                                identity_seen[pid] = 1
                                if (match(payload, /^Process:[[:space:]]*[^,]+,[[:space:]]*PID:[[:space:]]*[0-9]+$/)) {
                                    process_line = payload
                                    sub(/^Process:[[:space:]]*/, "", process_line)
                                    process_id = process_line
                                    sub(/^.*PID:[[:space:]]*/, "", process_id)
                                    sub(/[^0-9].*$/, "", process_id)
                                    sub(/,[[:space:]]*PID:[[:space:]]*[0-9]+$/, "", process_line)
                                    if (process_id == pid && is_our_process(process_line)) {
                                        process_name[pid] = process_line
                                        process_line_index[pid] = block_count[pid]
                                        our_process[pid] = 1
                                    }
                                }
                            }
                        }
                        next
                    }
                    if (tag == "Shizuku") print $1, $2, $5, "Shizuku:"
                    else if (tag == "DisplayManager" || tag == "WindowManager" || tag == "ActivityTaskManager" || tag == "InputDispatcher") print $1, $2, $5, tag ":"
                    else if (tag ~ /^ReMRSS/ || tag ~ /^MRSS/ || tag == "top.zainzh.rearscreen" || tag ~ /^top.zainzh.rearscreen\./) print $1, $2, $5, "ReMRSS:"
                }
                END { for (pid in active) flush_crash(pid) }
            ' "$crash_raw" > "$WORK_DIR/logs/crash-logcat.txt"
        else
            : > "$WORK_DIR/logs/crash-logcat.txt"
            add_gap "logcat crash buffer" "COMMAND_FAILED" "无法读取 ReMRSS 崩溃记录。"
        fi
        rm -f "$crash_raw"
        for relative in logs/crash-logcat.txt diagnostics/exit-info.txt snapshots/package-state.txt diagnostics/privilege-state.txt; do record_file "$relative"; done
        ;;
esac

check_pinned_device || exit 1

ENDED_AT=$(date -u '+%Y-%m-%dT%H:%M:%SZ')
ENDED_EPOCH=$(date -u '+%s')
DURATION_MS=$(( (ENDED_EPOCH - STARTED_EPOCH) * 1000 ))

case "$sdk" in ''|*[!0-9]*) sdk=0 ;; esac
manufacturer=$(json_escape "$manufacturer")
brand=$(json_escape "$brand")
model=$(json_escape "$model")
device_name=$(json_escape "$device_name")
market_name=$(json_escape "$market_name")
release=$(json_escape "$release")
miui=$(json_escape "$miui")
build_display=$(json_escape "$build_display")

if [ -s "$GAPS_FILE" ]; then gaps=$(cat "$GAPS_FILE"); else gaps=; fi
if [ -s "$FILES_FILE" ]; then files=$(cat "$FILES_FILE"); else files=; fi
if [ "$ISOLATION_INSTALLED" = true ]; then installed=true; else installed=false; fi
manifest=$WORK_DIR/manifest.json
if ! cat > "$manifest" <<EOF
{
  "schemaVersion": 1,
  "captureSource": "L3_ADB_TOOL",
  "captureMode": "$CAPTURE_MODE",
  "timeWindow": {"startedAtUtc":"$STARTED_AT","endedAtUtc":"$ENDED_AT","durationMs":$DURATION_MS,"autoStopped":false,"stopReason":"USER_STOPPED"},
  "app": {"packageName":"L3_ADB_TOOL","versionName":"1.0","versionCode":1,"buildType":"ADB_COLLECTOR","uriScheme":"none"},
  "device": {"manufacturer":"$manufacturer","brand":"$brand","model":"$model","device":"$device_name","marketName":"$market_name","sdkInt":$sdk,"release":"$release","miuiVersion":"$miui","buildDisplay":"$build_display","fingerprintHash":"$fingerprint_hash"},
  "releaseIsolation": {"formalPackageName":"$FORMAL_PACKAGE","installed":$installed,"isolated":$ISOLATION_APPLIED,"wasEnabledBefore":$WAS_ENABLED_BEFORE,"restoredAfterCapture":$RESTORED_AFTER_CAPTURE,"mode":"$ISOLATION_MODE"},
  "activeOverrides": [],
  "files": [$files],
  "redaction": {"policyVersion":1,"appliedRules":["authorization","cookie","credential_field","email","phone","imei_meid","raw_serial_property","android_id","mac_address","account","notification_content","clipboard_content","third_party_log"],"redactedCounts":$REDACTED_COUNTS_JSON},
  "truncation": {"truncated":$TRUNCATED,"limitBytes":5242880,"actualBytes":$PAYLOAD_BYTES,"droppedItems":[$DROPPED_ITEMS_JSON]},
  "knownGaps": [$gaps],
  "correlatedOperationIds": []
}
EOF
then
    printf '无法写入 manifest.json，采样包未生成。\n' >&2
    exit 2
fi

rm -f "$TOUCH_MAP"
zip_path=$OUTPUT_DIR/remrss-adb-${MODE}-${STAMP}-$$.zip
if [ -e "$zip_path" ]; then printf '目标 ZIP 已存在；请稍后重试，原文件保持不变。\n' >&2; exit 2; fi
command -v zip >/dev/null 2>&1 || { printf '系统未提供 zip 命令，无法创建联调采样包。\n' >&2; exit 2; }
if ! { printf 'manifest.json\n'; cat "$FILES_LIST"; } | (cd "$WORK_DIR" && zip -q "$zip_path" -@); then
    printf '创建联调采样包失败，检查输出目录空间与权限。\n' >&2
    exit 2
fi
absolute_zip=$(cd "$(dirname "$zip_path")" && printf '%s/%s\n' "$(pwd -P)" "$(basename "$zip_path")")
printf '\n联调采样包已生成：%s\n' "$absolute_zip"
printf '文件清单（files）：\n'
printf 'manifest.json\n'
sort "$FILES_LIST"
printf '脱敏摘要：统一规则已应用（通知正文、剪贴板、第三方日志、账号与设备标识均已过滤）；自动上传：否。\n'
printf '请手动检查文件清单后，通过你选择的私密渠道发送给维护者。\n'

rm -rf "$WORK_DIR"
trap - INT TERM EXIT
if [ "$RESTORE_FAILED" -eq 1 ]; then exit 1; fi
exit 0
