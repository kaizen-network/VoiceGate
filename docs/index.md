---
title: Overview
description: VoiceGate lets Java and Bedrock players join Simple Voice Chat from a web browser, without installing the mod.
order: 1
---

# VoiceGate

VoiceGate lets players join Simple Voice Chat from a web browser, without installing the mod. It works for Java players and for Bedrock players who join through Geyser. They hear nearby players and talk back like anyone who has the mod.

![A browser and the game servers both connect to the relay. The plugin on each game server hands the audio to Simple Voice Chat.](images/how-it-works.webp)

## Features

- Proximity voice with direction and distance. Whispers are heard, but players on the page cannot whisper themselves.
- Groups: join, leave, and create them. A group with a password can be joined on the page only if it was created on the page.
- Linking with a 6-digit code. Bedrock players get a form for it, and Java 1.21.6 and newer gets a dialog box. The same browser comes back without a code for 7 days.
- Mute, deafen, automatic or push-to-talk, a choice of microphone and speaker, and a volume slider for each player.
- A floating window on Android that keeps voice running while Minecraft is in front.
- One relay for the whole network. Voice follows a player from server to server.
- Vanished players and spectators nearby are not heard or named on the page.
- A page you can make your own: name, colors, logo, tab icon, texts, languages, and CSS. See [customizing the page](customization.md).

![The voice page on a computer, with the mute button, the players nearby with a volume slider each, and the list of groups](images/live-desktop.png)

## The parts

| Part | What it does |
| --- | --- |
| Relay | A small web server that you run once. It serves the voice page and passes audio between browsers and game servers. |
| Plugin | Goes on every Paper server that has Simple Voice Chat, and connects it to the relay. |
| Page | What players open in their browser. It comes with the relay. |

## Start here

- [Installation](installation.md)
- [Configuration](configuration.md)
- [Customizing the page](customization.md)
- [Compatibility](compatibility.md)
