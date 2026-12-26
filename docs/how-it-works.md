[← Back to the README](../README.md)

# How it works

## The parts

- **`daemon/`** is a Node.js process on your PC, port `7337`. It reads Antigravity's local conversation database (read-only) and transcripts, and starts or resumes sessions through the official `agy acp` protocol. The app reaches it over HTTPS and WebSocket. It runs as a `systemd --user` service on Linux, a launchd agent on macOS and a hidden logon task on Windows.
- **The terminal bridge** runs your interactive `agy` in a pseudo-terminal. The terminal looks and works as before, while the phone can follow the session, type into it and cancel a turn. It is `scripts/grawd-bridge.py` on Linux and macOS, and `windows/grawd-bridge.js` on Windows.
- **`android/`** is the app, written in Kotlin with Jetpack Compose. It switches between Wi-Fi, Tailscale and USB by itself.

## Approvals

Approvals and questions can be answered on either side, whether the session was started on the phone or in a terminal. The first answer counts, and the other side follows.

For a session in a terminal, the bridge reads the approval from the screen and types the number of the option you chose. It does so only while the dialog on the screen is still the same. What the phone shows is not the text of the screen, which `agy` cuts off for long commands, but the tool call from the session's own records.

The phone offers to allow only if exactly one call that is still waiting for its result agrees with everything the dialog shows. This is checked again right before an *Allow* is typed. What is compared:

- **Commands:** the whole text, or the lines shown and the number of hidden ones.
- **New and changed files:** the full path, the number of added and removed lines, and every line shown with its line number.
- **MCP tools:** server and tool. `agy` does not show the arguments.
- **Subagents:** the command, or the path of a file. `agy` does not show the content of the file here.

In any other case the phone only offers to deny, and you can still allow on the PC. That happens, for example, when

- the call is not in the records yet, or several waiting calls look the same in the dialog
- the path of a file reaches the right edge of the terminal, where `agy` cuts it off without a sign. A wider terminal helps
- the dialog is taller than the terminal, or the command is so long that it ends in `...`. A taller terminal helps
- the file is empty, `agy` asks to read a file, or the text contains control characters
- a subagent wants to write a file: always with `agy` 1.6, and below your home directory with 1.5, because of how the path is shown

A subagent's request that is taller than the terminal does not reach the phone at all.

Some differences cannot be seen in the dialog, so they are not compared:

- the content of lines that `agy` leaves out, and in a long edit also how many are missing at the end
- white space, and whether a file is replaced or appended to
- the arguments of an MCP tool, what a subagent writes into a file, and the end of a subagent's command if `agy` cuts it off with `...`

The phone shows all of this as the records have it. It would show the wrong call only if `agy` opened a dialog before recording its call, while an earlier call that looks the same still had no result in the records. For a file whose path goes on after two spaces and a `+` or `-`, a path that ends there can look the same in a narrow terminal. In tests with `agy` 1.5.32 and 1.6.3 on Linux, the call was always recorded first; this has not been measured on macOS and Windows.

In a notification, *Allow* asks you to unlock the phone first, and it is missing when the command is too long to be read there.

*Default* mode asks "per your permission settings": if `toolPermission` in `~/.gemini/antigravity-cli/settings.json` is `always-proceed`, `agy` runs commands without asking in every mode, and no approval reaches the phone. Set it to `request-review` to approve from the phone. While `always-proceed` is set, the phone says so above the list of modes.

## Model and mode

Both can be changed from the message box. In a terminal, the bridge does what you would do there: it presses `Shift+Tab` until the mode is right and enters `/model`. Two things follow from that:

- `/model` also makes the chosen model your default for new sessions, as it does when you type it.
- Skipping all permissions is decided when `agy` starts. To switch it on or off, open the session again in the terminal.

Unsent text in the terminal's input box is left alone; the model can be changed once it is gone. While the list of agents (`Alt+[`, `agy` 1.6) is open beside the chat, the phone types nothing. Terminal tabs opened before an update of Grawd have to be opened again.

Outside of a terminal, the daemon remembers the mode you have chosen for a session in `~/.config/grawd/modes.json`. An idle `agy acp` is closed after 15 minutes; the session keeps its mode when it is opened again, and stays among the active ones until you archive it. A fork starts in the mode of the session it came from, except that skipping all permissions is never passed on.

## Sending while the terminal has unsent text

What the phone types is added to what is in the input box, and `Enter` would send both as one message. So the daemon looks at the box first. If it has text in it, nothing is typed, and the message returns to the phone. That can be text you have typed on the PC, or the message that `agy` puts there after a `/rewind`. The same goes for the shell mode (`!`), and for taking a message out of the queue, for which `agy` would replace the text in the box. The hints that `agy` writes into the empty box after `Shift+Tab` do not count.

The daemon reads this from the screen as `agy` 1.5.32 draws it, so it needs a tab that was opened with bridge protocol 3 or newer.

## Mentioning files

Typing `@` suggests files and folders from the working folder of the session. In a Git repository these are the tracked and new files, without what `.gitignore` leaves out. Elsewhere the search goes six levels deep and skips hidden folders and `node_modules`; for a session in the home directory it only lists the top level.

`agy` treats the result differently, measured with 1.5.32 on Linux:

- **Outside of a terminal**, `agy acp` leaves `@src/a.txt` as plain text. The daemon therefore adds a link to every mentioned file that exists in the working folder. The phone does not show these links.
- **In a terminal**, the mention is typed as plain text. The agent can open the file, but `agy` does not announce it to the model as it does for a file picked from its own list.

`agy` opens that list while a message ends in a mention, and `Enter` would then pick a file instead of sending. The bridge closes it with a space first; terminal tabs opened before this update have to be opened again for that.

## Commands and rewinding

The phone answers `/model`, `/mode`, `/usage`, `/diff`, `/tasks`, `/agents` and `/artifact` with a sheet of its own. Commands that only open a panel in the terminal or change what it shows, such as `/resume`, `/config` or `/rewind`, are refused, and nothing is sent. Outside of a terminal they would reach the model as plain text.

After a `/rewind` on the PC, the messages it took back disappear from the phone as well: with the next message at once, without one about two seconds later. *Stop* sends `Esc` only while a turn is running and never twice in quick succession, because that is the shortcut for rewinding.

## Panels and other programs in the terminal

When a panel such as `/tasks` or `/resume` is open in the terminal, or an editor that `agy` has started, typed text would go there. The phone then shows a line above the message box: you can go on writing, but sending waits.

- **Show** opens the screen of the terminal, only to look at. It is read when you ask for it.
- **Close** presses `Esc` in the terminal, once each time you tap it. It is offered for the panels of `agy` only. An editor or any other program has to be closed on the PC, and so does the list of agents beside the chat (`agy` 1.6).

This works in every tab that was opened with bridge protocol 3 or newer; what keys can be pressed, and when, is listed under *Security*.

## Stopping background tasks and subagents

- **In a terminal**, commands in the background and subagents can be stopped one at a time: a command from its details, a subagent from its row. `agy` offers this only in its own panels, so the bridge opens `/tasks` or `/agents` for a moment, moves the cursor to the right row and presses the key for stopping. Measured with 1.5.32 on Linux, both panels open at once while a turn is running, and the turn goes on. `agy` does not ask again, so the phone does.
- **Outside of a terminal**, `agy acp` can only stop everything together: the turn, the background tasks and the subagents. The phone offers just that.

What is stopped has to be certain:

- A command has to be the only running one in the list with the same text and a start time that fits. `agy` cuts long commands off, so two that begin alike and started at about the same time cannot be told apart. Then nothing is stopped.
- A subagent is stopped on its own page, the only place where `agy` shows its id. Its name just decides where to look first.
- The key is only typed while the screen is exactly what was read a moment ago, including the row that the cursor is on. If you move the cursor or close the panel on the PC meanwhile, nothing is stopped.

The phone shows something as stopped once `agy` has confirmed it: on the screen, or in its own records. Grawd never ends a process itself. Nothing is typed while an approval, a question or a panel is open, or while there is unsent text in the input box. Timers can only be stopped on the PC, because `agy` does not record what became of them.

Terminal tabs opened before this update have to be opened again for stopping: older bridges cannot tell which row the cursor is on.

Background tasks end with their `agy`. If nobody has a session open any more and it has been silent for ten minutes, its tasks are shown as stopped.

## Renaming

- **In a terminal**, the bridge types `/rename` the way you would, and `agy` keeps the name. The rules are those of `/model`: unsent text in the input box is left alone, and nothing is typed while a turn is running or a dialog or panel is open.
- **Outside of a terminal**, `agy` cannot be asked to rename a session. The name is then kept in `~/.config/grawd/titles.json` and only Grawd shows it. As soon as `agy` gives the session a new title itself, that one counts. This includes the title that `agy` makes up after the first message of a new session.

Grawd never writes to `agy`'s own files.

## Forking from a message

*Fork from here* in the menu of a message opens a new session with everything before that message, and puts its text into the message box. The session itself stays as it is; it may even be open in a terminal, where nothing is typed. Both work in the same folder: files are not copied. It takes `agy` 1.5.28 or newer and a session without a running turn.

The daemon uses `session/fork` of `agy acp`. The place to fork at goes into a field that `agy` does not document and would silently ignore if it changed, which would copy the whole session. So the daemon counts the steps of the new session, and deletes it again if they are not the expected ones.

A fork's transcript only begins with its first new message. The phone gets the messages before from the transcript of the session it came from, as that was at the time of the fork. If that session has been deleted, they are missing.

## Deleting a session

`agy conversations clean` deletes a session and its subagents, but leaves their files in `~/.gemini/antigravity-cli/brain/` behind: transcripts, artifacts, uploaded images and logs. The daemon therefore deletes those folders as well, once `agy` has confirmed the deletion. This cannot be undone. Only sessions that are deleted on the phone are treated like this.

## Searching in a chat

The search looks through the whole session, not only the part that the phone has loaded, but not through thoughts and tool output. It finds plain text; upper and lower case, accents and the Turkish `ı` and `i` make no difference. Messages taken back by a rewind are not found, those inherited by a fork are.

## Notifications

You are notified when a turn finishes and when the agent needs an approval or an answer. You can allow, deny, choose an answer or reply right in the notification.

For that to work while you use other apps, turn on *Settings → Notifications → Stay connected in the background*. Without it, Android cuts Grawd off soon after you leave it. It is off by default because Android requires a permanent notification for it. While it is on, you also hear about a lost connection. Turning it on also asks to exempt Grawd from battery optimization: without that, alerts wait until a sleeping phone wakes up. Xiaomi phones additionally need *Autostart* for Grawd, or the link returns after a restart or an update only once you open the app.

## Security

- All traffic is TLS. The daemon creates its own key in `~/.config/grawd/tls/`; the pairing link carries the key's fingerprint, and the app talks to nothing else. This works the same over Wi-Fi, Tailscale and USB because it does not depend on addresses or names.
- A pairing link opened on the phone only takes effect after confirmation. Compare the fingerprint with the output of `npm run pair`.
- The access token is stored encrypted with the Android Keystore and is only sent in the `Authorization` header. It does not expire by itself; renew it with `--rotate-token` or in the app under *Settings → Workstation*.
- Whoever has the token can run commands on the PC through `agy`. File previews are limited to the home directory, without credential folders such as `~/.ssh` or browser profiles.
- The file search for `@` only covers the working folder that the session itself has; the phone cannot name another one. It returns relative names, never contents, and leaves out credential folders and links that lead out of the working folder.
- Looking at a session never runs commands that its repository configures, such as Git filters, hooks or a file system monitor. The file search is held to the same. Filters from your own Git configuration, such as Git LFS, keep working.
- While a terminal shows a question or an approval, the daemon types no prompt into it, because Enter would answer the dialog. Only an answer to exactly that question or approval is typed.
- The same goes for the panels of `agy`, such as `/tasks`, `/resume` or `/rewind`, and for an editor that it has opened: as long as the input box does not have the keyboard, the phone types no text.
- There is no remote keyboard. The phone can press a single key by itself, `Esc`, and names it; the daemon decides whether it is typed. It is, only if all of this is true:
  - A panel of `agy` is open that the daemon recognises. In the input box `Esc` would stop the turn, and nobody knows what another program does with it.
  - Nothing on the screen looks like an approval or a question. Any line such as `1. Yes` or `2. No` counts as an approval, also one that is only quoted in the chat, so that an approval in a form that Grawd cannot read is never answered this way.
  - The panel is the one that the phone has seen, apart from clocks and counters. The bridge compares it once more right before typing.
- The screen of a terminal can contain secrets. It is only sent to a phone that asks for it with the access token, and never pushed, logged or put into a notification. The line above the message box only has the title of the panel.
- Background tasks and subagents are only stopped through `agy`, as described above. The keys for that are not available to the phone by themselves.

## What has been tested

| | Status |
| --- | --- |
| Linux (systemd) and Android 16 | Used daily, tested end to end with the real `agy` 1.5 and 1.6 |
| Android 9 | Pairing and a full session, in an emulator |
| Ubuntu, macOS 26, Windows Server 2022 and 2025 | Installing, using, updating and removing the daemon, automatically on every change, with a stand-in for `agy` |
| Live terminal sync on macOS, Windows Server 2022 and 2025 | Tested with the real `agy` 1.6.3 and a stand-in for its model: prompts, questions, approvals, subagents, mode, model, stopping and closing |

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
