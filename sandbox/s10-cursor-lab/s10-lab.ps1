param(
    [Parameter(Mandatory=$true)][string]$Serial,
    [Parameter(Mandatory=$true)][ValidateSet("Prepare","Enable","Check","Test","Disable")][string]$Stage,
    [ValidateSet("Magenta","Cyan")][string]$Design = "Magenta",
    [long]$RunId = 0
)
$ErrorActionPreference = "Stop"
$pkg = "com.alroy.pointify.s10lab"
$key = "pointify_s10_lab_mode"
$cli = "sh /data/adb/modules/zygisk_vector/cli"
function Device([string[]]$Arguments) {
    & adb -s $Serial @Arguments
    if ($LASTEXITCODE -ne 0) { throw "ADB failed: $($Arguments[0])" }
}
function Root([string]$Command) { Device -Arguments @("shell","su","-c",$Command) }
function LabLogs([string]$PidValue) {
    if ($PidValue -notmatch "^\d+$") { throw "Invalid system_server PID" }
    $lines = Root "cat /data/adb/lspd/log/modules_* /data/adb/lspd/log/verbose_*"
    $lines | Where-Object { $_ -match "PointifyS10Lab" -and $_ -match ":\s*${PidValue}:\s*\d+\s" }
    Device -Arguments @("logcat","-b","main","-b","system","-d","--pid=$PidValue","-s","PointifyS10Lab:V")
}
$state = (Device -Arguments @("get-state") | Out-String).Trim()
if ($state -ne "device") { throw "Device not ready" }
$fingerprint = (Device -Arguments @("shell","getprop","ro.build.fingerprint") | Out-String).Trim()
if ($fingerprint -ne "samsung/beyond1ltexx/beyond1:12/SP1A.210812.016/G973FXXSGHWC1:user/release-keys") { throw "Wrong firmware: refusing test" }
if ((Device -Arguments @("shell","getenforce") | Out-String).Trim() -ne "Enforcing") { throw "SELinux not enforcing" }
if ((Root "id -u" | Out-String).Trim() -ne "0") { throw "Root unavailable" }
switch ($Stage) {
    "Prepare" {
        if ($RunId -le 0) { throw "Supply the verified 0.3 workflow run ID" }
        $enabled = Root "$cli modules ls -e" | Out-String
        if ($enabled -match [regex]::Escape($pkg)) { throw "Disable the previous lab before installing a new candidate" }
        $dir = Join-Path $env:TEMP ("Pointify-S10-" + [guid]::NewGuid())
        try {
            & gh run download $RunId --repo alroy214/Pointify --name Pointify-S10-CursorLab-0.3 --dir $dir
            if ($LASTEXITCODE -ne 0) { throw "Download failed" }
            $apk = Get-ChildItem $dir -Recurse -Filter "Pointify-S10-CursorLab-0.3.apk" | Select-Object -First 1
            $sums = Get-ChildItem $dir -Recurse -Filter "SHA256SUMS.txt" | Select-Object -First 1
            if (!$apk -or !$sums) { throw "Artifact incomplete" }
            $expected = ((Get-Content $sums.FullName | Select-Object -First 1) -split "\s+")[0]
            if ($expected -notmatch "^[a-fA-F0-9]{64}$" -or (Get-FileHash $apk.FullName -Algorithm SHA256).Hash -ne $expected) { throw "Checksum mismatch" }
            Device -Arguments @("install","-r",$apk.FullName)
            Root "$cli modules ls"
            Write-Host "Installed only. Do not enable until recovery route is ready."
        } finally { if (Test-Path $dir) { Remove-Item $dir -Recurse -Force } }
    }
    "Enable" {
        if ((Read-Host "Confirm recovery access prepared; type ENABLE-S10") -ne "ENABLE-S10") { throw "Cancelled" }
        Device -Arguments @("shell","settings","delete","global",$key)
        Root "$cli scope set $pkg system/0"
        $scope = Root "$cli scope ls $pkg" | Out-String
        if ($scope -notmatch "(?m)^\s*system\s+0\s*$") { throw "Expected system/0 scope not verified" }
        Root "$cli modules enable $pkg"
        $enabled = Root "$cli modules ls -e" | Out-String
        if ($enabled -notmatch [regex]::Escape($pkg)) { throw "Enable not verified" }
        Write-Host "Enabled. When ready, use adb -s $Serial reboot recovery (Magisk recovery boot); no automatic reboot."
    }
    "Check" {
        $currentPid = (Device -Arguments @("shell","pidof","system_server") | Out-String).Trim()
        Write-Host "system_server PID: $currentPid"
        Device -Arguments @("shell","getprop","sys.boot_completed")
        Root "$cli modules ls -e"
        LabLogs $currentPid
    }
    "Test" {
        $before = (Device -Arguments @("shell","pidof","system_server") | Out-String).Trim()
        $logs = LabLogs $before | Out-String
        if ($logs -notmatch "LAB_0_3 SYSTEM_SERVER_STARTING") { throw "Current-boot v0.3 marker missing; use Check" }
        if ($logs -notmatch "CONTROL_READY" -or $logs -notmatch "HOOK_INSTALLED" -or $logs -match "HOOK_INSTALL_FAILED|CONTROL_INIT_FAILED") { throw "Hook not verified; use Check" }
        if (!$before) { throw "No system_server PID" }
        $mode = if ($Design -eq "Magenta") { "1" } else { "2" }
        try {
            Device -Arguments @("shell","settings","put","global",$key,$mode)
            Write-Host "Move physical mouse in Android Settings. Observe cursor now. Press Enter to restore (lab also attempts timed restore)."
            Read-Host | Out-Null
        } finally {
            Device -Arguments @("shell","settings","put","global",$key,"0")
            Device -Arguments @("shell","settings","delete","global",$key)
        }
        $after = (Device -Arguments @("shell","pidof","system_server") | Out-String).Trim()
        if ($before -ne $after) { throw "system_server PID changed" }
        Device -Arguments @("shell","getenforce")
        LabLogs $after
        Write-Host "Visual cursor and restoration must be verified by operator. No automated pass claimed."
    }
    "Disable" {
        Device -Arguments @("shell","settings","put","global",$key,"0")
        Device -Arguments @("shell","settings","delete","global",$key)
        Root "$cli modules disable $pkg"
        $enabled = Root "$cli modules ls -e" | Out-String
        if ($enabled -match [regex]::Escape($pkg)) { throw "Still enabled" }
        Write-Host "Disabled. When ready, use adb -s $Serial reboot recovery; verify stock pointer, then uninstall if desired."
    }
}
