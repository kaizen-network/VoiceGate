---
title: How it works
description: How a browser is linked to a player, and what audio passes through.
order: 6
---

# How it works

![A browser and the game servers both connect to the relay. The plugin on each game server hands the audio to Simple Voice Chat.](images/how-it-works.webp)

The browser and every game server connect to the relay. Game servers connect outwards, so they need no open port for VoiceGate.

## Linking

1. The player presses Start on the page. The relay gives the page a 6-digit code.
2. The player types `/voice <code>` in the game. The plugin sends the code to the relay, together with who typed it.
3. The relay links that page to that player and gives the page a signed token, valid for 7 days. With the token, the same browser starts without a code.

A player has one linked page at a time. Opening the page in a second tab moves voice there. Linking another browser or device also moves voice there, and the first one then needs a new code.

## Audio

What Simple Voice Chat would send to the player's mod goes to the page instead, along with where it comes from. The page plays it in 3D, with Simple Voice Chat's own falloff over distance. The player's microphone goes the other way, into Simple Voice Chat as if the mod had sent it, so its distance, permission, and group rules apply.

Audio stays in Opus the whole way. The relay and the game servers pass it on without decoding or storing it.

## When voice pauses

| Situation | What happens |
| --- | --- |
| The player leaves the server | The page waits and starts again by itself when they are back |
| The player switches servers | Voice follows, if the other server has VoiceGate too |
| The player joins with the Simple Voice Chat mod | The page pauses, so nobody is heard twice |
| The connection drops | The page and the game servers connect again by themselves, usually within seconds |
| The relay restarts | The same. Nobody needs a new code. |

A game server's connection can be closed from time to time by a service in between, such as Cloudflare. The server log then shows `No connection to the relay`, followed by `Connected to the relay` a second or two later.

## Hidden players

Vanished players (hidden with Bukkit's `hidePlayer`) and spectators nearby are not heard on the page, the same as with the mod. In a shared group they are heard as "Someone". A hidden player who uses the page is not shown as connected to anyone.

## Phones

A phone stops a page's microphone a few seconds after another app comes to the front. A floating window keeps it going, so on phones the page asks the player to open it first. Its play and pause button mutes and unmutes.
