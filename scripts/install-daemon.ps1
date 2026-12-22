<#
.SYNOPSIS
    Installs the Grawd daemon for the current Windows user.
.DESCRIPTION
    Installs dependencies, starts the daemon hidden at every logon, opens the firewall for the local
    network and Tailscale, and makes `agy` in PowerShell sync live with the phone. Safe to run again.
.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\install-daemon.ps1
#>
[CmdletBinding()]
param(
    # Do not add the inbound firewall rule (the only step that needs administrator approval)
    [switch]$SkipFirewall,
    # Leave the PowerShell profile and execution policy alone; no live sync for PowerShell sessions
    [switch]$SkipShellIntegration
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '..\windows\common.ps1')

Write-Host '==> Checking prerequisites...'
$node = Get-Command node.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty Source
if (-not $node) { throw 'Node.js was not found. Install the current LTS release from https://nodejs.org and open a new terminal.' }
$nodeVersion = [version](& $node -p 'process.versions.node')
if ($nodeVersion -lt [version]'22.16.0' -or $nodeVersion.Major -eq 23) { throw "Node.js $nodeVersion is not supported, the daemon needs 22.16+ or 24+." }
if (-not (Get-Command agy.exe -ErrorAction SilentlyContinue) -and -not (Test-Path (Join-Path $env:LOCALAPPDATA 'agy\bin\agy.exe'))) {
    Write-Warning 'agy.exe was not found. Install it from https://antigravity.google/docs/cli/install and sign in once.'
}

Stop-Daemon # A running daemon keeps native modules locked

Write-Host '==> Installing dependencies...'
$npm = Join-Path (Split-Path -Parent $node) 'npm.cmd'
if (-not (Test-Path $npm)) { $npm = 'npm.cmd' }
foreach ($package in 'daemon', 'windows') {
    # The native modules ship prebuilt binaries, so no install scripts or compilers are needed
    & $npm ci --prefix (Join-Path $RootDir $package) --omit=dev --ignore-scripts --no-audit --no-fund
    if ($LASTEXITCODE -ne 0) { throw "npm ci failed in $package" }
}

Write-Host '==> Registering the logon task...'
# A task from before a rename runs this same daemon and would keep the port
$supervisor = Join-Path $RootDir 'windows\supervisor.js'
Get-ScheduledTask | Where-Object { $_.TaskName -ne $TaskName -and "$($_.Actions.Arguments)".Contains($supervisor) } |
    Unregister-ScheduledTask -Confirm:$false
$user = [Security.Principal.WindowsIdentity]::GetCurrent().Name
# conhost --headless gives the supervisor a console without ever showing a window
$action = New-ScheduledTaskAction -Execute (Join-Path $env:SystemRoot 'System32\conhost.exe') `
    -Argument "--headless `"$node`" `"$supervisor`"" -WorkingDirectory (Join-Path $RootDir 'daemon')
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable `
    -ExecutionTimeLimit ([TimeSpan]::Zero) -MultipleInstances IgnoreNew
Register-ScheduledTask -TaskName $TaskName -Force -Action $action -Settings $settings `
    -Trigger (New-ScheduledTaskTrigger -AtLogOn -User $user) `
    -Principal (New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Limited) `
    -Description 'Bridges Antigravity CLI sessions to the Grawd phone app' | Out-Null

$configFile = Join-Path $ConfigDir 'config.json'
$port = 7337
if (Test-Path $configFile) {
    $saved = (Get-Content -Raw -LiteralPath $configFile | ConvertFrom-Json).port
    if ($saved) { $port = [int]$saved }
}

if (-not $SkipFirewall) {
    Write-Host "==> Allowing TCP $port from the local network and Tailscale..."
    $rule = Get-NetFirewallRule -Name $FirewallRuleName -ErrorAction SilentlyContinue
    if ($rule -and ($rule | Get-NetFirewallPortFilter).LocalPort -eq "$port") {
        Write-Host '    Firewall rule already present.'
    } else {
        $command = "Remove-NetFirewallRule -Name '$FirewallRuleName' -ErrorAction SilentlyContinue; " +
            "New-NetFirewallRule -Name '$FirewallRuleName' -DisplayName '$TaskName' -Direction Inbound -Action Allow " +
            "-Protocol TCP -LocalPort $port -RemoteAddress LocalSubnet, 100.64.0.0/10"
        if (-not (Invoke-Elevated $command)) {
            Write-Warning "No firewall rule was added, so only USB will work. Run this in an administrator PowerShell:`n$command"
        }
    }
}

if (-not $SkipShellIntegration) {
    Write-Host '==> Enabling live terminal sync for PowerShell...'
    $shellScript = Join-Path $RootDir 'windows\grawd-shell.ps1'
    Unblock-File -LiteralPath $shellScript
    Write-TextFile $ShellLoader "if (Test-Path -LiteralPath '$($shellScript.Replace("'", "''"))') { . '$($shellScript.Replace("'", "''"))' }`r`n"
    foreach ($path in $ProfilePaths) { Update-ProfileLine $path -Add }
    # The policy that new shells will see; this process may have been started with -ExecutionPolicy Bypass
    $policy = 'MachinePolicy', 'UserPolicy', 'CurrentUser', 'LocalMachine' |
        ForEach-Object { Get-ExecutionPolicy -Scope $_ } | Where-Object { $_ -ne 'Undefined' } | Select-Object -First 1
    if (-not $policy -or $policy -eq 'Restricted') {
        Write-Host '    PowerShell blocks profile scripts here; setting the execution policy to RemoteSigned for your user.'
        try {
            Set-ExecutionPolicy -Scope CurrentUser -ExecutionPolicy RemoteSigned -Force
        } catch [Security.SecurityException] {
            # Raised when the -ExecutionPolicy Bypass of this very process overrides the saved value
        }
    } elseif ($policy -eq 'AllSigned') {
        Write-Warning 'Your execution policy (AllSigned) blocks the profile script. Use windows\grawd-live.cmd for live-synced sessions.'
    }
}

Write-Host '==> Starting the daemon...'
Start-ScheduledTask -TaskName $TaskName
# Windows PowerShell 5.1 cannot be told to accept the daemon's own certificate for a single request, Node can
& $node (Join-Path $RootDir 'windows\wait-until-healthy.js') $port
$healthy = $LASTEXITCODE -eq 0
$log = Join-Path $ConfigDir 'logs\daemon.log'
if (-not $healthy) {
    if (Test-Path $log) { Get-Content $log -Tail 20 }
    throw "The daemon did not answer on port $port. Log: $log"
}

Write-Host "`nThe daemon is running on port $port and starts at every logon. Log: $log"
Write-Host 'Pair your phone:  cd daemon; npm run pair'
if (-not $SkipShellIntegration) { Write-Host 'Open a new PowerShell window for live-synced `agy` sessions.' }
