#!/usr/bin/env bash
# Installs the daemon's dependencies and its systemd user service.
# macOS uses launchd instead, see install-daemon-macos.sh.
# An existing unit is left alone because it may carry local tuning; --force replaces it and keeps a backup.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if [ "$(uname -s)" = "Darwin" ]; then
  exec "$SCRIPT_DIR/install-daemon-macos.sh" "$@"
fi

ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
SERVICE_NAME="grawd-daemon.service"
SERVICE_DIR="$HOME/.config/systemd/user"
SERVICE_FILE="$SERVICE_DIR/$SERVICE_NAME"
DAEMON_ENTRY="$ROOT_DIR/daemon/src/index.js"
# The daemon runs through this link so that its process is never called "node": priority daemons such as
# ananicy-cpp match on that name and would push it into the background.
DAEMON_BIN="$ROOT_DIR/daemon/bin/grawd-daemon"

fail() {
  echo "error: $*" >&2
  exit 1
}

FORCE=0
case "$*" in
  "") ;;
  --force) FORCE=1 ;;
  --uninstall)
    if [ -e "$SERVICE_FILE" ]; then
      systemctl --user disable --now "$SERVICE_NAME"
      rm -f "$SERVICE_FILE"
      systemctl --user daemon-reload
    fi
    echo "Removed $SERVICE_NAME (pairing config in ~/.config/grawd was kept)."
    exit 0 ;;
  *) fail "unknown arguments: $* (usage: install-daemon.sh [--force | --uninstall])" ;;
esac

NODE_BIN="$(command -v node || true)"
[ -n "$NODE_BIN" ] || fail "Node.js is not installed (22.16+ or 24+ is required)."
# node:sqlite exists in some older releases too, but without the busy timeout the daemon relies on
"$NODE_BIN" -e '
  const [major, minor] = process.versions.node.split(".").map(Number);
  process.exit(major >= 24 || (major === 22 && minor >= 16) ? 0 : 1);
' || fail "Node.js $("$NODE_BIN" --version) is not supported, the daemon needs 22.16+ or 24+."
command -v npm >/dev/null || fail "npm is not installed."
AGY_BIN="$(command -v agy)" \
  || fail "agy is not in PATH. Install it with: curl -fsSL https://antigravity.google/cli/install.sh | bash"

echo "==> Installing daemon dependencies..."
(cd "$ROOT_DIR/daemon" && npm ci --omit=dev)

# The real binary: version managers put shims in PATH that look at the name they are called by.
# Homebrew is the opposite: its real path contains the version and disappears on `brew upgrade`.
NODE_REAL="$("$NODE_BIN" -p process.execPath)"
case "$NODE_REAL" in
  */Cellar/*) ;;
  *) NODE_BIN="$NODE_REAL" ;;
esac
mkdir -p "$(dirname "$DAEMON_BIN")"
ln -sfn "$NODE_BIN" "$DAEMON_BIN"

# systemd does not know this shell's PATH, but the daemon must find agy, and the agent the same node and npm
SERVICE_PATH="$HOME/.gemini/antigravity-cli/bin:$HOME/.local/bin:/usr/local/bin:/usr/bin:/bin"
for dir in "$(dirname "$NODE_BIN")" "$(dirname "$AGY_BIN")"; do
  case ":$SERVICE_PATH:" in
    *":$dir:"*) ;;
    *) SERVICE_PATH="$dir:$SERVICE_PATH" ;;
  esac
done

# A unit from before a rename runs this same daemon and would keep the port
for unit in "$SERVICE_DIR"/*.service; do
  if [ "$unit" != "$SERVICE_FILE" ] && grep -qsF "$DAEMON_ENTRY" "$unit"; then
    systemctl --user disable --now "$(basename "$unit")"
    mv "$unit" "$unit.bak"
    echo "==> Replaced $(basename "$unit"), saved as $unit.bak"
  fi
done

WAS_ACTIVE=0
if systemctl --user is-active --quiet "$SERVICE_NAME"; then WAS_ACTIVE=1; fi

if [ -e "$SERVICE_FILE" ] && [ "$FORCE" -eq 0 ]; then
  echo "==> Keeping the existing $SERVICE_FILE (use --force to replace it)."
else
  mkdir -p "$SERVICE_DIR"
  if [ -e "$SERVICE_FILE" ]; then
    BACKUP="$SERVICE_FILE.$(date +%Y%m%d%H%M%S).bak"
    cp -p "$SERVICE_FILE" "$BACKUP"
    echo "==> Previous unit saved as $BACKUP"
  fi
  cat > "$SERVICE_FILE" <<EOF
[Unit]
Description=Grawd Bridge Daemon
After=network-online.target

[Service]
Type=simple
WorkingDirectory=$ROOT_DIR/daemon
ExecStart="$DAEMON_BIN" "$DAEMON_ENTRY"
Restart=always
RestartSec=2
Nice=-10
IOSchedulingClass=best-effort
IOSchedulingPriority=0
CPUWeight=500
IOWeight=500
OOMScoreAdjust=0
Environment="PATH=$SERVICE_PATH"

[Install]
WantedBy=default.target
EOF
fi

systemctl --user daemon-reload
systemctl --user enable --now "$SERVICE_NAME"

if [ "$WAS_ACTIVE" -eq 1 ]; then
  echo "==> The service was already running and still uses the previous code. When no turn is in progress, run:"
  echo "    systemctl --user restart $SERVICE_NAME"
fi
systemctl --user status "$SERVICE_NAME" --no-pager -l | head -n 20 || true
