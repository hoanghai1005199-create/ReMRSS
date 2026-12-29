[CmdletBinding()]
param(
    [ValidateSet('', 'probe', 'session', 'crash')]
    [string]$Mode = '',
    [string]$Output = '',
    [string]$AdbPath = '',
    [switch]$Yes
)

$ErrorActionPreference = 'Stop'
$InvocationWorkingDirectory = [Environment]::CurrentDirectory
Set-Location -LiteralPath $InvocationWorkingDirectory
$FormalPackage = 'top.zainzh.rearscreen'
$PackagePrefix = 'top.zainzh.rearscreen'
$RedactionRules = @(
    'authorization', 'cookie', 'credential_field', 'email', 'phone', 'imei_meid',
    'raw_serial_property', 'android_id', 'mac_address', 'account',
    'notification_content', 'clipboard_content', 'third_party_log'
)
$KnownGaps = New-Object System.Collections.Generic.List[object]
$Files = New-Object System.Collections.Generic.List[object]
$TruncatedItems = New-Object System.Collections.Generic.List[string]
$PayloadBytes = 0
$PayloadBudget = 4194304
$Truncated = $false
$Work = $null
$IsolationChanged = $false
$IsolationApplied = $false
$RestoreFailed = $false
$WasEnabledBefore = $null
$RestoredAfterCapture = $null
$IsolationInstalled = $false
$IsolationMode = 'NONE'
$CaptureMode = ''
$ArchivePath = ''
$DeviceSerial = ''
$DeviceLost = $false
$BundleComplete = $false
$ArchiveCreated = $false
$WorkCreated = $false
$TouchNameMap = @{}
$TouchNameCounter = 0

function Invoke-Adb {
    param([string[]]$Arguments)
    $result = @(& $script:AdbPath '-s' $script:DeviceSerial @Arguments 2>&1)
    if ($LASTEXITCODE -ne 0) {
        throw "ADB 命令失败（退出码 $LASTEXITCODE）：$($Arguments -join ' ')"
    }
    return ($result -join "`n")
}

function Get-ReadyDeviceSerial {
    $lines = @(& $script:AdbPath devices 2>$null)
    if ($LASTEXITCODE -ne 0) { throw '无法读取 ADB 设备列表；请检查 USB 调试连接后重试。' }
    $ready = New-Object System.Collections.Generic.List[string]
    foreach ($line in $lines) {
        $parts = ([string]$line).Trim() -split '\s+'
        if ($parts.Count -ge 2 -and $parts[1] -eq 'device') { $ready.Add($parts[0]) }
    }
    if ($ready.Count -ne 1) {
        throw '需要恰好连接一台已就绪的 Android 设备；请断开多余设备或先完成手机授权后重试。'
    }
    return $ready[0]
}

function Test-PinnedDevice {
    try { return ((Invoke-Adb @('get-state')).Trim() -eq 'device') }
    catch { return $false }
}

function Get-SafeTouchName {
    param([string]$Name)
    $Name = $Name.Trim()
    if ($Name -match '^Touch_\d+$') { return $Name }
    if (-not $script:TouchNameMap.ContainsKey($Name)) {
        $script:TouchNameCounter++
        $script:TouchNameMap[$Name] = "Touch_$script:TouchNameCounter"
    }
    return $script:TouchNameMap[$Name]
}

function Add-Gap {
    param([string]$Probe, [string]$Reason, [string]$Detail)
    if ($script:KnownGaps | Where-Object { $_.probe -eq $Probe }) { return }
    $script:KnownGaps.Add([ordered]@{ probe = $Probe; reason = $Reason; detail = $Detail })
}

function Test-AllowedLogcatLine {
    param([string]$Line)
    if ($Line -notmatch '^\S+\s+\S+\s+\d+\s+\d+\s+[VDIWEAF]\s+([^:]+):') { return $false }
    $tag = $Matches[1].Trim()
    return (
        $tag -in @('DisplayManager', 'WindowManager', 'ActivityTaskManager', 'InputDispatcher', 'Shizuku') -or
        $tag.StartsWith('ReMRSS', [StringComparison]::Ordinal) -or
        $tag.StartsWith('MRSS', [StringComparison]::Ordinal) -or
        $tag -eq $script:PackagePrefix -or $tag.StartsWith($script:PackagePrefix + '.', [StringComparison]::Ordinal)
    )
}

function Get-LogcatSummary {
    param([string]$Line)
    if ($Line -match '^(\S+\s+\S+)\s+\d+\s+\d+\s+([VDIWEAF])\s+([^:]+):') {
        $tag = $Matches[3].Trim()
        if ($tag -in @('DisplayManager', 'WindowManager', 'ActivityTaskManager', 'InputDispatcher', 'Shizuku')) { $safeTag = $tag }
        else { $safeTag = 'ReMRSS' }
        return "$($Matches[1]) $($Matches[2]) ${safeTag}:"
    }
    return ''
}

function Redact-Text {
    param([string]$Text, [switch]$AllowRelevantRuntime)
    $lines = New-Object System.Collections.Generic.List[string]
    $pendingTouchName = $false
    foreach ($line in ($Text -split "`r?`n")) {
        if ($line -match '(?i)^\s*location\s*:') { continue }
        if ($line -match '(?i)(authorization|bearer)\s*[:= ]') { continue }
        if ($line -match '(?i)(android\.(text|bigText|subText|title|summaryText)|tickerText|Notification.*(title|text|content)|mPrimaryClip|ClipData|clipboard(Content|Text)?)') {
            continue
        }
        if ($line -match '(?i)(ro\.(boot\.)?serialno|ro\.ril\.oem\.sno|serial(number)?|android_id|ssa_id|cookie|set-cookie)\s*[:=]') {
            continue
        }
        if ($line -match '^\S+\s+\S+\s+\d+\s+\d+\s+[VDIWEAF]\s+[^:]+:' -and
            -not (Test-AllowedLogcatLine $line) -and -not ($AllowRelevantRuntime -and $line -match 'AndroidRuntime:')) { continue }
        $line = [regex]::Replace($line, '(?i)(Bearer\s+)[^\s,;}]+', '$1[REDACTED_TOKEN]')
        $line = [regex]::Replace($line, '(?i)((access_token|refresh_token|token|password|passwd)["\s]*[:=]["\s]*)[^\s,;}]+', '$1[REDACTED_CREDENTIAL]')
        $line = [regex]::Replace($line, '[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}', '[REDACTED_EMAIL]', 'IgnoreCase')
        $line = [regex]::Replace($line, '(?<!\w)(?:\+\d{1,3}[ -]?)?(?:\d[ -]?){9,14}\d(?!\w)', '[REDACTED_PHONE]')
        $line = [regex]::Replace($line, '(?i)\b(?:imei|meid)\s*[:=]?\s*[0-9a-f-]{14,18}\b', '[REDACTED_DEVICE_ID]')
        $line = [regex]::Replace($line, '(?i)(account\s*\{\s*name|account(Name|_name)|user(Name|_name)|username)["\s]*[:=]["\s]*([^,}]+)', '$1=[REDACTED_ACCOUNT]')
        $line = [regex]::Replace($line, '(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}', '[REDACTED_MAC]')
        if ($line -match '^\s*add device \d+:') {
            $pendingTouchName = $true
        }
        if ($line -match '^\s*name:\s*' -and $pendingTouchName) {
            $match = [regex]::Match($line, '^\s*name:\s*"?([^"\r\n]+)')
            if ($match.Success) {
                $safeTouchName = Get-SafeTouchName $match.Groups[1].Value
                $line = [regex]::Replace($line, '(?i)(name:\s*).+$', ('$1"' + $safeTouchName + '"'))
            }
            $pendingTouchName = $false
        }
        if ($line -match '^\s*Device\s+\d+:') {
            $deviceNumber = [regex]::Match($line, '^\s*Device\s+(\d+):').Groups[1].Value
            $rawTouchName = [regex]::Replace($line, '^\s*Device\s+\d+:\s*', '')
            $safeTouchName = Get-SafeTouchName $rawTouchName
            $line = 'Device ' + $deviceNumber + ': ' + $safeTouchName
        }
        if ($line -match '^\s*Display\s+\d+:.*name=') {
            if ($line -match '(?i)name=[^,]*(rear|sub.?screen|背屏|副屏)') {
                $line = [regex]::Replace($line, '(?i)name=[^,]+', 'name=Rear display')
            }
            else { $line = [regex]::Replace($line, '(?i)name=[^,]+', 'name=[REDACTED_NAME]') }
        }
        $line = [regex]::Replace($line, '(?i)(mCurrentFocus\s*[=:]\s*).*$', '$1[REDACTED_FOREGROUND_ACTIVITY]')
        $line = [regex]::Replace($line, '(?i)(DisplayDeviceInfo\{"?)[^"}]*"', '$1"[REDACTED_NAME]"')
        $line = [regex]::Replace($line, '(?i)(uniqueId\s*[=:]\s*)["\x27]?[^,}"\x27]+["\x27]?', '$1[REDACTED_DISPLAY_ID]')
        $line = [regex]::Replace($line, '/dev/input/\S+', '/dev/input/[REDACTED_PATH]')
        $line = [regex]::Replace($line, '\b[a-fA-F0-9]{14}\b', '[REDACTED_DEVICE_ID]')
        $line = [regex]::Replace($line, '\b\d{15}\b', '[REDACTED_DEVICE_ID]')
        $lines.Add($line)
    }
    return ($lines -join "`n")
}

function Write-RedactedFile {
    param([string]$RelativePath, [string]$Content, [switch]$AllowRelevantRuntime)
    $path = Join-Path $script:Work $RelativePath
    $directory = Split-Path -Parent $path
    [System.IO.Directory]::CreateDirectory($directory) | Out-Null
    $safeText = Redact-Text $Content -AllowRelevantRuntime:$AllowRelevantRuntime
    $remaining = [Math]::Max(0, $script:PayloadBudget - $script:PayloadBytes)
    $safeBytes = [System.Text.Encoding]::UTF8.GetBytes($safeText)
    if ($safeBytes.Length -gt $remaining) {
        $builder = New-Object System.Text.StringBuilder
        $used = 0
        foreach ($line in ($safeText -split "`n")) {
            $candidate = $line + "`n"
            $lineBytes = [System.Text.Encoding]::UTF8.GetByteCount($candidate)
            if (($used + $lineBytes) -gt $remaining) { break }
            [void]$builder.Append($candidate)
            $used += $lineBytes
        }
        $safeText = $builder.ToString()
        $safeBytes = [System.Text.Encoding]::UTF8.GetBytes($safeText)
        $script:Truncated = $true
        $script:TruncatedItems.Add($RelativePath)
        Add-Gap $RelativePath 'TRUNCATED' '5 MiB 采样包封顶保护已截断此文件的后续内容。'
    }
    [System.IO.File]::WriteAllBytes($path, $safeBytes)
    $script:PayloadBytes += $safeBytes.Length
    $categoryName = ($RelativePath -split '/')[0]
    $category = switch ($categoryName) {
        'snapshots' { 'snapshot' }
        'logs' { 'log' }
        'diagnostics' { 'diagnostics' }
        'attachments' { 'attachment' }
    }
    $bytes = [System.IO.File]::ReadAllBytes($path)
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try { $hash = ([BitConverter]::ToString($sha.ComputeHash($bytes))).Replace('-', '').ToLowerInvariant() }
    finally { $sha.Dispose() }
    $script:Files.Add([ordered]@{
        path = $RelativePath.Replace('\', '/')
        sizeBytes = $bytes.Length
        sha256 = $hash
        category = $category
        redacted = $true
        optionalIncluded = $false
    })
}

function Convert-StructuredText {
    param([string]$Kind, [string]$Text)
    $safeLines = New-Object System.Collections.Generic.List[string]
    $pendingTouchName = $false
    $seenDisplayIds = @{}
    foreach ($line in ($Text -split "`r?`n")) {
        switch ($Kind) {
            'display' {
                if ($line -match '^\s*Display Devices:\s*(\d+)') {
                    $safeLines.Add("Display Devices: $($Matches[1])")
                    break
                }
                if ($line -match '^\s*Display\s+(\d+):' -or $line -match 'DisplayInfo\{') {
                    $fields = $line
                    $rawName = ''
                    $displayInfoName = [regex]::Match($line, 'DisplayInfo\{"([^"]*)"')
                    if ($displayInfoName.Success) {
                        $rawName = $displayInfoName.Groups[1].Value
                        $fields = $line.Substring($displayInfoName.Index + $displayInfoName.Length)
                    }
                    $displayId = ''
                    if ($fields -match 'displayId\s*[=: ]+\s*(\d+)') { $displayId = $Matches[1] }
                    elseif ($line -match 'Display\s+(\d+):') { $displayId = $Matches[1] }
                    if (-not $displayId) { break }
                    $type = 'UNKNOWN'
                    if ($fields -match 'type\s*[=: ]+\s*([A-Za-z_]+)' -and
                        $Matches[1] -in @('INTERNAL', 'EXTERNAL', 'OVERLAY', 'VIRTUAL', 'UNKNOWN', 'BUILT_IN')) {
                        $type = $Matches[1]
                    }
                    if (-not $rawName -and $fields -match 'name=([^,}]+)') { $rawName = $Matches[1] }
                    $safeName = if ($rawName -match '(?i)(rear|sub.?screen|背屏|副屏)') { 'Rear display' } else { '[REDACTED_NAME]' }
                    $dimensionMatch = [regex]::Match($fields, '(\d+)\s*x\s*(\d+)')
                    $densityMatch = [regex]::Match($fields, 'density(?:Dpi)?\s*[=: ]+\s*(\d+)')
                    if ($dimensionMatch.Success -and $densityMatch.Success -and -not $seenDisplayIds.ContainsKey($displayId)) {
                        $safeLines.Add("Display $displayId`: type=$type, name=$safeName, $($dimensionMatch.Groups[1].Value) x $($dimensionMatch.Groups[2].Value), density $($densityMatch.Groups[1].Value)")
                        $seenDisplayIds[$displayId] = $true
                    }
                }
            }
            'window' {
                if ($line -match '^\s*WINDOW MANAGER DISPLAY CONTENTS') { $safeLines.Add('WINDOW MANAGER DISPLAY CONTENTS'); break }
                if ($line -match '^\s*mDisplayId\s*[=: ]+\s*(\d+)') { $safeLines.Add("mDisplayId=$($Matches[1])"); break }
                if ($line -match '^\s*mCurrentFocus[=:]') { $safeLines.Add('mCurrentFocus=[REDACTED_FOREGROUND_ACTIVITY]'); break }
                if ($line -match '^\s*FocusedWindows:') { $safeLines.Add('FocusedWindows: [REDACTED]'); break }
                if ($line -match '(mFrame|frame|bounds)\s*[=:]\s*') {
                    $fieldName = $Matches[1]
                    $rect = [regex]::Match($line, '\[(-?\d+),\s*(-?\d+)\]\[(-?\d+),\s*(-?\d+)\]')
                    if ($rect.Success) {
                        $safeLines.Add("WindowGeometry $fieldName=$($rect.Groups[1].Value),$($rect.Groups[2].Value),$($rect.Groups[3].Value),$($rect.Groups[4].Value)")
                    }
                    else {
                        $rect = [regex]::Match($line, 'Rect\((-?\d+),\s*(-?\d+)\s*-\s*(-?\d+),\s*(-?\d+)\)')
                        if ($rect.Success) { $safeLines.Add("WindowGeometry $fieldName=$($rect.Groups[1].Value),$($rect.Groups[2].Value),$($rect.Groups[3].Value),$($rect.Groups[4].Value)") }
                    }
                }
            }
            'input' {
                if ($line -match '^\s*Device\s+(\d+):\s*(.*)$') {
                    $safeLines.Add("Device $($Matches[1]): $(Get-SafeTouchName $Matches[2])")
                    break
                }
                if ($line -match 'Viewport[^:]*:\s*displayId\s*[=: ]+\s*(\d+)') {
                    $safeLines.Add("Viewport INTERNAL: displayId=$($Matches[1])")
                    break
                }
                if ($line -match '(ABS_MT_POSITION_[XY]).*min\s*(\d+),\s*max\s*(\d+)') {
                    $safeLines.Add("$($Matches[1]) min $($Matches[2]), max $($Matches[3])")
                    break
                }
                if ($line -match 'INPUT_PROP_DIRECT') { $safeLines.Add('INPUT_PROP_DIRECT') }
            }
            'getevent' {
                if ($line -match '^\s*add device\s+(\d+):') {
                    $pendingTouchName = $true
                    $safeLines.Add("add device $($Matches[1]):")
                    break
                }
                if ($pendingTouchName -and $line -match '^\s*name:\s*"?([^"\r\n]+)') {
                    $safeLines.Add("  name: `"$(Get-SafeTouchName $Matches[1])`"")
                    $pendingTouchName = $false
                    break
                }
                if ($line -match '(ABS_MT_POSITION_[XY]).*min\s*(\d+),\s*max\s*(\d+)') {
                    $safeLines.Add("$($Matches[1]) min $($Matches[2]), max $($Matches[3])")
                    break
                }
                if ($line -match 'INPUT_PROP_DIRECT') { $safeLines.Add('INPUT_PROP_DIRECT') }
            }
            'exit' {
                if ($line -match 'Historical Process Exit') { $safeLines.Add('Historical Process Exit'); break }
                if ($line -match 'top\.zainzh\.rearscreen' -and $line -match '(?:^|\s)reason=(\d+|CRASH|ANR|USER_REQUESTED|LOW_MEMORY|SIGNALED|INITIALIZATION_FAILURE|PERMISSION_CHANGE|EXCESSIVE_RESOURCE_USAGE|USER_STOPPED|DEPENDENCY_DIED|OTHER)') {
                    $reason = $Matches[1]
                    if ($line -match 'subreason=(\d+|[A-Za-z_]+)') { $subreason = $Matches[1] } else { $subreason = '' }
                    if ($line -match 'timestamp=(\d{4}-\d{2}-\d{2}[ T]\d{2}:\d{2}:\d{2}(?:\.\d+)?Z?)') { $timestamp = $Matches[1] } else { $timestamp = '' }
                    $timestamp = $timestamp.Replace(' ', 'T')
                    $safeLines.Add("ReMRSS exit reason=$reason subreason=$subreason timestamp=$timestamp")
                }
            }
        }
    }
    return ($safeLines -join "`n")
}

function Capture-StructuredAdbFile {
    param([string]$RelativePath, [string]$Probe, [string]$Kind, [string[]]$Arguments)
    try {
        $content = Invoke-Adb $Arguments
        Write-RedactedFile $RelativePath (Convert-StructuredText $Kind $content)
    }
    catch {
        Add-Gap $Probe 'COMMAND_FAILED' '无法采集结构化设备信息。'
        Write-RedactedFile $RelativePath ''
    }
}

function Get-Property {
    param([string]$Name)
    try {
        $value = (Invoke-Adb @('shell', 'getprop', $Name)).Trim()
        if ([string]::IsNullOrWhiteSpace($value)) { Add-Gap "getprop $Name" 'EMPTY_VALUE' '设备未提供此属性。' }
        return $value
    }
    catch { Add-Gap "getprop $Name" 'COMMAND_FAILED' '无法读取设备属性。'; return '' }
}

function Test-PackageInstalled {
    param([string]$Package)
    try { return ((Invoke-Adb @('shell', 'pm', 'path', $Package)) -match '^package:') }
    catch { Add-Gap "pm path $Package" 'COMMAND_FAILED' '无法确认此应用是否已安装。'; return $false }
}

function Get-PackageEnabledState {
    param([string]$Package)
    try {
        $disabled = Invoke-Adb @('shell', 'pm', 'list', 'packages', '-d')
        if ($disabled -match "(?m)^package:$([regex]::Escape($Package))$") { return 'disabled' }
        return 'enabled'
    }
    catch { Add-Gap "disabled package status $Package" 'COMMAND_FAILED' '无法确认此应用当前是否启用。'; return 'unknown' }
}

function Test-PackageEnabled {
    param([string]$Package)
    try {
        $enabled = Invoke-Adb @('shell', 'pm', 'list', 'packages', '-e')
        return ($enabled -match "(?m)^package:$([regex]::Escape($Package))$")
    }
    catch {
        Add-Gap "enabled package status $Package" 'COMMAND_FAILED' '无法确认正式版当前是否已启用。'
        return $false
    }
}

function Add-SafeCrashBlock {
    param([System.Collections.Generic.List[string]]$SafeLines, [object]$Crash)
    if (-not $Crash.ourProcess) { return }
    $prefix = "$($Crash.date) $($Crash.time) $($Crash.level) AndroidRuntime:"
    $SafeLines.Add($prefix + ' fatal exception')
    $SafeLines.Add($prefix + ' appProcess=' + $Crash.processName)
    $exception = ''
    $method = ''
    for ($index = $Crash.processLineIndex; $index -lt $Crash.lines.Count; $index++) {
        $blockLine = $Crash.lines[$index]
        if (-not $exception -and $blockLine -match '^([A-Za-z_][\w.$]*(?:Exception|Error))(?::|$)') { $exception = $Matches[1] }
        if (-not $method -and $blockLine -match '^at\s+(top\.zainzh\.rearscreen(?:\.(?:compat|debug|rootdebug|uxdebug))?(?::modruntime)?(?:\.[\w$]+)+\.(?:[\w$]+|<init>))\(') { $method = $Matches[1] }
    }
    if ($exception) { $SafeLines.Add($prefix + ' exception=' + $exception) }
    if ($method) { $SafeLines.Add($prefix + ' stack=' + $method) }
}

function Get-SafeCrashLogcatText {
    param([string]$Text)
    $safeLines = New-Object System.Collections.Generic.List[string]
    $activeCrashes = @{}
    $allowedProcesses = @(
        'top.zainzh.rearscreen', 'top.zainzh.rearscreen.compat', 'top.zainzh.rearscreen.debug',
        'top.zainzh.rearscreen.rootdebug', 'top.zainzh.rearscreen.uxdebug',
        'top.zainzh.rearscreen:modruntime', 'top.zainzh.rearscreen.compat:modruntime',
        'top.zainzh.rearscreen.debug:modruntime', 'top.zainzh.rearscreen.rootdebug:modruntime',
        'top.zainzh.rearscreen.uxdebug:modruntime'
    )
    foreach ($line in ($Text -split "`r?`n")) {
        $threadLine = [regex]::Match($line, '^(\d{2}-\d{2}|\d{4}-\d{2}-\d{2})\s+\d{2}:\d{2}:\d{2}(?:\.\d+)?\s+(\d+)\s+(\d+)\s+([VDIWEAF])\s+([A-Za-z0-9_.-]+)[ \t]*:')
        if (-not $threadLine.Success) { continue }
        $lineDate, $lineTime, $logPid, $tid, $level, $tag = $threadLine.Groups[1].Value, ([regex]::Match($line, '^\S+\s+(\S+)').Groups[1].Value), $threadLine.Groups[2].Value, $threadLine.Groups[3].Value, $threadLine.Groups[4].Value, $threadLine.Groups[5].Value
        $payload = $line.Substring($threadLine.Length).TrimStart()
        if ($tag -ne 'AndroidRuntime') {
            if ($tag -eq 'Shizuku') { $safeLines.Add("$lineDate $lineTime $level Shizuku:") }
            elseif ($tag -in @('DisplayManager', 'WindowManager', 'ActivityTaskManager', 'InputDispatcher')) { $safeLines.Add("$lineDate $lineTime $level ${tag}:") }
            elseif ($tag.StartsWith('ReMRSS', [StringComparison]::Ordinal) -or $tag.StartsWith('MRSS', [StringComparison]::Ordinal) -or
                $tag -eq $script:PackagePrefix -or $tag.StartsWith($script:PackagePrefix + '.', [StringComparison]::Ordinal)) {
                $safeLines.Add("$lineDate $lineTime $level ReMRSS:")
            }
            continue
        }
        if ($payload -match '^FATAL EXCEPTION:') {
            if ($activeCrashes.ContainsKey($logPid)) { Add-SafeCrashBlock $safeLines $activeCrashes[$logPid] }
            $activeCrashes[$logPid] = [ordered]@{
                date = $lineDate; time = $lineTime; level = $level; lines = (New-Object System.Collections.Generic.List[string]);
                processName = ''; ourProcess = $false; processIdentitySeen = $false; processLineIndex = 0
            }
            $activeCrashes[$logPid].lines.Add($payload)
            continue
        }
        if (-not $activeCrashes.ContainsKey($logPid)) { continue }
        $crash = $activeCrashes[$logPid]
        $crash.lines.Add($payload)
        if (-not $crash.processIdentitySeen -and $payload -match '^Process:') {
            $crash.processIdentitySeen = $true
            $crash.processLineIndex = $crash.lines.Count
            if ($payload -match '^Process:\s*([^,]+),\s*PID:\s*(\d+)\s*$') {
                $candidateProcess = $Matches[1].Trim()
                if ($Matches[2] -eq $logPid -and $candidateProcess -cin $allowedProcesses) {
                    $crash.processName = $candidateProcess
                    $crash.ourProcess = $true
                }
            }
        }
    }
    foreach ($crash in $activeCrashes.Values) { Add-SafeCrashBlock $safeLines $crash }
    return ($safeLines -join "`n")
}

function Get-TextDiff {
    param([string[]]$Before, [string[]]$After)
    $prefix = 0
    while ($prefix -lt $Before.Length -and $prefix -lt $After.Length -and $Before[$prefix] -ceq $After[$prefix]) {
        $prefix++
    }
    if ($prefix -eq $Before.Length -and $prefix -eq $After.Length) { return '' }

    $suffix = 0
    while (($Before.Length - $suffix) -gt $prefix -and ($After.Length - $suffix) -gt $prefix -and
        $Before[$Before.Length - $suffix - 1] -ceq $After[$After.Length - $suffix - 1]) {
        $suffix++
    }
    $lines = New-Object System.Collections.Generic.List[string]
    $lines.Add('--- before')
    $lines.Add('+++ after')
    $lines.Add('@@')
    for ($index = $prefix; $index -lt ($Before.Length - $suffix); $index++) { $lines.Add('-' + $Before[$index]) }
    for ($index = $prefix; $index -lt ($After.Length - $suffix); $index++) { $lines.Add('+' + $After[$index]) }
    return ($lines -join "`n")
}

function Get-PackageStateText {
    $lines = New-Object System.Collections.Generic.List[string]
    $packages = @()
    try {
        $packages = (Invoke-Adb @('shell', 'pm', 'list', 'packages') -split "`r?`n") |
            ForEach-Object { $_ -replace '^package:', '' } |
            Where-Object { $_ -match '^top\.zainzh\.rearscreen($|\.)' -or $_ -eq 'moe.shizuku.privileged.api' }
    }
    catch { Add-Gap 'installed package inventory' 'COMMAND_FAILED' '无法读取应用安装状态。' }
    foreach ($required in @('top.zainzh.rearscreen', 'moe.shizuku.privileged.api')) {
        if ($required -notin $packages) { $lines.Add("$required installed=false state=missing") }
    }
    foreach ($package in $packages) {
        $state = Get-PackageEnabledState $package
        $lines.Add("$package installed=true state=$state")
    }
    return ($lines -join "`n")
}

function Get-PrivilegeStateText {
    $lines = New-Object System.Collections.Generic.List[string]
    try {
        if ((Invoke-Adb @('shell', 'service', 'list')) -match '(?i)shizuku') { $lines.Add('Shizuku service=available') }
        else { $lines.Add('Shizuku service=unavailable') }
    }
    catch { Add-Gap 'Shizuku service' 'COMMAND_FAILED' '无法查询 Shizuku 服务状态。' }
    try {
        if ((Invoke-Adb @('shell', 'su', '-c', 'id')) -match 'uid=0') { $lines.Add('Root probe=available') }
        else { $lines.Add('Root probe=unavailable') }
    }
    catch {
        $lines.Add('Root probe=unavailable')
        Add-Gap 'Root availability' 'COMMAND_FAILED' '无法完成只读 Root 状态探测。'
    }
    return ($lines -join "`n")
}

function Capture-SnapshotSet {
    param([string]$Prefix)
    Capture-StructuredAdbFile "snapshots/$Prefix-display.txt" "dumpsys display $Prefix" 'display' @('shell', 'dumpsys', 'display')
    Capture-StructuredAdbFile "snapshots/$Prefix-window-displays.txt" "dumpsys window displays $Prefix" 'window' @('shell', 'dumpsys', 'window', 'displays')
    Capture-StructuredAdbFile "snapshots/$Prefix-input.txt" "dumpsys input $Prefix" 'input' @('shell', 'dumpsys', 'input')
}

function Restore-FormalRelease {
    if ($script:IsolationChanged) {
        try {
            $null = Invoke-Adb @('shell', 'pm', 'enable', $script:FormalPackage)
            if (-not (Test-PackageEnabled $script:FormalPackage)) {
                throw "pm enable did not confirm $script:FormalPackage in pm list packages -e"
            }
            $script:IsolationChanged = $false
            $script:RestoredAfterCapture = $true
            $script:RestoreFailed = $false
            Write-Host '已恢复正式版。'
        }
        catch {
            $script:RestoredAfterCapture = $false
            $script:RestoreFailed = $true
            Write-Warning '无法自动恢复正式版。请重新连接原手机并允许 USB 调试后重试；若仍失败，请在原手机 Android 设置 → 应用中重新启用 ReMRSS。'
        }
    }
}

function Select-CaptureMode {
    Write-Host 'ReMRSS ADB 采集包'
    Write-Host '  1) 一键机型测绘'
    Write-Host '  2) 引导式单次录证'
    Write-Host '  3) 启动崩溃与权限链路'
    $choice = Read-Host '请选择 [1-3]'
    switch ($choice) {
        '1' { return 'probe' }
        '2' { return 'session' }
        '3' { return 'crash' }
        default { throw '无效选择。' }
    }
}

try {
    if ([string]::IsNullOrWhiteSpace($AdbPath)) {
        $localAdb = Join-Path $PSScriptRoot 'platform-tools\adb.exe'
        if (Test-Path -LiteralPath $localAdb) { $AdbPath = $localAdb }
        else { $AdbPath = 'adb.exe' }
    }
    if (-not (Get-Command $AdbPath -ErrorAction SilentlyContinue)) { throw '找不到 adb；请使用随附 platform-tools 或指定 adb。' }
    $DeviceSerial = Get-ReadyDeviceSerial
    if ([string]::IsNullOrWhiteSpace($Mode)) { $Mode = Select-CaptureMode }
    $CaptureMode = switch ($Mode) {
        'probe' { 'DEVICE_PROBE' }
        'session' { 'SESSION_CAPTURE' }
        'crash' { 'CRASH_AND_PRIVILEGE' }
        default { throw "不支持的模式：$Mode" }
    }
    if ([string]::IsNullOrWhiteSpace($Output)) { $Output = (Get-Location).Path }
    $Output = [System.IO.Path]::GetFullPath($Output)
    [System.IO.Directory]::CreateDirectory($Output) | Out-Null
    $stamp = [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssZ')
    $Work = Join-Path $Output "remrss-adb-$stamp-$PID"
    if (Test-Path -LiteralPath $Work) { throw '采集工作目录已存在；请稍后重试，原目录保持不变。' }
    [System.IO.Directory]::CreateDirectory($Work) | Out-Null
    $WorkCreated = $true
    foreach ($directory in @('snapshots', 'logs', 'diagnostics', 'attachments')) {
        [System.IO.Directory]::CreateDirectory((Join-Path $Work $directory)) | Out-Null
    }
    $startedAt = [DateTime]::UtcNow
    if (-not (Test-PinnedDevice)) {
        $DeviceLost = $true
        throw '连接的原设备已不可用。请重新连接原手机并允许 USB 调试；不要连接其他手机代替。若正式版未恢复，请在原手机“设置 → 应用”中重新启用 ReMRSS。'
    }
    $formalInstalled = Test-PackageInstalled $FormalPackage
    $IsolationInstalled = $formalInstalled
    if ($formalInstalled) {
        switch (Get-PackageEnabledState $FormalPackage) {
            'enabled' { $WasEnabledBefore = $true }
            'disabled' { $WasEnabledBefore = $false }
            default { $WasEnabledBefore = $null }
        }
    }

    if ($Mode -eq 'session' -and $formalInstalled -and ($WasEnabledBefore -eq $true)) {
        if (-not $Yes) {
            $confirmation = Read-Host '录证将临时停用正式版，并在结束后恢复，是否继续？[y/N]'
            if ($confirmation -notin @('y', 'Y', 'yes', 'YES')) { throw '已取消录证，正式版未更改。' }
        }
        try {
            # Arm finally before the state-changing command; if adb is interrupted
            # after Android applies it, cleanup still attempts pm enable.
            $IsolationChanged = $true
            $null = Invoke-Adb @('shell', 'pm', 'disable-user', '--user', '0', $FormalPackage)
            if ((Get-PackageEnabledState $FormalPackage) -eq 'disabled') {
                $IsolationApplied = $true
                $IsolationMode = 'PM_DISABLE_USER'
                Write-Host '录证期间已临时隔离正式版。'
            }
            else {
                $IsolationMode = 'CONFLICT_WARN_ONLY'
                Add-Gap 'formal release isolation' 'STATE_UNCONFIRMED' 'pm disable-user 已成功返回，但未能确认正式版处于停用状态。'
            }
        }
        catch {
            $IsolationMode = 'CONFLICT_WARN_ONLY'
            Add-Gap 'formal release isolation' 'COMMAND_FAILED' '无法确认正式版隔离状态；采集结束后仍会尝试恢复。'
        }
    }
    elseif ($Mode -eq 'session' -and $formalInstalled) { $IsolationMode = 'CONFLICT_WARN_ONLY' }

    $device = [ordered]@{
        manufacturer = Get-Property 'ro.product.manufacturer'
        brand = Get-Property 'ro.product.brand'
        model = Get-Property 'ro.product.model'
        device = Get-Property 'ro.product.device'
        marketName = Get-Property 'ro.product.name'
        sdkInt = 0
        release = Get-Property 'ro.build.version.release'
        miuiVersion = Get-Property 'ro.miui.ui.version.name'
        buildDisplay = Get-Property 'ro.build.display.id'
        fingerprintHash = ''
    }
    $sdkText = Get-Property 'ro.build.version.sdk'
    if ($sdkText -match '^\d+$') { $device.sdkInt = [int]$sdkText }
    $fingerprint = Get-Property 'ro.build.fingerprint'
    $fingerprintBytes = [System.Text.Encoding]::UTF8.GetBytes($fingerprint)
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try { $device.fingerprintHash = ([BitConverter]::ToString($sha.ComputeHash($fingerprintBytes))).Replace('-', '').ToLowerInvariant() }
    finally { $sha.Dispose() }

    switch ($Mode) {
        'probe' {
            $properties = @(
                "manufacturer=$($device.manufacturer)", "brand=$($device.brand)", "model=$($device.model)",
                "device=$($device.device)", "marketName=$($device.marketName)", "sdkInt=$($device.sdkInt)",
                "release=$($device.release)", "miuiVersion=$($device.miuiVersion)", "buildDisplay=$($device.buildDisplay)",
                "fingerprintHash=$($device.fingerprintHash)"
            ) -join "`n"
            Write-RedactedFile 'snapshots/device-properties.txt' $properties
            Capture-SnapshotSet 'probe'
            Capture-StructuredAdbFile 'snapshots/getevent.txt' 'getevent -pl' 'getevent' @('shell', 'getevent', '-pl')
            Write-RedactedFile 'snapshots/package-state.txt' (Get-PackageStateText)
            Write-RedactedFile 'snapshots/privilege-state.txt' (Get-PrivilegeStateText)
        }
        'session' {
            Capture-SnapshotSet 'before'
            Capture-StructuredAdbFile 'snapshots/getevent.txt' 'getevent -pl session' 'getevent' @('shell', 'getevent', '-pl')
            $logcatBaseline = ''
            try {
                $baselineLine = Invoke-Adb @('logcat', '-t', '1', '-v', 'threadtime')
                if ($baselineLine -match '^(\S+\s+\S+)') { $logcatBaseline = $Matches[1] }
            }
            catch { Add-Gap 'logcat baseline' 'COMMAND_FAILED' '无法读取录证开始时的日志时间标记。' }
            if ([string]::IsNullOrWhiteSpace($logcatBaseline)) {
                Add-Gap 'logcat baseline' 'UNAVAILABLE' '无法读取录证开始时的 logcat 时间标记；最终日志可能包含较早记录。'
            }
            Write-Host '请现在复现一次问题；完成后按回车结束本次录证。'
            [void](Read-Host)
            if (-not (Test-PinnedDevice)) {
                $DeviceLost = $true
                throw '连接的原设备已不可用。请重新连接原手机并允许 USB 调试；不要连接其他手机代替。若正式版未恢复，请在原手机“设置 → 应用”中重新启用 ReMRSS。'
            }
            Capture-SnapshotSet 'after'
            try {
                if ([string]::IsNullOrWhiteSpace($logcatBaseline)) {
                    $raw = Invoke-Adb @('logcat', '-d', '-v', 'threadtime')
                }
                else {
                    $raw = Invoke-Adb @('logcat', '-d', '-v', 'threadtime', '-T', $logcatBaseline)
                }
                $filtered = $raw -split "`r?`n" | Where-Object { Test-AllowedLogcatLine $_ } | ForEach-Object { Get-LogcatSummary $_ } | Where-Object { $_ }
                Write-RedactedFile 'logs/filtered-logcat.txt' ($filtered -join "`n")
            }
            catch { Add-Gap 'session logcat' 'COMMAND_FAILED' '无法读取复现时间窗内的日志。'; Write-RedactedFile 'logs/filtered-logcat.txt' '' }
            foreach ($pair in @(
                @('display', 'display'),
                @('window-displays', 'window'),
                @('input', 'input')
            )) {
                $before = [System.IO.File]::ReadAllLines((Join-Path $Work "snapshots/before-$($pair[0]).txt"))
                $after = [System.IO.File]::ReadAllLines((Join-Path $Work "snapshots/after-$($pair[0]).txt"))
                $diff = Get-TextDiff $before $after
                Write-RedactedFile "diagnostics/$($pair[1])-diff.txt" $diff
            }
        }
        'crash' {
            try {
                $rawCrash = Invoke-Adb @('logcat', '-b', 'crash', '-d', '-v', 'threadtime')
                $filteredCrash = Get-SafeCrashLogcatText $rawCrash
                Write-RedactedFile 'logs/crash-logcat.txt' $filteredCrash -AllowRelevantRuntime
            }
            catch {
                Add-Gap 'logcat crash buffer' 'COMMAND_FAILED' '无法读取 ReMRSS 崩溃记录。'
                Write-RedactedFile 'logs/crash-logcat.txt' ''
            }
            Capture-StructuredAdbFile 'diagnostics/exit-info.txt' 'dumpsys activity exit-info' 'exit' @('shell', 'dumpsys', 'activity', 'exit-info')
            Write-RedactedFile 'snapshots/package-state.txt' (Get-PackageStateText)
            Write-RedactedFile 'diagnostics/privilege-state.txt' (Get-PrivilegeStateText)
        }
    }

    Restore-FormalRelease
    if ($RestoreFailed) { throw '无法确认正式版已恢复启用，采集操作失败。' }
    if (-not (Test-PinnedDevice)) {
        $DeviceLost = $true
        throw '连接的原设备已不可用。采集未完成；请重新连接原手机并允许 USB 调试后重试。'
    }
    $endedAt = [DateTime]::UtcNow
    $inventory = @($Files.ToArray())
    $manifest = [ordered]@{
        schemaVersion = 1
        captureSource = 'L3_ADB_TOOL'
        captureMode = $CaptureMode
        timeWindow = [ordered]@{
            startedAtUtc = $startedAt.ToString('yyyy-MM-ddTHH:mm:ssZ')
            endedAtUtc = $endedAt.ToString('yyyy-MM-ddTHH:mm:ssZ')
            durationMs = [int64](($endedAt - $startedAt).TotalMilliseconds)
            autoStopped = $false
            stopReason = 'USER_STOPPED'
        }
        app = [ordered]@{ packageName = 'L3_ADB_TOOL'; versionName = '1.0'; versionCode = 1; buildType = 'ADB_COLLECTOR'; uriScheme = 'none' }
        device = $device
        releaseIsolation = [ordered]@{
            formalPackageName = $FormalPackage
            installed = [bool]$IsolationInstalled
            isolated = [bool]$IsolationApplied
            wasEnabledBefore = $WasEnabledBefore
            restoredAfterCapture = $RestoredAfterCapture
            mode = $IsolationMode
        }
        activeOverrides = @()
        files = $inventory
        redaction = [ordered]@{ policyVersion = 1; appliedRules = $RedactionRules; redactedCounts = @{} }
        truncation = [ordered]@{ truncated = [bool]$Truncated; limitBytes = 5242880; actualBytes = [int64]$PayloadBytes; droppedItems = @($TruncatedItems.ToArray()) }
        knownGaps = @($KnownGaps.ToArray())
        correlatedOperationIds = @()
    }
    $manifestPath = Join-Path $Work 'manifest.json'
    $manifestJson = $manifest | ConvertTo-Json -Depth 12
    [System.IO.File]::WriteAllText($manifestPath, $manifestJson + "`n", (New-Object System.Text.UTF8Encoding($false)))
    if ($Files.Count -eq 0) { throw '没有可打包的结构化采样文件，采集未完成。' }
    $ArchivePath = Join-Path $Output ("remrss-adb-$Mode-$stamp-$PID.zip")
    if (Test-Path -LiteralPath $ArchivePath) { throw '目标 ZIP 已存在；请稍后重试，原文件保持不变。' }
    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::Open($ArchivePath, [System.IO.Compression.ZipArchiveMode]::Create)
    $ArchiveCreated = $true
    try {
        $entryNames = @('manifest.json') + @($Files | ForEach-Object { $_.path })
        foreach ($entryName in $entryNames) {
            $sourcePath = Join-Path $Work $entryName.Replace('/', '\')
            if (-not (Test-Path -LiteralPath $sourcePath -PathType Leaf)) { throw '安全采样清单中的文件缺失，未完成打包。' }
            [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
                $zip, $sourcePath, $entryName.Replace('\', '/'), [System.IO.Compression.CompressionLevel]::Optimal
            ) | Out-Null
        }
    }
    finally { $zip.Dispose() }
    $BundleComplete = $true
    $ArchivePath = [System.IO.Path]::GetFullPath($ArchivePath)
    Write-Host "`n联调采样包已生成：$ArchivePath"
    Write-Host '文件清单（files）：'
    Write-Host '  manifest.json'
    $Files | ForEach-Object { Write-Host ('  ' + $_.path) }
    Write-Host '脱敏摘要：统一规则已应用（通知正文、剪贴板、第三方日志、账号与设备标识均已过滤）；自动上传：否。'
    Write-Host '请手动检查文件清单后，通过你选择的私密渠道发送给维护者。'
}
catch {
    $message = $_.Exception.Message
    if ($message -match '^(需要恰好连接一台已就绪的 Android 设备|无法读取 ADB 设备列表|连接的原设备已不可用|已取消录证|目标 ZIP 已存在|采集工作目录已存在)') {
        [Console]::Error.WriteLine($message)
    }
    else { [Console]::Error.WriteLine('采集未完成。请检查设备连接、授权和输出目录，然后重试。') }
    exit 1
}
finally {
    Restore-FormalRelease
    if ($ArchiveCreated -and -not $BundleComplete -and $ArchivePath -and (Test-Path -LiteralPath $ArchivePath)) { Remove-Item -LiteralPath $ArchivePath -Force }
    if ($WorkCreated -and $Work -and (Test-Path -LiteralPath $Work)) { Remove-Item -LiteralPath $Work -Recurse -Force }
}
