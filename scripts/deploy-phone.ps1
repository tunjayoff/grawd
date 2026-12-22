<#
.SYNOPSIS
    Builds the Android app, installs it over ADB and opens the pairing link on the phone.
.DESCRIPTION
    Installs the minified release build. Pass -Debug for the larger and slower debug build.
.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\deploy-phone.ps1 -Debug
#>
[CmdletBinding()]
param()
# -Debug is a common parameter that CmdletBinding already declares, so it cannot be declared again above
$debugBuild = [bool]$PSBoundParameters['Debug']
$DebugPreference = 'SilentlyContinue'
$ErrorActionPreference = 'Stop'
$RootDir = Split-Path -Parent $PSScriptRoot
$gradleTask, $apkFile = if ($debugBuild) { 'assembleDebug', 'debug\app-debug.apk' } else { 'assembleRelease', 'release\app-release.apk' }

function Invoke-Checked([string]$File, [string[]]$Arguments) {
    & $File @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$File failed with exit code $LASTEXITCODE" }
}

if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (-not (Test-Path $env:ANDROID_HOME)) { throw "Android SDK not found at $env:ANDROID_HOME. Set ANDROID_HOME." }
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = Join-Path $env:ProgramFiles 'Android\Android Studio\jbr' }
if (-not (Test-Path $env:JAVA_HOME)) { throw "No JDK found at $env:JAVA_HOME. Set JAVA_HOME to a JDK 17 or newer." }

$adb = (Get-Command adb.exe -ErrorAction SilentlyContinue).Source
if (-not $adb) { $adb = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe' }

Write-Host "==> Building Android APK ($gradleTask)..."
Invoke-Checked (Join-Path $RootDir 'android\gradlew.bat') @('-p', (Join-Path $RootDir 'android'), $gradleTask, '--no-daemon')

# The USB endpoint comes last in the link and names the configured port
$pairUri = & node.exe (Join-Path $RootDir 'daemon\src\index.js') --pair --uri-only
if ($LASTEXITCODE -ne 0 -or "$pairUri" -notmatch '%3A(\d+)$') { throw 'The pairing link could not be created.' }
$port = $Matches[1]

Write-Host "==> Setting up ADB reverse (tcp:$port -> tcp:$port)..."
Invoke-Checked $adb @('reverse', "tcp:$port", "tcp:$port")

Write-Host '==> Installing APK on device...'
Invoke-Checked $adb @('install', '-r', (Join-Path $RootDir "android\app\build\outputs\apk\$apkFile"))

Write-Host '==> Sending the pairing link to the phone...'
Invoke-Checked $adb @('shell', "am start -a android.intent.action.VIEW -d '$pairUri' com.tunjayoff.grawd/.MainActivity")

Write-Host '==> Installed. Confirm the pairing on the phone; its fingerprint must match the one printed by:'
Write-Host "    node $(Join-Path $RootDir 'daemon\src\index.js') --pair"
