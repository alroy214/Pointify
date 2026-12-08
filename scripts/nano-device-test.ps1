[CmdletBinding()]
param(
    [ValidatePattern('^[0-9]+$')][string]$RunId,
    [string]$Serial,
    [ValidateSet('optimized','debug')][string]$Variant = 'optimized',
    [string]$SdkRoot,
    [switch]$SelfTest
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$repo = 'alroy214/Pointify'
$package = 'com.alroy.pointify.nanosandbox'
$pin = '5ed9ec9592fec30042bae9b576120d7052b0acdf487f5d33d40b97830fe440fa'

function Get-Candidate([string]$Text) {
    if ($Text -cnotmatch '^Shape:\s*(Arrow|ClassicArrow|SlimArrow|LinkHand|TextBeam|Dot|Diamond|Ring|Cross|Triangle|ModernDex)\s+Fill:\s*#([0-9A-Fa-f]{6})\s+Outline:\s*#([0-9A-Fa-f]{6})\s+Size:\s*([0-9]+[.,][0-9]+)\s*dp\s+Stroke:\s*([0-9]+[.,][0-9]+)\s*dp\s+Opacity:\s*([0-9]+[.,][0-9]+)\s*$') { return $null }
    $m = $Matches.Clone()
    $n = @(4,5,6 | ForEach-Object { [double]::Parse($m[$_].Replace(',','.'), [Globalization.CultureInfo]::InvariantCulture) })
    if ($n[0] -lt 16 -or $n[0] -gt 64 -or $n[1] -lt 0 -or $n[1] -gt 4 -or $n[2] -lt 0.1 -or $n[2] -gt 1) { return $null }
    [ordered]@{ shape=$m[1]; fill=$m[2]; outline=$m[3]; sizeDp=$n[0]; strokeDp=$n[1]; opacity=$n[2] }
}
function Get-AppNodes([string]$Xml) {
    [xml]$doc = $Xml
    @($doc.SelectNodes("//node[@package='$package']"))
}
function Get-Status($Nodes) {
    foreach ($node in $Nodes) {
        $t = [string]$node.GetAttribute('text')
        if ($t -match '^(Ready\s+.|Nano request failed\.|No valid candidate\.|Checking Gemini Nano|Model download required\.|Model downloading|Downloaded |Generating locally|Cancelled\.|.*Gemini Nano is unavailable)') { return $t }
    }
    return ''
}
function Assert-Test([bool]$Condition,[string]$Label) {
    if (-not $Condition) { throw "Self-test failed: $Label" }
}
if ($SelfTest) {
    $valid = 'Shape: Arrow Fill: #FF0000 Outline: #FFFFFF Size: 32.0 dp Stroke: 2.0 dp Opacity: 0.90'
    Assert-Test ($null -ne (Get-Candidate $valid)) 'valid summary'
    Assert-Test ($null -eq (Get-Candidate ($valid -replace '32.0','99.0'))) 'invalid size'
    Assert-Test ($null -eq (Get-Candidate ($valid -replace 'Arrow','Unknown'))) 'invalid shape'
    Assert-Test ($null -eq (Get-Candidate ($valid -replace '0.90','0.00'))) 'invalid opacity'
    Assert-Test ($null -ne (Get-Candidate ($valid -replace '32.0','32,0'))) 'localized decimal'
    $nodes = @(Get-AppNodes '<hierarchy><node package="other.app" text="Ready X"/><node package="com.alroy.pointify.nanosandbox" text="Nano request failed. Stage: INITIALIZE"/></hierarchy>')
    Assert-Test ($nodes.Count -eq 1) 'package isolation'
    Assert-Test ((Get-Status $nodes) -like 'Nano request failed.*') 'failure detection'
    Assert-Test (@(Get-AppNodes '<hierarchy><node package="other.app" text="Ready X"/></hierarchy>').Count -eq 0) 'no foreign UI nodes'
    Write-Host 'Self-tests passed.'
    return
}

function Invoke-Native([string]$Exe,[string[]]$Arguments) {
    $output = & $Exe @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "$([IO.Path]::GetFileName($Exe)) failed (exit $LASTEXITCODE): $($output -join ' ')" }
    return ($output -join [Environment]::NewLine)
}
function Get-GhJson([string]$Endpoint) {
    Invoke-Native $script:gh @('api',$Endpoint) | ConvertFrom-Json
}
function Get-Artifact([string]$Id,[string]$Destination) {
    if ($Id -notmatch '^[0-9]+$') { throw 'Invalid artifact ID' }
    $psi = New-Object Diagnostics.ProcessStartInfo
    $psi.FileName = $script:gh
    $psi.Arguments = "api repos/$repo/actions/artifacts/$Id/zip"
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $p = [Diagnostics.Process]::Start($psi)
    $errTask = $p.StandardError.ReadToEndAsync()
    $stream = [IO.File]::Create($Destination)
    try { $p.StandardOutput.BaseStream.CopyTo($stream) } finally { $stream.Dispose() }
    $p.WaitForExit()
    $err = $errTask.GetAwaiter().GetResult()
    if ($p.ExitCode -ne 0) { throw "Artifact download failed: $err" }
    $p.Dispose()
}
function Unwrap-Artifact([string]$Source,[string]$Name,[string]$Destination,[bool]$IsApk) {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = $null
    try { $zip = [IO.Compression.ZipFile]::OpenRead($Source) } catch [IO.InvalidDataException] {}
    if ($null -eq $zip) {
        if ($IsApk) { throw 'Downloaded APK is not a ZIP container' }
        Copy-Item -LiteralPath $Source -Destination $Destination
        return
    }
    try {
        if ($IsApk -and $null -ne $zip.GetEntry('AndroidManifest.xml')) {
            Copy-Item -LiteralPath $Source -Destination $Destination
            return
        }
        $entries = @($zip.Entries | Where-Object { $_.FullName -ceq $Name })
        if ($entries.Count -ne 1 -or $zip.Entries.Count -ne 1) { throw 'Unexpected artifact archive contents' }
        if ($entries[0].Length -gt 30000000) { throw 'Artifact exceeds size limit' }
        [IO.Compression.ZipFileExtensions]::ExtractToFile($entries[0],$Destination,$false)
    } finally { $zip.Dispose() }
}
function Invoke-Adb([string[]]$Arguments) {
    Invoke-Native $script:adb (@('-s',$script:target) + $Arguments)
}
function Get-VisibilityDiagnostics {
    $diag = [ordered]@{ sandboxProcess=$false; sandboxResumed=$false; sandboxFocused=$false; display=0 }
    try {
        $p = (Invoke-Adb @('shell','pidof',$package)).Trim()
        $diag.sandboxProcess = $p -match '^\d+(\s+\d+)*$'
    } catch {}
    try {
        $activities = Invoke-Adb @('shell','dumpsys','activity','activities')
        $diag.sandboxResumed = $activities -match "(?m)^\s*(?:mResumedActivity|topResumedActivity|ResumedActivity)\s*[:=].*$([regex]::Escape($package))/"
    } catch {}
    try {
        $windows = Invoke-Adb @('shell','dumpsys','window','windows')
        $diag.sandboxFocused = $windows -match "(?m)^\s*mCurrentFocus\s*=.*$([regex]::Escape($package))/"
    } catch {}
    return $diag
}
function Read-Ui {
    $remote = "/data/local/tmp/pointify-nano-$script:nonce.xml"
    $clock = [Diagnostics.Stopwatch]::StartNew()
    do {
        try {
            $null = Invoke-Adb @('shell','rm','-f',$remote)
            $null = Invoke-Adb @('shell','uiautomator','dump',$remote)
            $xml = Invoke-Adb @('shell','cat',$remote)
            $nodes = @(Get-AppNodes $xml)
            if ($nodes.Count -gt 0) { return $nodes }
        } catch {
            # Retry transient window transitions; never save foreign UI.
        } finally {
            try { $null = Invoke-Adb @('shell','rm','-f',$remote) } catch {}
        }
        Start-Sleep -Milliseconds 750
    } while ($clock.Elapsed.TotalSeconds -lt 20)
    $report.visibility = Get-VisibilityDiagnostics
    throw 'BLOCKED: Sandbox UI not visible on display 0. Unlock the tablet; check that Sandbox is on the built-in screen (not a DeX monitor).'
}
function Tap-Node($Node) {
    if ($Node.GetAttribute('package') -cne $package -or $Node.GetAttribute('enabled') -ne 'true') { throw 'Target unavailable' }
    if ($Node.GetAttribute('bounds') -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') { throw 'Invalid target bounds' }
    $x1=[int]$Matches[1]; $y1=[int]$Matches[2]; $x2=[int]$Matches[3]; $y2=[int]$Matches[4]
    if ($x2 -le $x1 -or $y2 -le $y1) { throw 'Target is not visible' }
    $x=[int](($x1+$x2)/2); $y=[int](($y1+$y2)/2)
    $null = Invoke-Adb @('shell','input','-d','0','tap',"$x","$y")
}
function Wait-Ready {
    $clock = [Diagnostics.Stopwatch]::StartNew()
    while ($clock.Elapsed.TotalSeconds -lt 45) {
        $nodes = @(Read-Ui)
        $s = Get-Status $nodes
        if ($s -like 'Ready*') { return $s }
        if ($s -like 'Nano request failed.*') { throw $s }
        if ($s -match 'unavailable|^Model download required|^Model downloading|^Downloaded ') { throw "BLOCKED: $s" }
        Start-Sleep -Milliseconds 500
    }
    throw 'Timed out waiting for real SDK readiness'
}
$work = Join-Path ([IO.Path]::GetTempPath()) ("Pointify-Nano-" + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $work
$reportPath = Join-Path $work 'Pointify-Nano-device-report.json'
$script:nonce = [Guid]::NewGuid().ToString('N')
$report = [ordered]@{ schema=1; utc=[DateTime]::UtcNow.ToString('o'); runId=$null; variant=$Variant; version=$null; versionCode=$null; model=$null; install=$null; availability=$null; visibility=$null; prompts=@(); result='FAIL'; error=$null; initStack=@() }
$exitCode = 1
try {
    $script:gh = (Get-Command gh.exe -ErrorAction Stop).Source
    $script:adb = (Get-Command adb.exe -ErrorAction Stop).Source
    if (-not $SdkRoot) {
        $roots = @($env:ANDROID_SDK_ROOT,$env:ANDROID_HOME,(Join-Path $env:LOCALAPPDATA 'Android\Sdk'),(Split-Path (Split-Path $script:adb -Parent) -Parent)) | Where-Object { $_ -and (Test-Path (Join-Path $_ 'build-tools')) }
        $SdkRoot = $roots | Select-Object -First 1
    }
    if (-not $SdkRoot) { throw 'Android SDK build-tools required (Android Studio SDK Manager).' }
    $bt = Get-ChildItem -LiteralPath (Join-Path $SdkRoot 'build-tools') -Directory | Where-Object {
        $_.Name -match '^\d+\.\d+\.\d+$' -and (Test-Path (Join-Path $_.FullName 'apksigner.bat')) -and (Test-Path (Join-Path $_.FullName 'aapt.exe'))
    } | Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
    if (-not $bt) { throw 'Install Android SDK Build-Tools via SDK Manager.' }
    $aapt = Join-Path $bt.FullName 'aapt.exe'

    $deviceLines = (Invoke-Native $script:adb @('devices','-l')) -split '\r?\n'
    $devices = @($deviceLines | ForEach-Object {
        if ($_ -match '^(\S+)\s+device\s+.*\bmodel:SM_X840\b') { $Matches[1] }
    })
    if ($Serial) {
        if ($devices -cnotcontains $Serial) { throw 'Selected device is not an authorized SM-X840 tablet.' }
        $script:target = $Serial
    } else {
        if ($devices.Count -ne 1) { throw 'Connect exactly one authorized SM-X840 tablet, or specify -Serial.' }
        $script:target = $devices[0]
    }
    $report.model = 'SM-X840'
    if (-not $RunId) {
        $runs = Get-GhJson "repos/$repo/actions/workflows/publish-nano-sandbox.yml/runs?branch=main&status=success&per_page=1"
        if (@($runs.workflow_runs).Count -ne 1) { throw 'No successful publisher run found.' }
        $RunId = [string]$runs.workflow_runs[0].id
    }
    $run = Get-GhJson "repos/$repo/actions/runs/$RunId"
    if ($run.conclusion -ne 'success' -or $run.status -ne 'completed' -or $run.head_branch -ne 'main' -or $run.path -ne '.github/workflows/publish-nano-sandbox.yml' -or $run.repository.full_name -ne $repo) { throw 'Not a successful trusted main publisher run.' }
    $report.runId = $RunId
    $artifacts = (Get-GhJson "repos/$repo/actions/runs/$RunId/artifacts?per_page=100").artifacts
    $apkArtifacts = @($artifacts | Where-Object { -not $_.expired -and $_.name -match "^Pointify-Nano-Sandbox-(?:[0-9][A-Za-z0-9._-]*-)?$Variant\.apk$" })
    $sumArtifacts = @($artifacts | Where-Object { -not $_.expired -and $_.name -ceq 'SHA256SUMS' })
    if ($apkArtifacts.Count -ne 1 -or $sumArtifacts.Count -ne 1) { throw 'Expected one APK and one checksum artifact.' }
    if ($apkArtifacts[0].size_in_bytes -gt 30000000 -or $sumArtifacts[0].size_in_bytes -gt 100000) { throw 'Unexpected artifact size.' }
    $name = $apkArtifacts[0].name
    $apk = Join-Path $work $name
    $sums = Join-Path $work 'SHA256SUMS'
    Get-Artifact ([string]$apkArtifacts[0].id) (Join-Path $work 'apk-download.bin')
    Get-Artifact ([string]$sumArtifacts[0].id) (Join-Path $work 'sum-download.bin')
    Unwrap-Artifact (Join-Path $work 'apk-download.bin') $name $apk $true
    Unwrap-Artifact (Join-Path $work 'sum-download.bin') 'SHA256SUMS' $sums $false
    $sumLines = @(Get-Content -LiteralPath $sums | Where-Object { $_ -match ('^[0-9a-fA-F]{64}\s+\*?' + [regex]::Escape($name) + '$') })
    if ($sumLines.Count -ne 1 -or (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash -ine $sumLines[0].Substring(0,64)) { throw 'APK SHA-256 mismatch.' }
    # Same structured verifier as the trusted main publisher; no CLI text parsing.
    $javaCommand = Get-Command java.exe -ErrorAction SilentlyContinue
    $java = if ($javaCommand) { $javaCommand.Source } elseif ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { Join-Path $env:ProgramFiles 'Android\Android Studio\jbr\bin\java.exe' }
    if (-not (Test-Path $java)) { throw 'Java 17 or newer is required for APK signature verification.' }
    $jar = Join-Path $bt.FullName 'lib\apksigner.jar'
    if (-not (Test-Path $jar)) { throw 'Missing Android SDK apksigner.jar.' }
    $verifier = Join-Path $work 'VerifyNano.java'
    @'
import com.android.apksig.ApkVerifier;
import java.io.File;
import java.security.MessageDigest;
import java.util.HexFormat;
class VerifyNano {
    public static void main(String[] args) throws Exception {
        var result = new ApkVerifier.Builder(new File(args[0])).build().verify();
        var certs = result.getSignerCertificates();
        if (!result.isVerified() || certs.size() != 1 || result.isVerifiedUsingV31Scheme()) {
            throw new SecurityException("Invalid APK signature or signer count");
        }
        var actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certs.get(0).getEncoded()));
        if (!actual.equalsIgnoreCase(args[1])) {
            throw new SecurityException("APK certificate pin mismatch");
        }
    }
}
'@ | Set-Content -LiteralPath $verifier -Encoding ASCII
    $null = Invoke-Native $java @('--class-path',$jar,$verifier,$apk,$pin)
    $badging = Invoke-Native $aapt @('dump','badging',$apk)
    if ($badging -notmatch "(?m)^package: name='$([regex]::Escape($package))' versionCode='([0-9]+)' versionName='([^']+)'") { throw 'Unexpected package or version.' }
    $report.versionCode = $Matches[1]; $report.version = $Matches[2]
    $existing = Invoke-Adb @('shell','pm','list','packages',$package)
    $wasInstalled = ($existing -split '\r?\n') -ccontains "package:$package"
    Write-Host "Verified APK: $($report.version), publisher $RunId"
    $install = Invoke-Adb @('install','-r',$apk)
    if ($install -notmatch '(?m)^Success\s*$') { throw 'Installation did not report success.' }
    $report.install = if ($wasInstalled) { 'update' } else { 'fresh' }
    Write-Host "PASS: APK installed ($($report.install)) on tablet"

    foreach ($prompt in @('A red arrow with white outline','A blue diamond cursor','A small green ring cursor')) {
        $null = Invoke-Adb @('shell','am','force-stop',$package)
        $launch = Invoke-Adb @('shell','am','start','-W','--display','0','-n',"$package/.SandboxActivity")
        if ($launch -notmatch '(?m)^Status: ok\s*$') { throw 'Sandbox launch failed.' }
        Write-Host 'Sandbox launched on display 0; checking Nano readiness...'
        $report.availability = Wait-Ready
        Write-Host "PASS: $($report.availability)"
        $nodes = @(Read-Ui)
        $edit = @($nodes | Where-Object { $_.GetAttribute('class') -eq 'android.widget.EditText' })
        if ($edit.Count -ne 1) { throw 'Prompt field not found.' }
        Tap-Node $edit[0]
        $null = Invoke-Adb @('shell','input','-d','0','text',$prompt.Replace(' ','%s'))
        $nodes = @(Read-Ui)
        $entered = @($nodes | Where-Object { $_.GetAttribute('class') -eq 'android.widget.EditText' -and $_.GetAttribute('text') -ceq $prompt })
        if ($entered.Count -ne 1) { throw 'Prompt entry could not be verified.' }
        $generate = @($nodes | Where-Object { $_.GetAttribute('class') -eq 'android.widget.Button' -and $_.GetAttribute('text') -ieq 'Generate candidate' })
        if ($generate.Count -ne 1) { throw 'Generate button is not visible; use landscape or hide keyboard before rerunning.' }
        Tap-Node $generate[0]
        $clock = [Diagnostics.Stopwatch]::StartNew()
        $candidate = $null
        $status = ''
        while ($clock.Elapsed.TotalSeconds -lt 90) {
            $nodes = @(Read-Ui)
            $status = Get-Status $nodes
            if ($status -match '^(Nano request failed\.|No valid candidate\.|Cancelled\.)') { break }
            foreach ($node in $nodes) {
                $candidate = Get-Candidate ([string]$node.GetAttribute('text'))
                if ($null -ne $candidate) { break }
            }
            if ($null -ne $candidate -and $status -like 'Ready*') { break }
            Start-Sleep -Milliseconds 500
        }
        $ok = $null -ne $candidate -and $status -like 'Ready*'
        $report.prompts += [ordered]@{ prompt=$prompt; passed=$ok; seconds=[math]::Round($clock.Elapsed.TotalSeconds,1); status=$status; candidate=$candidate }
        if (-not $ok) { throw "Real generation failed or timed out: $status" }
        Write-Host "PASS: $prompt"
    }
    $report.result = 'PASS'
    $exitCode = 0
} catch {
    $message = $_.Exception.Message
    if ($message -like 'BLOCKED:*') { $report.result='BLOCKED'; $report.error=$message; $exitCode=2 }
    elseif ($message -match '^(Nano request failed\.|Real generation failed or timed out:)') { $report.error=$message }
    else { $report.error='Local setup, download, verification, install or UI automation failed; see local console.' }
    Write-Warning $message
    if (Get-Variable target -Scope Script -ErrorAction SilentlyContinue) {
        try {
            $appPid = (Invoke-Adb @('shell','pidof',$package)).Trim()
            if ($appPid -match '^\d+$') {
                $stack = Invoke-Adb @('logcat','-d','--pid',$appPid,'-v','raw','-s','PointifyNanoInit:E')
                $report.initStack = @($stack -split '\r?\n' | Where-Object { $_ -match '^(?:[A-Za-z0-9_.$]+(?:Exception|Error)|\s+at [A-Za-z0-9_.$]+\([^)]*\))$' } | Select-Object -First 164)
            }
        } catch {}
    }
} finally {
    $report | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $reportPath -Encoding UTF8
    Write-Host "Result: $($report.result)"
    Write-Host "Share only this JSON report: $reportPath"
}
exit $exitCode

    } catch {}
    try {
        $activities = Invoke-Adb @('shell','dumpsys','activity','activities')
        $diag.sandboxResumed = $activities -match "(?m)^\s*(?:mResumedActivity|topResumedActivity|ResumedActivity)\s*[:=].*$([regex]::Escape($package))/"
    } catch {}
    try {
        $windows = Invoke-Adb @('shell','dumpsys','window','windows')
        $diag.sandboxFocused = $windows -match "(?m)^\s*mCurrentFocus\s*=.*$([regex]::Escape($package))/"
    } catch {}
    return $diag
}
function Read-Ui {
    # The legacy uiautomator CLI dumps the default display. Do not tap
    # coordinates on a different screen when Samsung DeX is active.
    $remote = "/data/local/tmp/pointify-nano-$script:nonce.xml"
    $clock = [Diagnostics.Stopwatch]::StartNew()
    do {
        try {
            $null = Invoke-Adb @('shell','rm','-f',$remote)
            $null = Invoke-Adb @('shell','uiautomator','dump',$remote)
            $xml = Invoke-Adb @('shell','cat',$remote)
            $nodes = @(Get-AppNodes $xml)
            if ($nodes.Count -gt 0) { return $nodes }
        } catch {
            # Window transitions and temporary empty dumps are retried.
            # Do not save full XML or other apps' screen content.
        } finally {
            try { $null = Invoke-Adb @('shell','rm','-f',$remote) } catch {}
        }
        Start-Sleep -Milliseconds 750
    } while ($clock.Elapsed.TotalSeconds -lt 20)
    $report.visibility = Get-VisibilityDiagnostics
    throw 'BLOCKED: Sandbox UI not visible on display 0. Unlock the tablet; check that Sandbox is on the built-in screen (not a DeX monitor).'
}
function Tap-Node($Node) {
    if ($Node.GetAttribute('package') -cne $package -or $Node.GetAttribute('enabled') -ne 'true') { throw 'Target unavailable' }
    if ($Node.GetAttribute('bounds') -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') { throw 'Invalid target bounds' }
    $x1=[int]$Matches[1]; $y1=[int]$Matches[2]; $x2=[int]$Matches[3]; $y2=[int]$Matches[4]
    if ($x2 -le $x1 -or $y2 -le $y1) { throw 'Target is not visible' }
    $x=[int](($x1+$x2)/2); $y=[int](($y1+$y2)/2)
    $null = Invoke-Adb @('shell','input','tap',"$x","$y")
}
function Wait-Ready {
    $clock = [Diagnostics.Stopwatch]::StartNew()
    while ($clock.Elapsed.TotalSeconds -lt 45) {
        $nodes = @(Read-Ui)
        $s = Get-Status $nodes
        if ($s -like 'Ready*') { return $s }
        if ($s -like 'Nano request failed.*') { throw $s }
        if ($s -match 'unavailable|^Model download required|^Model downloading|^Downloaded ') { throw "BLOCKED: $s" }
        Start-Sleep -Milliseconds 500
    }
    throw 'Timed out waiting for real SDK readiness'
}
$work = Join-Path ([IO.Path]::GetTempPath()) ("Pointify-Nano-" + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $work
$reportPath = Join-Path $work 'Pointify-Nano-device-report.json'
$script:nonce = [Guid]::NewGuid().ToString('N')
$report = [ordered]@{ schema=1; utc=[DateTime]::UtcNow.ToString('o'); runId=$null; variant=$Variant; version=$null; versionCode=$null; model=$null; install=$null; availability=$null; prompts=@(); result='FAIL'; error=$null; initStack=@() }
$exitCode = 1
try {
    $script:gh = (Get-Command gh.exe -ErrorAction Stop).Source
    $script:adb = (Get-Command adb.exe -ErrorAction Stop).Source
    if (-not $SdkRoot) {
        $roots = @($env:ANDROID_SDK_ROOT,$env:ANDROID_HOME,(Join-Path $env:LOCALAPPDATA 'Android\Sdk'),(Split-Path (Split-Path $script:adb -Parent) -Parent)) | Where-Object { $_ -and (Test-Path (Join-Path $_ 'build-tools')) }
        $SdkRoot = $roots | Select-Object -First 1
    }
    if (-not $SdkRoot) { throw 'Android SDK build-tools required (Android Studio SDK Manager).' }
    $bt = Get-ChildItem -LiteralPath (Join-Path $SdkRoot 'build-tools') -Directory | Where-Object {
        $_.Name -match '^\d+\.\d+\.\d+$' -and (Test-Path (Join-Path $_.FullName 'apksigner.bat')) -and (Test-Path (Join-Path $_.FullName 'aapt.exe'))
    } | Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
    if (-not $bt) { throw 'Install Android SDK Build-Tools via SDK Manager.' }
    $aapt = Join-Path $bt.FullName 'aapt.exe'

    $deviceLines = (Invoke-Native $script:adb @('devices','-l')) -split '\r?\n'
    $devices = @($deviceLines | ForEach-Object {
        if ($_ -match '^(\S+)\s+device\s+.*\bmodel:SM_X840\b') { $Matches[1] }
    })
    if ($Serial) {
        if ($devices -cnotcontains $Serial) { throw 'Selected device is not an authorized SM-X840 tablet.' }
        $script:target = $Serial
    } else {
        if ($devices.Count -ne 1) { throw 'Connect exactly one authorized SM-X840 tablet, or specify -Serial.' }
        $script:target = $devices[0]
    }
    $report.model = 'SM-X840'
    if (-not $RunId) {
        $runs = Get-GhJson "repos/$repo/actions/workflows/publish-nano-sandbox.yml/runs?branch=main&status=success&per_page=1"
        if (@($runs.workflow_runs).Count -ne 1) { throw 'No successful publisher run found.' }
        $RunId = [string]$runs.workflow_runs[0].id
    }
    $run = Get-GhJson "repos/$repo/actions/runs/$RunId"
    if ($run.conclusion -ne 'success' -or $run.status -ne 'completed' -or $run.head_branch -ne 'main' -or $run.path -ne '.github/workflows/publish-nano-sandbox.yml' -or $run.repository.full_name -ne $repo) { throw 'Not a successful trusted main publisher run.' }
    $report.runId = $RunId
    $artifacts = (Get-GhJson "repos/$repo/actions/runs/$RunId/artifacts?per_page=100").artifacts
    $apkArtifacts = @($artifacts | Where-Object { -not $_.expired -and $_.name -match "^Pointify-Nano-Sandbox-(?:[0-9][A-Za-z0-9._-]*-)?$Variant\.apk$" })
    $sumArtifacts = @($artifacts | Where-Object { -not $_.expired -and $_.name -ceq 'SHA256SUMS' })
    if ($apkArtifacts.Count -ne 1 -or $sumArtifacts.Count -ne 1) { throw 'Expected one APK and one checksum artifact.' }
    if ($apkArtifacts[0].size_in_bytes -gt 30000000 -or $sumArtifacts[0].size_in_bytes -gt 100000) { throw 'Unexpected artifact size.' }
    $name = $apkArtifacts[0].name
    $apk = Join-Path $work $name
    $sums = Join-Path $work 'SHA256SUMS'
    Get-Artifact ([string]$apkArtifacts[0].id) (Join-Path $work 'apk-download.bin')
    Get-Artifact ([string]$sumArtifacts[0].id) (Join-Path $work 'sum-download.bin')
    Unwrap-Artifact (Join-Path $work 'apk-download.bin') $name $apk $true
    Unwrap-Artifact (Join-Path $work 'sum-download.bin') 'SHA256SUMS' $sums $false
    $sumLines = @(Get-Content -LiteralPath $sums | Where-Object { $_ -match ('^[0-9a-fA-F]{64}\s+\*?' + [regex]::Escape($name) + '$') })
    if ($sumLines.Count -ne 1 -or (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash -ine $sumLines[0].Substring(0,64)) { throw 'APK SHA-256 mismatch.' }
    # Same structured verifier as the trusted main publisher; no CLI text parsing.
    $javaCommand = Get-Command java.exe -ErrorAction SilentlyContinue
    $java = if ($javaCommand) { $javaCommand.Source } elseif ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { Join-Path $env:ProgramFiles 'Android\Android Studio\jbr\bin\java.exe' }
    if (-not (Test-Path $java)) { throw 'Java 17 or newer is required for APK signature verification.' }
    $jar = Join-Path $bt.FullName 'lib\apksigner.jar'
    if (-not (Test-Path $jar)) { throw 'Missing Android SDK apksigner.jar.' }
    $verifier = Join-Path $work 'VerifyNano.java'
    @'
import com.android.apksig.ApkVerifier;
import java.io.File;
import java.security.MessageDigest;
import java.util.HexFormat;
class VerifyNano {
    public static void main(String[] args) throws Exception {
        var result = new ApkVerifier.Builder(new File(args[0])).build().verify();
        var certs = result.getSignerCertificates();
        if (!result.isVerified() || certs.size() != 1 || result.isVerifiedUsingV31Scheme()) {
            throw new SecurityException("Invalid APK signature or signer count");
        }
        var actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certs.get(0).getEncoded()));
        if (!actual.equalsIgnoreCase(args[1])) {
            throw new SecurityException("APK certificate pin mismatch");
        }
    }
}
'@ | Set-Content -LiteralPath $verifier -Encoding ASCII
    $null = Invoke-Native $java @('--class-path',$jar,$verifier,$apk,$pin)
    $badging = Invoke-Native $aapt @('dump','badging',$apk)
    if ($badging -notmatch "(?m)^package: name='$([regex]::Escape($package))' versionCode='([0-9]+)' versionName='([^']+)'") { throw 'Unexpected package or version.' }
    $report.versionCode = $Matches[1]; $report.version = $Matches[2]
    $existing = Invoke-Adb @('shell','pm','list','packages',$package)
    $wasInstalled = ($existing -split '\r?\n') -ccontains "package:$package"
    Write-Host "Verified APK: $($report.version), publisher $RunId"
    $install = Invoke-Adb @('install','-r',$apk)
    if ($install -notmatch '(?m)^Success\s*$') { throw 'Installation did not report success.' }
    $report.install = if ($wasInstalled) { 'update' } else { 'fresh' }

    foreach ($prompt in @('A red arrow with white outline','A blue diamond cursor','A small green ring cursor')) {
        $null = Invoke-Adb @('shell','am','force-stop',$package)
        $launch = Invoke-Adb @('shell','am','start','-W','-n',"$package/.SandboxActivity")
        if ($launch -notmatch '(?m)^Status: ok\s*$') { throw 'Sandbox launch failed.' }
        $report.availability = Wait-Ready
        $nodes = @(Read-Ui)
        $edit = @($nodes | Where-Object { $_.GetAttribute('class') -eq 'android.widget.EditText' })
        if ($edit.Count -ne 1) { throw 'Prompt field not found.' }
        Tap-Node $edit[0]
        $null = Invoke-Adb @('shell','input','text',$prompt.Replace(' ','%s'))
        $nodes = @(Read-Ui)
        $entered = @($nodes | Where-Object { $_.GetAttribute('class') -eq 'android.widget.EditText' -and $_.GetAttribute('text') -ceq $prompt })
        if ($entered.Count -ne 1) { throw 'Prompt entry could not be verified.' }
        $generate = @($nodes | Where-Object { $_.GetAttribute('class') -eq 'android.widget.Button' -and $_.GetAttribute('text') -ieq 'Generate candidate' })
        if ($generate.Count -ne 1) { throw 'Generate button is not visible; use landscape or hide keyboard before rerunning.' }
        Tap-Node $generate[0]
        $clock = [Diagnostics.Stopwatch]::StartNew()
        $candidate = $null
        $status = ''
        while ($clock.Elapsed.TotalSeconds -lt 90) {
            $nodes = @(Read-Ui)
            $status = Get-Status $nodes
            if ($status -match '^(Nano request failed\.|No valid candidate\.|Cancelled\.)') { break }
            foreach ($node in $nodes) {
                $candidate = Get-Candidate ([string]$node.GetAttribute('text'))
                if ($null -ne $candidate) { break }
            }
            if ($null -ne $candidate -and $status -like 'Ready*') { break }
            Start-Sleep -Milliseconds 500
        }
        $ok = $null -ne $candidate -and $status -like 'Ready*'
        $report.prompts += [ordered]@{ prompt=$prompt; passed=$ok; seconds=[math]::Round($clock.Elapsed.TotalSeconds,1); status=$status; candidate=$candidate }
        if (-not $ok) { throw "Real generation failed or timed out: $status" }
        Write-Host "PASS: $prompt"
    }
    $report.result = 'PASS'
    $exitCode = 0
} catch {
    $message = $_.Exception.Message
    if ($message -like 'BLOCKED:*') { $report.result='BLOCKED'; $report.error=$message; $exitCode=2 }
    elseif ($message -match '^(Nano request failed\.|Real generation failed or timed out:)') { $report.error=$message }
    else { $report.error='Local setup, download, verification, install or UI automation failed; see local console.' }
    Write-Warning $message
    if (Get-Variable target -Scope Script -ErrorAction SilentlyContinue) {
        try {
            $appPid = (Invoke-Adb @('shell','pidof',$package)).Trim()
            if ($appPid -match '^\d+$') {
                $stack = Invoke-Adb @('logcat','-d','--pid',$appPid,'-v','raw','-s','PointifyNanoInit:E')
                $report.initStack = @($stack -split '\r?\n' | Where-Object { $_ -match '^(?:[A-Za-z0-9_.$]+(?:Exception|Error)|\s+at [A-Za-z0-9_.$]+\([^)]*\))$' } | Select-Object -First 164)
            }
        } catch {}
    }
} finally {
    $report | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $reportPath -Encoding UTF8
    Write-Host "Result: $($report.result)"
    Write-Host "Share only this JSON report: $reportPath"
}
exit $exitCode
