[CmdletBinding()]
param(
    [ValidateSet('', 'probe', 'session', 'crash')]
    [string]$Mode = '',
    [string]$Output = '',
    [string]$AdbPath = '',
    [switch]$Yes
)

$ErrorActionPreference = 'Stop'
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

function Invoke-Adb {
    param([string[]]$Arguments)
    $result = @(& $script:AdbPath @Arguments 2>&1)
    if ($LASTEXITCODE -ne 0) {
        throw "adb $($Arguments -join ' ') failed with exit code $LASTEXITCODE"
    }
    return ($result -join "`n")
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
        $tag -in @('DisplayManager', 'WindowManager', 'ActivityTaskManager', 'InputDispatcher', 'AndroidRuntime', 'Shizuku') -or
        $tag.StartsWith('ReMRSS', [StringComparison]::Ordinal) -or
        $tag.StartsWith('MRSS', [StringComparison]::Ordinal) -or
        $tag -eq $script:PackagePrefix -or $tag.StartsWith($script:PackagePrefix + '.', [StringComparison]::Ordinal)
    )
}

function Redact-Text {
    param([string]$Text)
    $lines = New-Object System.Collections.Generic.List[string]
    foreach ($line in ($Text -split "`r?`n")) {
        if ($line -match '(?i)(authorization|bearer)\s*[:= ]') { continue }
        if ($line -match '(?i)(android\.(text|bigText|subText|title|summaryText)|tickerText|Notification.*(title|text|content)|mPrimaryClip|ClipData|clipboard(Content|Text)?)') {
            continue
        }
        if ($line -match '(?i)(ro\.(boot\.)?serialno|ro\.ril\.oem\.sno|serial(number)?|android_id|ssa_id|cookie|set-cookie)\s*[:=]') {
            continue
        }
        if ($line -match '^\S+\s+\S+\s+\d+\s+\d+\s+[VDIWEAF]\s+[^:]+:' -and -not (Test-AllowedLogcatLine $line)) { continue }
        $line = [regex]::Replace($line, '(?i)(Bearer\s+)[^\s,;}]+', '$1[REDACTED_TOKEN]')
        $line = [regex]::Replace($line, '(?i)((access_token|refresh_token|token|password|passwd)["\s]*[:=]["\s]*)[^\s,;}]+', '$1[REDACTED_CREDENTIAL]')
        $line = [regex]::Replace($line, '[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}', '[REDACTED_EMAIL]', 'IgnoreCase')
        $line = [regex]::Replace($line, '(?<!\w)(?:\+\d{1,3}[ -]?)?(?:\d[ -]?){9,14}\d(?!\w)', '[REDACTED_PHONE]')
        $line = [regex]::Replace($line, '(?i)\b(?:imei|meid)\s*[:=]?\s*[0-9a-f-]{14,18}\b', '[REDACTED_DEVICE_ID]')
        $line = [regex]::Replace($line, '(?i)(account\s*\{\s*name|account(Name|_name)|user(Name|_name)|username)["\s]*[:=]["\s]*([^,}]+)', '$1=[REDACTED_ACCOUNT]')
        $line = [regex]::Replace($line, '(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}', '[REDACTED_MAC]')
        $line = [regex]::Replace($line, '\b[a-fA-F0-9]{14}\b', '[REDACTED_DEVICE_ID]')
        $line = [regex]::Replace($line, '\b\d{15}\b', '[REDACTED_DEVICE_ID]')
        $lines.Add($line)
    }
    return ($lines -join "`n")
}

function Write-RedactedFile {
    param([string]$RelativePath, [string]$Content)
    $path = Join-Path $script:Work $RelativePath
    $directory = Split-Path -Parent $path
    New-Item -ItemType Directory -Force -Path $directory | Out-Null
    $safeText = Redact-Text $Content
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

function Capture-AdbFile {
    param([string]$RelativePath, [string]$Probe, [string[]]$Arguments)
    try {
        $content = Invoke-Adb $Arguments
        Write-RedactedFile $RelativePath $content
    }
    catch {
        Add-Gap $Probe 'COMMAND_FAILED' $_.Exception.Message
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
    catch { Add-Gap "getprop $Name" 'COMMAND_FAILED' $_.Exception.Message; return '' }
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

function Get-CrashLogcatText {
    param([string]$Text)
    $result = New-Object System.Collections.Generic.List[string]
    $block = New-Object System.Collections.Generic.List[string]
    $blockRelevant = $false
    foreach ($line in ($Text -split "`r?`n")) {
        if ($line -notmatch '^\S+\s+\S+\s+\d+\s+\d+\s+[VDIWEAF]\s+([^:]+):') { continue }
        $tag = $Matches[1].Trim()
        $relevant = $line -match '(?i)top\.zainzh\.rearscreen|ReMRSS|Shizuku'
        if ($tag -eq 'AndroidRuntime') {
            if ($line -match 'AndroidRuntime:\s*FATAL EXCEPTION') {
                if ($block.Count -gt 0 -and $blockRelevant) { $result.AddRange($block) }
                $block.Clear()
                $block.Add($line)
                $blockRelevant = $relevant
            }
            elseif ($block.Count -gt 0) {
                $block.Add($line)
                if ($relevant) { $blockRelevant = $true }
            }
            elseif ($relevant) {
                $result.Add($line)
            }
            continue
        }
        if ($tag -eq 'Shizuku' -or $tag.StartsWith('ReMRSS', [StringComparison]::Ordinal) -or
            $tag.StartsWith('MRSS', [StringComparison]::Ordinal) -or
            $tag -eq $script:PackagePrefix -or $tag.StartsWith($script:PackagePrefix + '.', [StringComparison]::Ordinal)) {
            $result.Add($line)
        }
    }
    if ($block.Count -gt 0 -and $blockRelevant) { $result.AddRange($block) }
    return ($result -join "`n")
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
    catch { Add-Gap 'installed package inventory' 'COMMAND_FAILED' $_.Exception.Message }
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
    catch { Add-Gap 'Shizuku service' 'COMMAND_FAILED' $_.Exception.Message }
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
    Capture-AdbFile "snapshots/$Prefix-display.txt" "dumpsys display $Prefix" @('shell', 'dumpsys', 'display')
    Capture-AdbFile "snapshots/$Prefix-window-displays.txt" "dumpsys window displays $Prefix" @('shell', 'dumpsys', 'window', 'displays')
    Capture-AdbFile "snapshots/$Prefix-input.txt" "dumpsys input $Prefix" @('shell', 'dumpsys', 'input')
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
            Write-Warning "无法自动恢复正式版；请到 Android 系统设置 → 应用中启用 $script:FormalPackage。"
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
        if (Test-Path $localAdb) { $AdbPath = $localAdb }
        else { $AdbPath = 'adb.exe' }
    }
    if (-not (Get-Command $AdbPath -ErrorAction SilentlyContinue)) { throw "找不到 adb：$AdbPath" }
    if ([string]::IsNullOrWhiteSpace($Mode)) { $Mode = Select-CaptureMode }
    $CaptureMode = switch ($Mode) {
        'probe' { 'DEVICE_PROBE' }
        'session' { 'SESSION_CAPTURE' }
        'crash' { 'CRASH_AND_PRIVILEGE' }
        default { throw "不支持的模式：$Mode" }
    }
    if ([string]::IsNullOrWhiteSpace($Output)) { $Output = (Get-Location).Path }
    $Output = [System.IO.Path]::GetFullPath($Output)
    New-Item -ItemType Directory -Force -Path $Output | Out-Null
    $stamp = [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssZ')
    $Work = Join-Path $Output "remrss-adb-$stamp-$PID"
    foreach ($directory in @('snapshots', 'logs', 'diagnostics', 'attachments')) {
        New-Item -ItemType Directory -Force -Path (Join-Path $Work $directory) | Out-Null
    }
    $startedAt = [DateTime]::UtcNow
    try {
        if ((Invoke-Adb @('get-state')).Trim() -ne 'device') {
            Add-Gap 'ADB device connection' 'UNAVAILABLE' '当前没有可用的 ADB 设备；能够采集的字段可能不完整。'
        }
    }
    catch { Add-Gap 'ADB device connection' 'UNAVAILABLE' '当前没有可用的 ADB 设备；能够采集的字段可能不完整。' }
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
            Add-Gap 'formal release isolation' 'COMMAND_FAILED' $_.Exception.Message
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
            Capture-AdbFile 'snapshots/getevent.txt' 'getevent -pl' @('shell', 'getevent', '-pl')
            Write-RedactedFile 'snapshots/package-state.txt' (Get-PackageStateText)
            Write-RedactedFile 'snapshots/privilege-state.txt' (Get-PrivilegeStateText)
        }
        'session' {
            Capture-SnapshotSet 'before'
            Capture-AdbFile 'snapshots/getevent.txt' 'getevent -pl session' @('shell', 'getevent', '-pl')
            $logcatBaseline = ''
            try {
                $baselineLine = Invoke-Adb @('logcat', '-t', '1', '-v', 'threadtime')
                if ($baselineLine -match '^(\S+\s+\S+)') { $logcatBaseline = $Matches[1] }
            }
            catch { Add-Gap 'logcat baseline' 'COMMAND_FAILED' $_.Exception.Message }
            if ([string]::IsNullOrWhiteSpace($logcatBaseline)) {
                Add-Gap 'logcat baseline' 'UNAVAILABLE' '无法读取录证开始时的 logcat 时间标记；最终日志可能包含较早记录。'
            }
            Write-Host '请现在复现一次问题；完成后按回车结束本次录证。'
            [void](Read-Host)
            Capture-SnapshotSet 'after'
            try {
                if ([string]::IsNullOrWhiteSpace($logcatBaseline)) {
                    $raw = Invoke-Adb @('logcat', '-d', '-v', 'threadtime')
                }
                else {
                    $raw = Invoke-Adb @('logcat', '-d', '-v', 'threadtime', '-T', $logcatBaseline)
                }
                $filtered = $raw -split "`r?`n" | Where-Object { Test-AllowedLogcatLine $_ }
                Write-RedactedFile 'logs/filtered-logcat.txt' ($filtered -join "`n")
            }
            catch { Add-Gap 'session logcat' 'COMMAND_FAILED' $_.Exception.Message; Write-RedactedFile 'logs/filtered-logcat.txt' '' }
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
            Capture-AdbFile 'logs/crash-logcat.txt' 'logcat crash buffer' @('logcat', '-b', 'crash', '-d', '-v', 'threadtime')
            $crashPath = Join-Path $Work 'logs/crash-logcat.txt'
            $filteredCrash = Get-CrashLogcatText ([System.IO.File]::ReadAllText($crashPath))
            $null = $Files.Remove(($Files | Where-Object { $_.path -eq 'logs/crash-logcat.txt' } | Select-Object -First 1))
            Write-RedactedFile 'logs/crash-logcat.txt' $filteredCrash
            Capture-AdbFile 'diagnostics/exit-info.txt' 'dumpsys activity exit-info' @('shell', 'dumpsys', 'activity', 'exit-info')
            $exitPath = Join-Path $Work 'diagnostics/exit-info.txt'
            $exitLines = Get-Content $exitPath | Where-Object { $_ -match '(?i)(Historical Process Exit|top\.zainzh\.rearscreen)' }
            $null = $Files.Remove(($Files | Where-Object { $_.path -eq 'diagnostics/exit-info.txt' } | Select-Object -First 1))
            Write-RedactedFile 'diagnostics/exit-info.txt' ($exitLines -join "`n")
            Write-RedactedFile 'snapshots/package-state.txt' (Get-PackageStateText)
            Write-RedactedFile 'diagnostics/privilege-state.txt' (Get-PrivilegeStateText)
        }
    }

    Restore-FormalRelease
    if ($RestoreFailed) { throw '无法确认正式版已恢复启用，采集操作失败。' }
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
    $ArchivePath = Join-Path $Output ("remrss-adb-$Mode-$stamp-$PID.zip")
    Compress-Archive -Path (Join-Path $Work '*') -DestinationPath $ArchivePath -Force
    $ArchivePath = [System.IO.Path]::GetFullPath($ArchivePath)
    Write-Host "`n联调采样包已生成：$ArchivePath"
    Write-Host '文件清单（files）：'
    Get-ChildItem -File -Recurse $Work | ForEach-Object { Write-Host ('  ' + $_.FullName.Substring($Work.Length + 1)) }
    Write-Host '脱敏摘要：统一规则已应用（通知正文、剪贴板、第三方日志、账号与设备标识均已过滤）；自动上传：否。'
    Write-Host '请手动检查文件清单后，通过你选择的私密渠道发送给维护者。'
}
catch {
    Write-Error $_.Exception.Message
    exit 1
}
finally {
    Restore-FormalRelease
    if ($Work -and (Test-Path $Work)) { Remove-Item -Recurse -Force $Work }
}
