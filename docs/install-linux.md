[← Back to the README](../README.md)

# Install on Linux

For distributions with systemd. `agy` inside WSL is a Linux installation too: follow this guide inside WSL.

## 1. Requirements

- Node.js 22.16+ or 24+
- [`agy`](https://antigravity.google/docs/cli/install), signed in once by running it
- Python 3.9+ for live terminal sync
- Git 2.26+ for the diff view

## 2. Install the daemon

```bash
git clone https://github.com/tunjayoff/grawd.git
cd grawd
./scripts/install-daemon.sh
```

This installs the dependencies in `daemon/` and starts the user service `grawd-daemon.service`. It needs no root. Check that it answers:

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

If `ufw` is active, allow port `7337` for your network (replace the example with yours) and for Tailscale:

```bash
sudo ufw allow in on tailscale0 to any port 7337 proto tcp
sudo ufw allow from 192.168.1.0/24 to any port 7337 proto tcp
```

## 4. Live terminal sync

Interactive `agy` sessions can only be controlled from the phone when they run through Grawd's bridge. Load the wrapper from your shell's startup file, with the path of your checkout, then open a new terminal:

```bash
# bash: ~/.bashrc    zsh: ~/.zshrc
source "/path/to/grawd/scripts/grawd-shell.sh"

# fish: ~/.config/fish/config.fish
source "/path/to/grawd/scripts/grawd-shell.fish"
```

Use `agy` as usual. Sessions started without the wrapper still show up on the phone, but it cannot type into them. Subcommands such as `agy models` and non-interactive `agy -p` runs bypass the bridge. Sessions of `agy --server` can only be read on the phone.

## Update, inspect, remove

```bash
# Update: when no turn is in progress
git pull && ./scripts/install-daemon.sh && systemctl --user restart grawd-daemon

# Status and log
systemctl --user status grawd-daemon
journalctl --user -u grawd-daemon -f

# After changing how Node.js or agy is installed: writes the unit again and saves a backup of the old one
./scripts/install-daemon.sh --force

# Remove the daemon. The pairing stays in ~/.config/grawd
./scripts/install-daemon.sh --uninstall
```

## Build the app yourself

Instead of the released APK you can build it. You need JDK 17 and an Android SDK; `JAVA_HOME` and `ANDROID_HOME` are respected. With the phone connected by USB, this builds, installs and pairs in one step:

```bash
./scripts/deploy-phone.sh
```

It signs with your own key, so remove an app installed from a release first.
