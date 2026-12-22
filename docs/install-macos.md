[← Back to the README](../README.md)

# Install on macOS

## 1. Requirements

```bash
curl -fsSL https://antigravity.google/cli/install.sh | bash   # then run agy once to sign in
brew install node
xcode-select --install                                        # Git, and Python 3 for live terminal sync
```

## 2. Install the daemon

Run this from a terminal in your desktop session, not over SSH: the agent must join the graphical login session to read `agy`'s sign-in from the Keychain.

```bash
git clone https://github.com/tunjayoff/grawd.git
cd grawd
./scripts/install-daemon.sh
```

Clone it outside `~/Desktop`, `~/Documents` and `~/Downloads`, which macOS guards. The script installs the dependencies in `daemon/` and starts the launchd agent `com.tunjayoff.grawd-daemon`. Check that it answers:

```bash
curl -k https://127.0.0.1:7337/healthz
```

## 3. Pair your phone

1. Install the APK from the [latest release](https://github.com/tunjayoff/grawd/releases/latest) on the phone.
2. Print the pairing link on the PC:

   ```bash
   cd daemon && npm run pair
   ```
3. Get the `grawd://` link to the phone. Open it there, or paste it into the app.
4. Compare the fingerprint on the phone with the one on the PC, then confirm.

The link contains the access token: whoever has it can run commands on your PC. Send it only through a channel you trust. If it leaked, `node src/index.js --rotate-token` in `daemon/` signs out every phone.

The phone must reach the PC over the same Wi-Fi, over Tailscale, or by USB. For USB, enable USB debugging and run `adb reverse tcp:7337 tcp:7337`.

If the macOS firewall is on, allow incoming connections for `node` when prompted, or add it yourself:

```bash
sudo /usr/libexec/ApplicationFirewall/socketfilterfw --add "$(node -p process.execPath)"
sudo /usr/libexec/ApplicationFirewall/socketfilterfw --unblockapp "$(node -p process.execPath)"
```

## 4. Live terminal sync

Interactive `agy` sessions can only be controlled from the phone when they run through Grawd's bridge. Load the wrapper from your shell's startup file, with the path of your checkout, then open a new terminal:

```bash
# zsh, the default: ~/.zshrc    bash: ~/.bash_profile
source "/path/to/grawd/scripts/grawd-shell.sh"

# fish: ~/.config/fish/config.fish
source "/path/to/grawd/scripts/grawd-shell.fish"
```

Use `agy` as usual. Sessions started without the wrapper still show up on the phone, but it cannot type into them. Subcommands such as `agy models` and non-interactive `agy -p` runs bypass the bridge. Sessions of `agy --server` can only be read on the phone.

## Good to know

**macOS permissions.** macOS guards `~/Desktop`, `~/Documents`, `~/Downloads`, and iCloud Drive. If projects there are missing on the phone, or the log shows `Operation not permitted`, allow `node` under *System Settings → Privacy & Security → Files and Folders* (or *Full Disk Access*) and restart the agent. Keeping the checkout itself outside those folders avoids the problem for the daemon.

**Sleep.** The phone cannot reach a sleeping Mac. Use `caffeinate -s` (on power) or adjust the Energy settings for long unattended runs.

**Another port.** Change `port` in `~/.config/grawd/config.json` and run the installer again. `GRAWD_PORT` and `GRAWD_HOST` override that file; when set for the installer they are stored in the agent, but `npm run pair` then needs them as well.

## Update, inspect, remove

```bash
# Update, also after moving the checkout or changing how Node.js or agy is installed
git pull && ./scripts/install-daemon.sh

# Status, restart and log
launchctl print gui/$(id -u)/com.tunjayoff.grawd-daemon
launchctl kickstart -k gui/$(id -u)/com.tunjayoff.grawd-daemon
tail -f ~/Library/Logs/grawd-daemon.log

# Remove the daemon. The pairing stays in ~/.config/grawd
./scripts/install-daemon.sh --uninstall
```

## Build the app yourself

Instead of the released APK you can build it. You need JDK 17 and an Android SDK; `JAVA_HOME` and `ANDROID_HOME` are respected. With the phone connected by USB, this builds, installs and pairs in one step:

```bash
./scripts/deploy-phone.sh
```

It signs with your own key, so remove an app installed from a release first.
