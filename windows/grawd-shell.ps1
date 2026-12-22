# PowerShell counterpart of the Linux shell wrapper: interactive `agy` sessions run through the live-sync
# bridge, everything else goes straight to agy.exe. Dot-sourced from the PowerShell profile.
$script:GrawdBridge = Join-Path $PSScriptRoot 'grawd-bridge.js'
$script:GrawdPassthrough = @(
    'acp', 'agent', 'agents', 'changelog', 'conversations', 'help', 'install', 'login', 'logout', 'mcp',
    'mic-serve', 'models', 'plugin', 'plugins', 'remote-control', 'server', 'update', 'usage',
    '-p', '--print', '--prompt', '-h', '--help', '--version', '--hub'
)

function agy {
    $real = Get-Command agy.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty Source
    if (-not $real) { $real = Join-Path $env:LOCALAPPDATA 'agy\bin\agy.exe' }

    if ($MyInvocation.ExpectingInput) {
        $input | & $real @args
        return
    }

    $direct = $MyInvocation.PipelineLength -gt 1 -or
        [Console]::IsInputRedirected -or [Console]::IsOutputRedirected -or
        -not (Test-Path -LiteralPath $script:GrawdBridge) -or
        -not (Get-Command node.exe -CommandType Application -ErrorAction SilentlyContinue)
    # Subcommands only count in first position, flags anywhere
    for ($i = 0; $i -lt $args.Count -and -not $direct; $i++) {
        $arg = [string]$args[$i]
        if (($i -eq 0 -or $arg.StartsWith('-')) -and $script:GrawdPassthrough -ccontains $arg) { $direct = $true }
    }

    if ($direct) { & $real @args } else { & node.exe $script:GrawdBridge $real @args }
}
