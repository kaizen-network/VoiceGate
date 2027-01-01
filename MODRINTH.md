![VoiceGate: Simple Voice Chat from a browser, no mod needed](https://raw.githubusercontent.com/kaizen-network/VoiceGate/main/docs/images/banner.webp)

Let players join [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat) from a web browser, without installing the mod. VoiceGate works for Java players and for Bedrock players who join through Geyser, also on the same phone they play on.

**You also need to run the relay**, a small web server that serves the voice page. It needs a domain and comes as a Docker image with a ready Compose file. See the [installation guide](https://kaizenmc.id/software/voicegate/installation).

![The voice page on a computer, with the mute button, the players nearby with a volume slider each, and the list of groups](https://raw.githubusercontent.com/kaizen-network/VoiceGate/main/docs/images/live-desktop.png)

## Features

- Proximity voice with direction and distance. Whispers are heard, but players on the page cannot whisper themselves.
- Groups: join, leave, and create them. A group with a password can be joined on the page only if it was created on the page.
- Players link their browser with a 6-digit code: `/voice <code>`, a dialog box on Java 1.21.6 and newer, or a form on Bedrock. The same browser comes back without a code for 7 days.
- Mute, deafen, automatic or push-to-talk, and a volume slider for each player.
- A floating window on Android that keeps voice running while Minecraft is in front.
- One relay for the whole network. Voice follows a player from server to server.
- Your own name, colors, logo, texts, languages, and CSS on the page. English and Indonesian are included.
- Vanished players and spectators nearby are not heard or named.
- Audio goes through your own relay, and is never stored or decoded on the way.

VoiceGate sends anonymous usage statistics to bStats, with no player names or IP addresses. See [what is sent and how to turn it off](https://kaizenmc.id/software/voicegate/security-and-privacy#bstats).

## Requirements

- Paper or Purpur 1.21.11 or newer, on Java 21 or newer (Minecraft 26.1 and newer need Java 25). Folia is not supported.
- Simple Voice Chat 2.6.11 or newer on the same server.
- For the relay: a domain, and a Linux server with Docker, or any machine with Java 21 or newer.
- For players: Chrome, Edge, or another Chromium browser on Android or a computer. iPhone and iPad are not supported.
- Optional: Floodgate for the Bedrock form, ViaVersion to recognize older Java clients, and PlaceholderAPI for the `%voicegate_connected%` placeholder.

See [compatibility](https://kaizenmc.id/software/voicegate/compatibility) for tested versions and limits.

## Quick start

1. Set up the [relay](https://kaizenmc.id/software/voicegate/installation).
2. Put VoiceGate in `plugins/` on every server that has Simple Voice Chat, and start it once.
3. In `plugins/VoiceGate/config.yml`, set `relay-url`, `server-name`, `secret`, and `page-url`, and restart.
4. Open your voice page, press Start, and type `/voice <code>` in the game.

## Links

- [Documentation](https://kaizenmc.id/software/voicegate)
- [Customizing the page](https://kaizenmc.id/software/voicegate/customization)
- [Security and privacy](https://kaizenmc.id/software/voicegate/security-and-privacy)
- [Changelog](https://github.com/kaizen-network/VoiceGate/blob/main/CHANGELOG.md)
- [Source code](https://github.com/kaizen-network/VoiceGate)

Licensed under GPL-3.0-only. VoiceGate is a separate project and is not made or endorsed by the author of Simple Voice Chat.
