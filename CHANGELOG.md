# Changelog

## 0.1.0 (unreleased)

First release: a relay with the voice page, and a plugin for Paper.

### Added

- A voice page that lets players without the Simple Voice Chat mod hear nearby players and talk, from Chromium-based browsers on Android and desktop.
- Linking by a 6-digit code typed in the game: `/voice <code>`, a dialog box on Java 1.21.6 and newer, or a form for Bedrock players when Floodgate is installed. Codes last 5 minutes, and wrong tries are limited.
- The same browser comes back without a new code for 7 days. Opening the page in a second tab or device moves voice there. Unlinking, or linking again with a new code, stops older copies of the page from coming back.
- 3D sound for players and sounds near the player, at Simple Voice Chat's own volume, plus whisper and group audio.
- `/voice unlink` in the game disconnects the linked browser for good, also when it is someone else's.
- Mute, deafen, automatic or push-to-talk on desktop, microphone and speaker choice, volume for everyone and for each speaker, and who is talking now. Deafen stays on across servers and reconnects.
- A floating window on phones and tablets that keeps the code, mute state, connection problems and who is talking on screen over the game, with mute on its play and pause buttons. The page asks for it whenever it is closed.
- Vanished players and spectators nearby are not heard on the page and never named, and a vanished player who uses web voice is not announced to anyone.
- Groups from the page: list, join (with a password), leave and create, under Simple Voice Chat's `voicechat.groups` permission.
- Voice follows the player across servers and back after a relay restart, without a new code.
- Page text in English and Indonesian, and branding (name, logo, accent color, fonts, home link, command name) from the relay's environment.
- The relay as a Docker image. It keeps only the list of unlinked tokens on disk and limits how fast each page can send.
