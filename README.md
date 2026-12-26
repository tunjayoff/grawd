<p align="center">
  <img src="docs/grawd.png" alt="Grawd, a small rainbow pixel robot, sliding down a pixel-art arch" width="260">
</p>

<h1 align="center">Grawd</h1>

<p align="center">
  <b>Claude Mobile, but for Antigravity.</b><br>
  Seamless integration between the Antigravity CLI and your phone.
</p>

<p align="center">
  <a href="#let-your-agent-install-it">Install</a> ·
  <a href="https://github.com/tunjayoff/grawd/releases/latest">Download the APK</a> ·
  <a href="docs/how-it-works.md">How it works</a>
</p>

<p align="center">
  <img src="docs/demo.webp" alt="A task is typed into agy in a terminal. The agent asks where to show the high score, the question is answered on the phone, the terminal carries on, and the phone shows the diff." width="900">
</p>
<p align="center"><sub>One real session, recorded on both screens at once and sped up. The question is asked in the terminal and answered on the phone.</sub></p>

## What is it?

An Android app and a small daemon for your PC. Every `agy` session on that PC shows up on your phone, live. You can read along, reply, answer questions, queue the next message, check the diff, or start something new in any folder.

## Why?

I love working with Antigravity. After the way Anthropic has acted over the last few months, I moved over to it completely.

There was one thing from the Claude side that I kept missing: how seamlessly my phone and my computer worked together. Start something at the desk, get up, carry on from the phone. Back then, Antigravity on a phone meant its web app, added to the home screen. It was not the same, so I built it myself.

Google has since released [Antigravity Mobile](https://antigravity.google/docs/remote-control/), a native app. Grawd remains the open source one: the phone connects straight to your PC, needs no Google sign-in, and works from Android 9 on.

If Grawd reminds you of Claude, that is on purpose. The interface follows the app I missed, the arch is a nod to Antigravity, and Grawd himself is a nod to Clawd.

What mattered to me while building it:

- **The terminal stays yours.** You keep using plain `agy`, and it looks and works as before.
- **One session, two screens.** Nothing is copied or handed over. What you type on the phone appears in the terminal, and the other way round.
- **Your PC is the server.** The phone talks to it directly over Wi-Fi, Tailscale or USB. There is no Grawd account, no cloud and no relay in between.

## What it does

- **Live sessions:** streaming replies, thinking, tool calls and plans
- **Whole conversations:** scroll up to the first message, however long the session is
- **Questions:** answer with a tap or in your own words, also when they were asked in the terminal
- **Approvals:** allow or deny commands, file changes and tools, also when `agy` asks in the terminal, for itself or for a subagent
- **Model and mode:** switch them from the message box, also while the session is open in a terminal
- **Message queue:** line up the next message while the agent works, or send it right away
- **Git diff and file preview:** see what changed before you say "looks good"
- **New sessions from anywhere:** pick a folder on the PC, a model and a mode
- **Notifications** when a turn ends or the agent needs you, with Allow, Deny and Reply right there
- **Search** through all your past conversations
- **Update notice** when a new release is out, with its notes. You can skip a version
- **Photos, voice input and slash commands** in the message box
- English and Turkish, dark and light

<table>
  <tr>
    <td width="25%"><img src="docs/screens/sessions.webp" width="200" alt="Home screen with one running and three finished sessions"></td>
    <td width="25%"><img src="docs/screens/question.webp" width="200" alt="The agent asks where the high score should be displayed"></td>
    <td width="25%"><img src="docs/screens/chat.webp" width="200" alt="The finished turn with a summary of the changed files"></td>
    <td width="25%"><img src="docs/screens/diff.webp" width="200" alt="Git diff of the three changed files"></td>
  </tr>
  <tr>
    <td align="center"><sub>All sessions at a glance</sub></td>
    <td align="center"><sub>The agent needs you</sub></td>
    <td align="center"><sub>Done</sub></td>
    <td align="center"><sub>What did it change?</sub></td>
  </tr>
</table>

## Let your agent install it

You have an agent. Paste this into `agy`, or any other coding agent on the PC:

```text
Install Grawd on this computer: https://github.com/tunjayoff/grawd
It connects the Antigravity CLI (agy) on this PC to an Android app.

1. Detect my operating system. Ask me where to clone the repository, then clone it.
2. Read the guide for my system and follow it: docs/install-linux.md, docs/install-macos.md
   or docs/install-windows.md. Read each script before you run it and tell me in one or two
   sentences what it will change.
3. Check the requirements first. If something is missing, ask me before you install it.
4. Ask me before anything that needs sudo or administrator rights, such as firewall rules,
   and before you edit my shell's startup file for live terminal sync.
5. Verify the result: https://127.0.0.1:7337/healthz must answer with "ok": true. The
   certificate is self-signed, so curl needs -k for this one local check.
6. Do NOT run "npm run pair" and do not open ~/.config/grawd. They contain the key to this
   PC, which does not belong in a chat. Tell me to run the command myself, in my own terminal.
7. Finish with what I have to do on the phone: install the APK from the latest release, open
   the pairing link and compare the fingerprint.

Do not change my agy settings.
```

### Don't trust your agent?

Fair. Set it up by hand, it takes a few commands:

| [**Linux**](docs/install-linux.md) | [**Windows**](docs/install-windows.md) | [**macOS**](docs/install-macos.md) |
| :---: | :---: | :---: |
| systemd | Windows 10 and 11 | launchd |

You need an Android 9+ phone, Node.js 22.16+ or 24+, and `agy`, signed in.

## Before you pair

Whoever holds the pairing link can run commands on your PC through `agy`. Treat it like a password. All traffic is encrypted and the app only talks to the PC whose fingerprint you confirmed. The one exception: it asks GitHub for the latest Grawd release, at most every six hours unless you tap refresh in the settings. The details are in [How it works](docs/how-it-works.md#security).

## License

[MIT](LICENSE). Grawd is an independent project. It is not affiliated with or endorsed by Google or Anthropic. Antigravity, Claude and Clawd belong to their respective owners.
