# Changelog

## 1.0.0 (2027-01-02)

First release: a relay that serves the voice page, and a plugin for Paper.

### Voice

- A page that lets players without the Simple Voice Chat mod hear nearby players and talk, in Chromium browsers on Android and on computers.
- 3D sound with Simple Voice Chat's own falloff over distance, also for whispers from others.
- Groups: join, leave, and create. A group with a password can be joined if it was created on the page.
- Mute, deafen, automatic or push-to-talk on a computer, a choice of microphone and speaker, and a volume for everyone and for each player.
- A floating window on phones and tablets that keeps voice running over the game. It shows the code, who is talking, and problems, and its play and pause button mutes.
- Vanished players and spectators nearby are not heard or named, and a vanished player who uses the page is not announced to anyone.
- `%voicegate_connected%` for PlaceholderAPI, so nametags and tab lists can show who uses voice from a browser.

### Linking

- A 6-digit code typed in the game: `/voice <code>`, a dialog box on Java 1.21.6 and newer, or a form for Bedrock players when Floodgate is installed. Codes last 5 minutes, and wrong tries are limited.
- The same browser comes back without a code for 7 days. Opening the page in a second tab, or linking another device, moves voice there.
- `/voice unlink` disconnects the linked browser, and it needs a new code to come back. This also works when it is someone else's.
- Voice follows the player across servers, and comes back by itself after a lost connection or a relay restart.

### Your own page

- Name, color, fonts, home link, light or dark mode, default language, and command name from the relay's settings.
- Logo, tab icon, CSS, texts, and extra languages from files. English and Indonesian are included.
- Messages in the game in any language.

### Relay

- A Docker image with a ready Compose file and automatic HTTPS, and a zip for running it without Docker.
- A limit on connections per address, and limits on how fast each page can send.
- The relay keeps one file: the UUIDs of players who linked or unlinked a browser, with the time.

### Statistics

- The plugin sends anonymous usage statistics to [bStats](https://bstats.org). No player names, UUIDs, IP addresses, or audio are sent. See [what is sent and how to turn it off](docs/security-and-privacy.md#bstats).
