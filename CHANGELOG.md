# Changelog

## 1.0.0 (unreleased)

First release: a relay that serves the voice page, and a plugin for Paper.

### Voice

- A page that lets players without the Simple Voice Chat mod hear nearby players and talk, in Chromium browsers on Android and on computers.
- 3D sound with Simple Voice Chat's own falloff over distance, whispering, and groups: join (with a password), leave, and create.
- Mute, deafen, automatic or push-to-talk on a computer, a choice of microphone and speaker, and a volume for everyone and for each player.
- A floating window on phones and tablets that keeps voice running over the game. It shows the code, who is talking, and problems, and its play and pause button mutes.
- Vanished players and spectators nearby are not heard or named, and a vanished player who uses the page is not announced to anyone.

### Linking

- A 6-digit code typed in the game: `/voice <code>`, a dialog box on Java 1.21.6 and newer, or a form for Bedrock players when Floodgate is installed. Codes last 5 minutes, and wrong tries are limited.
- The same browser comes back without a code for 7 days. Opening the page in a second tab or device moves voice there.
- `/voice unlink` disconnects the linked browser for good, also when it is someone else's.
- Voice follows the player across servers, and comes back by itself after a lost connection or a relay restart.

### Your own page

- Name, color, fonts, home link, light or dark mode, default language, and command name from the relay's settings.
- Logo, tab icon, CSS, texts, and extra languages from files. English and Indonesian are included.
- Messages in the game in any language.

### Relay

- A Docker image with a ready Compose file and automatic HTTPS, and a zip for running it without Docker.
- A limit on connections per address, and limits on how fast each page can send.
- Only the list of unlinked tokens is kept on disk.
