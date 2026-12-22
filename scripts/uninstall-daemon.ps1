<#
.SYNOPSIS
    Removes everything scripts\install-daemon.ps1 set up, except the pairing token and logs in ~\.config\grawd.
#>
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '..\windows\common.ps1')

Stop-Daemon
Unregister-ScheduledTask -TaskName $TaskName -Confirm:$false -ErrorAction SilentlyContinue
foreach ($path in $ProfilePaths) { Update-ProfileLine $path }
Remove-Item -LiteralPath $ShellLoader -Force -ErrorAction SilentlyContinue
if (Get-NetFirewallRule -Name $FirewallRuleName -ErrorAction SilentlyContinue) {
    if (-not (Invoke-Elevated "Remove-NetFirewallRule -Name '$FirewallRuleName'")) {
        Write-Warning "The firewall rule is still there. Remove it in an administrator PowerShell: Remove-NetFirewallRule -Name '$FirewallRuleName'"
    }
}
Write-Host "The daemon was removed. The pairing token and logs are kept in $ConfigDir."
