---
title: Compatibility
description: Browsers, tested server versions, and how VoiceGate works with other plugins.
order: 7
---

# Compatibility

## Browsers

| Browser | Support |
| --- | --- |
| Chrome, Edge, and other Chromium browsers on Android | Supported. Voice and Minecraft on one phone work through the floating window. |
| Chrome, Edge, and other Chromium browsers on a computer | Supported |
| Firefox on a computer | May work, not tested. There is no floating window. |
| Safari, and every browser on iPhone and iPad | Not supported |

The page needs HTTPS.

## Tested servers

| Server | Simple Voice Chat | Result |
| --- | --- | --- |
| Paper 1.21.11 build 132 | 2.6.11 | All automated checks pass, with the real page in Chrome |
| Paper 26.3 build 277 | 2.6.27 | All automated checks pass, with the real page in Chrome |
| Paper 26.3 build 278 | 2.6.24 | All automated server checks pass |
| Purpur 26.3 | 2.6.27 | All automated server checks pass |

The automated checks run behind Velocity 3.5.1, with the servers and the plugin on Java 25. BungeeCord should work, since the proxy does not take part, but it is not tested. Folia is not supported.

## Players

- **Java:** any version that can join the server. The dialog box for the code needs 1.21.6 or newer. Older clients type `/voice <code>`.
- **Bedrock:** through Geyser. With Floodgate they get a form for the code.
- **With the Simple Voice Chat mod:** nothing changes. They hear browser players and are heard by them.

## Other plugins

| Plugin | Notes |
| --- | --- |
| PlaceholderAPI | Optional. Adds `%voicegate_connected%`, see [the placeholder](commands.md#placeholder). |
| Vanish plugins | Work if they hide players with Bukkit's `hidePlayer`, which the usual ones do |
| Plugins that play sound through Simple Voice Chat | Sound at a place, or from a player, is heard in the right direction. Sound attached to something else, such as a mob, is heard everywhere at full volume on the page. |
| Command blockers and tab-complete filters | Allow `/voice` and `/vc` |
| Plugins with their own `/voice` or `/vc` | Change `command` and `aliases` in the [configuration](configuration.md#plugin) |
