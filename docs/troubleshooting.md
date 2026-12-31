---
title: Troubleshooting
description: Common problems and what to check.
order: 9
---

# Troubleshooting

## Server

| What the console says | What to do |
| --- | --- |
| `server-name in config.yml is empty` or another setting | Fix that setting and restart. |
| `No connection to the relay at ...`, and no `Connected to the relay` after it | The plugin says this once and keeps trying. Open the page in a browser. If it does not load, look at the relay. If it does, check that `relay-url` starts with `wss://` and ends with `/backend`, and that your web server passes WebSockets. |
| `No connection to the relay`, then `Connected` seconds later | Nothing. A service in between closed the connection, and the plugin came back by itself. |
| `The relay rejected secret or server name` | `secret` must be the relay's `BACKEND_SECRET`, exactly. |
| `Another server connected to the relay as ...` | Two servers have the same `server-name`. |
| `The relay runs another VoiceGate version` | Update the relay and the plugin to the same version. |

## Players

| Problem | What to check |
| --- | --- |
| "Voice chat is not available right now" | The server is not connected to the relay. See above. |
| `/voice` is an unknown or blocked command | Allow it in your command blocker, and see if another plugin has the same command. |
| "This page needs a secure connection" | The page was opened with `http://`. Use the `https://` address. |
| The microphone is blocked | Allow it for the page in the browser's site settings, then press Try again. |
| Others stop hearing a phone player when Minecraft opens | The floating window is closed. Open it before switching to Minecraft. |
| The player hears themselves | Another player's microphone picks up their speaker. Earphones fix it. |
| Nobody is heard, but voice is on | Stand closer, and check that `voicechat.listen` is not denied. On the page, look at Deafen and the volumes. |
| The page says voice moved somewhere else | The page is open in another tab or on another device. "Use it here" takes voice back. If another device was linked, it shows a new code first. |
| The page keeps saying "Connection lost. Reconnecting…" | Your web server does not pass WebSockets on `/ws`, or too many pages come from one address (`MAX_PER_ADDRESS`). |

## Relay

The relay stops at startup if a required setting is missing, and says which one: `docker compose logs relay`.

If the page is not reachable with Docker Compose, look at `docker compose logs caddy`. Usually the domain does not point at the machine yet, or a firewall blocks port 80 or 443.

Warnings that start with `Skipped` are about a file in your [page folder](customization.md#files).
