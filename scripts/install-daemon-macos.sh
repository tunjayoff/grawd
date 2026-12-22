#!/usr/bin/env bash
# Installs the bridge daemon as a per-user launchd agent. Called by install-daemon.sh on macOS.
# Must stay compatible with the bash 3.2 that ships with macOS.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
LABEL="com.tunjayoff.grawd-daemon"
PLIST="$HOME/Library/LaunchAgents/$LABEL.plist"
LOG_FILE="$HOME/Library/Logs/grawd-daemon.log"
# The gui domain (unlike user/) gives agy access to the login Keychain, where it stores its sign-in
DOMAIN="gui/$(id -u)"

die() { echo "error: $*" >&2; exit 1; }

unload_agent() {
  # bootout may return before the old instance is gone, with status 0 or an error such as 36 (operation in
  # progress), and bootstrap fails while it still exists. So ignore the status and ask launchd until it is gone.
  local label="$1" output waited=0
  output="$(launchctl bootout "$DOMAIN/$label" 2>&1)" || true
  while launchctl print "$DOMAIN/$label" >/dev/null 2>&1; do
    # launchd itself kills an agent that ignores SIGTERM after 20 seconds
    [ "$waited" -lt 50 ] || die "the running $label agent did not stop${output:+: $output}"
    waited=$((waited + 1))
    sleep 0.5
  done
}

agent_pid() {
  launchctl print "$DOMAIN/$LABEL" 2>/dev/null | awk '/^[[:space:]]*pid = [0-9]+$/ && !seen++ { print $3 }' || true
}

case "$*" in
  "") ;;
  --uninstall)
    unload_agent "$LABEL"
    rm -f "$PLIST"
    echo "Removed $LABEL (pairing config in ~/.config/grawd was kept)."
    exit 0 ;;
  *) die "unknown arguments: $* (only --uninstall is supported)" ;;
esac

command -v node >/dev/null || die "Node.js not found. Install it with: brew install node"
# node:sqlite exists in some older releases too, but without the busy timeout the daemon relies on
node -e '
  const [major, minor] = process.versions.node.split(".").map(Number);
  process.exit(major >= 24 || (major === 22 && minor >= 16) ? 0 : 1);
' || die "Node.js $(node --version) is not supported, the daemon needs 22.16+ or 24+: brew install node"
AGY_BIN="$(command -v agy)" \
  || die "agy not found in PATH. Install it with: curl -fsSL https://antigravity.google/cli/install.sh | bash"

# Version managers (nvm, fnm, asdf, ...) put shims or per-shell symlinks in PATH, so use the real binary.
# Homebrew is the opposite: its real path contains the version and disappears on `brew upgrade`.
NODE_BIN="$(node -p 'process.execPath')"
case "$NODE_BIN" in
  */Cellar/*) NODE_BIN="$(command -v node)" ;;
esac

if [ ! -d "$ROOT_DIR/daemon/node_modules/ws" ]; then
  echo "==> Installing daemon dependencies..."
  (cd "$ROOT_DIR/daemon" && npm ci --omit=dev)
fi

xml_escape() { printf '%s' "$1" | sed -e 's/&/\&amp;/g' -e 's/</\&lt;/g' -e 's/>/\&gt;/g'; }

# Creates config.json (port, pairing token) and the TLS certificate before the daemon starts, so that both cannot race to generate it
ADDRESS="$(node --input-type=module -e '
  import { pathToFileURL } from "node:url";
  const { loadOrCreateConfig } = await import(pathToFileURL(process.argv[1]).href);
  const { port, host } = loadOrCreateConfig();
  console.log(port + " " + host);
' "$ROOT_DIR/daemon/src/config.js")"
PORT="${ADDRESS%% *}"
case "$PORT" in
  *[!0-9]*) die "invalid port: $PORT" ;;
esac
HEALTH_HOST="${ADDRESS#* }"
case "$HEALTH_HOST" in
  0.0.0.0|::) HEALTH_HOST=127.0.0.1 ;;
  *:*) HEALTH_HOST="[$HEALTH_HOST]" ;;
esac

# launchd does not inherit this shell's environment, so overrides must be part of the plist
ENV_OVERRIDES=""
for name in GRAWD_PORT GRAWD_HOST; do
  [ -n "${!name:-}" ] || continue
  ENV_OVERRIDES="$ENV_OVERRIDES
    <key>$name</key>
    <string>$(xml_escape "${!name}")</string>"
done

SERVICE_PATH="$(dirname "$AGY_BIN"):$HOME/.local/bin:$(dirname "$NODE_BIN"):/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin"

mkdir -p "$(dirname "$PLIST")" "$(dirname "$LOG_FILE")"
cat > "$PLIST" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key>
  <string>$LABEL</string>
  <key>ProgramArguments</key>
  <array>
    <string>$(xml_escape "$NODE_BIN")</string>
    <string>$(xml_escape "$ROOT_DIR/daemon/src/index.js")</string>
  </array>
  <key>WorkingDirectory</key>
  <string>$(xml_escape "$ROOT_DIR/daemon")</string>
  <key>EnvironmentVariables</key>
  <dict>
    <key>PATH</key>
    <string>$(xml_escape "$SERVICE_PATH")</string>
    <key>LANG</key>
    <string>en_US.UTF-8</string>
    <key>GRAWD_LOG_FILE</key>
    <string>$(xml_escape "$LOG_FILE")</string>$ENV_OVERRIDES
  </dict>
  <key>RunAtLoad</key>
  <true/>
  <key>KeepAlive</key>
  <true/>
  <key>ThrottleInterval</key>
  <integer>5</integer>
  <key>ProcessType</key>
  <string>Interactive</string>
  <key>StandardOutPath</key>
  <string>$(xml_escape "$LOG_FILE")</string>
  <key>StandardErrorPath</key>
  <string>$(xml_escape "$LOG_FILE")</string>
</dict>
</plist>
EOF
plutil -lint "$PLIST" >/dev/null || die "generated an invalid plist: $PLIST"

# An agent from before a rename runs this same daemon and would keep the port
for agent in "$(dirname "$PLIST")"/*.plist; do
  if [ "$agent" != "$PLIST" ] && grep -qsF "<string>$(xml_escape "$ROOT_DIR/daemon/src/index.js")</string>" "$agent"; then
    unload_agent "$(basename "$agent" .plist)"
    rm -f "$agent"
    echo "==> Removed the previous agent $(basename "$agent" .plist)"
  fi
done

unload_agent "$LABEL"
launchctl enable "$DOMAIN/$LABEL"
launchctl bootstrap "$DOMAIN" "$PLIST" \
  || die "launchctl could not load the agent. Run this from a terminal in your logged-in desktop session, not over SSH."

# Ask the daemon itself: a loaded agent can still be crash-looping, for instance because another daemon
# already owns the port. Only an answer from the process launchd started counts.
healthy=0
for _ in 1 2 3 4 5 6 7 8 9 10; do
  # --noproxy: with https_proxy set, curl would ask the proxy instead of this machine.
  # --insecure: the certificate is self-signed for "grawd"; the PID below proves who answered.
  answer="$(curl -fsS --insecure --noproxy '*' --max-time 2 "https://$HEALTH_HOST:$PORT/healthz" 2>/dev/null || true)"
  answer_pid="$(printf '%s' "$answer" | sed -n 's/.*"pid":\([0-9][0-9]*\).*/\1/p')"
  if [ -n "$answer_pid" ] && [ "$answer_pid" = "$(agent_pid)" ]; then healthy=1; break; fi
  sleep 1
done
if [ "$healthy" -ne 1 ]; then
  tail -n 20 "$LOG_FILE" >&2 2>/dev/null || true
  [ -z "$answer" ] || die "port $PORT is already used by another process${answer_pid:+ (pid $answer_pid)}. Stop it, then run this again."
  die "the daemon did not answer on port $PORT. Log: $LOG_FILE"
fi
echo "==> Daemon is running on port $PORT (log: $LOG_FILE)"
echo "==> Pair your phone with: node \"$ROOT_DIR/daemon/src/index.js\" --pair"

case "$ROOT_DIR/" in
  "$HOME/Desktop/"*|"$HOME/Documents/"*|"$HOME/Downloads/"*|"$HOME/Library/Mobile Documents/"*)
    echo "warning: this checkout is in a folder protected by macOS privacy controls. If the daemon stops"
    echo "         starting, move the checkout (e.g. to ~/grawd) or see 'macOS permissions' in README.md." ;;
esac
if ! xcode-select -p >/dev/null 2>&1 && [ "$(command -v python3 || true)" = /usr/bin/python3 ]; then
  echo "warning: live terminal sync needs Python 3. Install it with: xcode-select --install"
fi

case "$(basename "${SHELL:-zsh}")" in
  fish) RC_FILE="$HOME/.config/fish/config.fish"; SHELL_FILE="grawd-shell.fish" ;;
  bash) RC_FILE="$HOME/.bash_profile"; SHELL_FILE="grawd-shell.sh" ;;
  *) RC_FILE="$HOME/.zshrc"; SHELL_FILE="grawd-shell.sh" ;;
esac
if ! grep -qsF "$SHELL_FILE" "$RC_FILE"; then
  echo
  echo "To sync interactive agy terminals live with your phone, add this line to $RC_FILE"
  echo "and open a new terminal:"
  echo
  echo "  source \"$SCRIPT_DIR/$SHELL_FILE\""
fi
