[← Back to the README](../README.md)

# How it works

## The parts

- **`daemon/`** is a Node.js process on your PC, port `7337`. It reads Antigravity's local conversation database (read-only) and transcripts, and starts or resumes sessions through the official `agy acp` protocol. The app reaches it over HTTPS and WebSocket. It runs as a `systemd --user` service on Linux, a launchd agent on macOS and a hidden logon task on Windows.
- **The terminal bridge** runs your interactive `agy` in a pseudo-terminal. The terminal looks and works as before, while the phone can follow the session, type into it and cancel a turn. It is `scripts/grawd-bridge.py` on Linux and macOS, and `windows/grawd-bridge.js` on Windows.
- **`android/`** is the app, written in Kotlin with Jetpack Compose. It switches between Wi-Fi, Tailscale and USB by itself.

## Approvals

Sessions started from the phone ask for approval on the phone. An approval that `agy` shows in a terminal is answered in that terminal; the phone types nothing into it. Questions can be answered on either side.

*Default* mode asks "per your permission settings": if `toolPermission` in `~/.gemini/antigravity-cli/settings.json` is `always-proceed`, `agy` runs commands without asking in every mode, and no approval reaches the phone. Set it to `request-review` to approve from the phone.

## Notifications

You are notified when a turn finishes, when the agent needs an approval or an answer, and when the connection drops. *Settings → Notifications → Stay connected in the background* additionally keeps the link open while the app is closed; it is off by default because Android requires a permanent notification for it. Turning it on also asks to exempt Grawd from battery optimization: without that, alerts wait until a sleeping phone wakes up. Xiaomi phones additionally need *Autostart* for Grawd, or the link returns after a restart or an update only once you open the app.

## Security

- All traffic is TLS. The daemon creates its own key in `~/.config/grawd/tls/`; the pairing link carries the key's fingerprint, and the app talks to nothing else. This works the same over Wi-Fi, Tailscale and USB because it does not depend on addresses or names.
- A pairing link opened on the phone only takes effect after confirmation. Compare the fingerprint with the output of `npm run pair`.
- The access token is stored encrypted with the Android Keystore and is only sent in the `Authorization` header. It does not expire by itself; renew it with `--rotate-token` or in the app under *Settings → Workstation*.
- Whoever has the token can run commands on the PC through `agy`. File previews are limited to the home directory, without credential folders such as `~/.ssh` or browser profiles.
- Looking at a session never runs commands that its repository configures, such as Git filters, hooks or a file system monitor. Filters from your own Git configuration, such as Git LFS, keep working.
- While a terminal shows a question or an approval, the daemon types no prompt into it, because Enter would answer the dialog.

## What has been tested

| | Status |
| --- | --- |
| Linux (systemd) and Android 16 | Used daily, tested end to end with the real `agy` 1.5 and 1.6 |
| Android 9 | Pairing and a full session, in an emulator |
| Ubuntu, macOS 26, Windows Server 2022 and 2025 | Installing, using, updating and removing the daemon, automatically on every change, with a stand-in for `agy` |
| Live terminal sync on macOS 26 and Windows Server 2025 | Tested with the real `agy` 1.6, signed out: opening, following, typing and closing |

## Development

```bash
# Daemon: a temporary home and a scripted agy, no real data or quota
cd daemon && npm ci && npm test

# App, JDK 17. Includes the app talking to this checkout's daemon if Node.js is available;
# the first run downloads about 200 MB
cd android && ./gradlew testDebugUnitTest

# Opt-in: two short turns with the installed agy
cd daemon && GRAWD_LIVE_TEST=1 node --test test/live-agy.test.js
```
