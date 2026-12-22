[← Back to the README](../README.md)

# Install on Windows

For Windows 10 1903 or newer, x64 or ARM64. If you use `agy` inside WSL, follow the [Linux guide](install-linux.md) there instead.

## 1. Requirements

- [Node.js](https://nodejs.org) 22.16+ or 24+
- The [Antigravity CLI](https://antigravity.google/docs/cli/install), signed in once by running `agy`
- [Git](https://git-scm.com), for the download and the diff view

You need neither a compiler nor Python.

## 2. Install the daemon

Use a normal PowerShell window, not an administrator one, as the user who uses `agy`:

```powershell
git clone https://github.com/tunjayoff/grawd.git
cd grawd
powershell -ExecutionPolicy Bypass -File scripts\install-daemon.ps1
```

The installer:

- registers a task that starts the daemon, without a window, whenever you sign in, and restarts it if it stops;
- asks once for administrator approval to allow inbound TCP `7337` from the local subnet and Tailscale (`-SkipFirewall` to opt out; USB works without it);
- adds one line to your Windows PowerShell and PowerShell 7 profiles so that `agy` syncs live with the phone, and keeps a copy of a changed profile as `profile.ps1.grawd.bak`. If PowerShell currently blocks all scripts, it sets the execution policy to `RemoteSigned` for your user, because profiles would not load otherwise (`-SkipShellIntegration` to opt out of both).

Check that it answers:

```powershell
curl.exe -k https://127.0.0.1:7337/healthz
```

## 3. Pair your phone

1. Install the APK from the [latest release](https://github.com/tunjayoff/grawd/releases/latest) on the phone.
2. Print the pairing link on the PC:

   ```powershell
   cd daemon; npm run pair
   ```
3. Get the `grawd://` link to the phone. Open it there, or paste it into the app.
4. Compare the fingerprint on the phone with the one on the PC, then confirm.

The link contains the access token: whoever has it can run commands on your PC. Send it only through a channel you trust. If it leaked, `node src/index.js --rotate-token` in `daemon/` signs out every phone.

The phone must reach the PC over the same Wi-Fi, over Tailscale, or by USB. For USB, enable USB debugging and run `adb reverse tcp:7337 tcp:7337`.

## 4. Live terminal sync

The installer has set it up. Open a new PowerShell window and use `agy` as usual. In `cmd.exe`, start `windows\grawd-live.cmd` instead. Sessions started any other way, including `agy --server`, still show up on the phone, but it cannot type into them.

## Troubleshooting

| Symptom | What to do |
| --- | --- |
| Phone cannot connect | Read `%USERPROFILE%\.config\grawd\logs\daemon.log`, then open `https://127.0.0.1:7337/healthz` on the PC. The browser warns about the certificate because the daemon signs it itself; that is expected. |
| Works over USB but not Wi-Fi | Windows may have created a *block* rule for `node.exe`, which overrides the allow rule. Remove inbound "Node.js JavaScript Runtime" block rules in *Windows Defender Firewall with Advanced Security*. |
| A session is shown as opened in an old terminal | It was started without the bridge. Close it and run `agy -c` in a new PowerShell window. |
| `agy` is not found by the daemon | Set the user environment variable `GRAWD_AGY_BIN` to the full path of `agy.exe`, then sign out and in again. |

## Update and remove

```powershell
# Update, also after moving the checkout
git pull; powershell -ExecutionPolicy Bypass -File scripts\install-daemon.ps1

# Remove the task, the firewall rule and the shell integration
powershell -ExecutionPolicy Bypass -File scripts\uninstall-daemon.ps1
```

## Build the app yourself

Instead of the released APK you can build it. You need JDK 17 and an Android SDK; `JAVA_HOME` and `ANDROID_HOME` are respected. With the phone connected by USB, this builds, installs and pairs in one step:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\deploy-phone.ps1
```

It signs with your own key, so remove an app installed from a release first.
