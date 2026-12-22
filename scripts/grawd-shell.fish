# Grawd live terminal sync for fish.
# Source this file from ~/.config/fish/config.fish:
#
#   source "/path/to/grawd/scripts/grawd-shell.fish"
#
# Interactive `agy` sessions then run through grawd-bridge.py; everything else reaches agy untouched.

set -g GRAWD_BRIDGE (path resolve (path dirname (status filename)))/grawd-bridge.py

function _grawd_should_bridge
    test -t 0; and test -t 1; and test -f "$GRAWD_BRIDGE"; or return 1

    contains -- "$argv[1]" acp agent agents changelog conversations help install login logout mcp mic-serve models plugin plugins remote-control server update usage
    and return 1
    for arg in $argv
        contains -- $arg -p --print --prompt -h --help --version --hub
        and return 1
    end

    # Without the Command Line Tools, macOS' /usr/bin/python3 only opens an installer dialog
    set -l python (command -s python3); or return 1
    if test "$python" = /usr/bin/python3; and test (uname -s) = Darwin
        xcode-select -p >/dev/null 2>&1; or return 1
    end
    return 0
end

function agy --wraps agy --description "Antigravity CLI with live mobile terminal sync"
    set -l real_agy (command -s agy)
    if test -n "$real_agy"; and _grawd_should_bridge $argv
        command python3 "$GRAWD_BRIDGE" "$real_agy" $argv
    else
        command agy $argv
    end
end
