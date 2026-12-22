# Shared by scripts\install-daemon.ps1 and scripts\uninstall-daemon.ps1
$RootDir = Split-Path -Parent $PSScriptRoot
$TaskName = 'Grawd Daemon'
$FirewallRuleName = 'grawd-daemon'
$ConfigDir = Join-Path $HOME '.config\grawd'
$ShellLoader = Join-Path $ConfigDir 'grawd-shell.ps1'
$ProfileMarker = '# grawd live terminal sync'
$ProfileLine = '. "$HOME\.config\grawd\grawd-shell.ps1" ' + $ProfileMarker

# Current-user, all-hosts profiles of Windows PowerShell 5.1 and PowerShell 7+
$ProfilePaths = @('WindowsPowerShell', 'PowerShell') | ForEach-Object {
    Join-Path ([Environment]::GetFolderPath('MyDocuments')) "$_\profile.ps1"
}

function Test-Elevated {
    $principal = [Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()
    $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
}

# Runs a command elevated, asking through UAC only when needed. Returns $false when it was declined or failed.
function Invoke-Elevated([string]$Command) {
    if (Test-Elevated) {
        try { Invoke-Expression $Command | Out-Null; return $true } catch { Write-Warning $_; return $false }
    }
    $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes("`$ErrorActionPreference = 'Stop'; $Command"))
    try {
        $process = Start-Process powershell.exe -Verb RunAs -WindowStyle Hidden -Wait -PassThru -ArgumentList '-NoProfile', '-EncodedCommand', $encoded
        return $process.ExitCode -eq 0
    } catch {
        return $false
    }
}

# Stops the scheduled task and every daemon process started from this checkout
function Stop-Daemon {
    Stop-ScheduledTask -TaskName $TaskName -ErrorAction SilentlyContinue
    $entryPoints = @((Join-Path $RootDir 'windows\supervisor.js'), (Join-Path $RootDir 'daemon\src\index.js'))
    foreach ($entry in $entryPoints) { # Supervisor first, so that it cannot restart the daemon
        Get-CimInstance Win32_Process -Filter "Name = 'node.exe'" |
            Where-Object { $_.CommandLine -and $_.CommandLine.IndexOf($entry, [StringComparison]::OrdinalIgnoreCase) -ge 0 } |
            ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
    }
}

# Keeps a copy of the profile next to it; an earlier copy is never overwritten
function Backup-Profile([string]$Path) {
    $backup = "$Path.grawd.bak"
    for ($i = 1; Test-Path -LiteralPath $backup; $i++) { $backup = "$Path.grawd.$i.bak" }
    [IO.File]::Copy($Path, $backup, $false)
    Write-Host "    Saved the previous profile as $backup"
}

# Removes our line from a profile and, with -Add, puts it at the end. Everything else stays as it is, byte for byte:
# Latin-1 maps every byte to one character and back, so UTF-8, a BOM and any ANSI code page survive. Our line is ASCII.
function Update-ProfileLine([string]$Path, [switch]$Add) {
    $exists = Test-Path -LiteralPath $Path
    if (-not $exists -and -not $Add) { return }
    $bytes = New-Object byte[] 0
    if ($exists) { $bytes = [IO.File]::ReadAllBytes($Path) }
    $encoding = [Text.Encoding]::GetEncoding(28591)
    if ($bytes.Length -ge 2 -and $bytes[0] -eq 0xFF -and $bytes[1] -eq 0xFE) { $encoding = [Text.Encoding]::Unicode }
    if ($bytes.Length -ge 2 -and $bytes[0] -eq 0xFE -and $bytes[1] -eq 0xFF) { $encoding = [Text.Encoding]::BigEndianUnicode }
    $before = $encoding.GetString($bytes)
    $pattern = '(?m)^(\uFEFF|\u00EF\u00BB\u00BF)?.*' + [regex]::Escape($ProfileMarker) + '\r?\n?'
    $after = [regex]::Replace($before, $pattern, '$1')
    if ($Add) {
        if ($after -and -not $after.EndsWith("`n")) { $after += "`r`n" }
        $after += "$ProfileLine`r`n"
    }
    if ($after -ceq $before) { return }
    if ($exists) { Backup-Profile $Path }
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Path) | Out-Null
    [IO.File]::WriteAllBytes($Path, $encoding.GetBytes($after))
}

# UTF-8 with BOM: without it Windows PowerShell 5.1 misreads non-ASCII paths
function Write-TextFile([string]$Path, [string]$Text) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Path) | Out-Null
    [IO.File]::WriteAllText($Path, $Text, (New-Object Text.UTF8Encoding $true))
}
