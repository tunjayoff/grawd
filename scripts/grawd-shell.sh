# Grawd live terminal sync for zsh and bash.
# Source this file from ~/.zshrc (macOS default shell) or ~/.bashrc:
#
#   source "/path/to/grawd/scripts/grawd-shell.sh"
#
# Interactive `agy` sessions then run through grawd-bridge.py; everything else reaches agy untouched.

if [ -n "${ZSH_VERSION:-}" ]; then
  eval 'GRAWD_BRIDGE="${${(%):-%x}:A:h}/grawd-bridge.py"'
else
  GRAWD_BRIDGE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/grawd-bridge.py"
fi

_grawd_should_bridge() {
  [ -t 0 ] && [ -t 1 ] && [ -f "$GRAWD_BRIDGE" ] || return 1

  case "${1:-}" in
    acp|agent|agents|changelog|conversations|help|install|login|logout|mcp|mic-serve|models|plugin|plugins|remote-control|server|update|usage)
      return 1 ;;
  esac
  local arg
  for arg in "$@"; do
    case "$arg" in
      -p|--print|--prompt|-h|--help|--version|--hub) return 1 ;;
    esac
  done

  # Without the Command Line Tools, macOS' /usr/bin/python3 only opens an installer dialog
  case "$(command -v python3)" in
    "") return 1 ;;
    /usr/bin/python3) [ "$(uname -s)" != Darwin ] || xcode-select -p >/dev/null 2>&1 ;;
  esac
}

# The `function` keyword keeps this parseable when an `agy` alias already exists
function agy {
  if _grawd_should_bridge "$@"; then
    local real_agy
    if [ -n "${ZSH_VERSION:-}" ]; then
      real_agy="$(whence -p agy)"
    else
      real_agy="$(type -P agy)"
    fi
    if [ -n "$real_agy" ]; then
      command python3 "$GRAWD_BRIDGE" "$real_agy" "$@"
      return
    fi
  fi
  command agy "$@"
}
