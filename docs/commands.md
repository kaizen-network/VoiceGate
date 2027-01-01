---
title: Commands and permissions
description: The player command, the Simple Voice Chat permissions that count for browser players, and the placeholder.
order: 5
---

# Commands and permissions

## Commands

The name `voice` and the alias `vc` can be changed in the [configuration](configuration.md#plugin).

| Command | What it does |
| --- | --- |
| `/voice` | Shows the page's address and asks for the code: in a form on Bedrock, in a dialog box on Java 1.21.6 and newer, and in chat otherwise |
| `/voice <code>` | Links the browser that shows this code |
| `/voice unlink` | Disconnects the linked browser and stops it from coming back, for example after typing a code that someone else sent |

Every player can use the command. A code works once and for 5 minutes. After 5 wrong codes, a player has to wait up to a minute.

## Permissions

Browser players follow Simple Voice Chat's own permissions, so there is nothing new to set up.

| Permission | Default | What it allows |
| --- | --- | --- |
| `voicechat.listen` | everyone | Hearing others |
| `voicechat.speak` | everyone | Talking |
| `voicechat.groups` | everyone | Joining and creating groups on the page |

## Placeholder

With [PlaceholderAPI](https://modrinth.com/plugin/placeholderapi) installed, nametags, tab lists, and scripts can show who uses voice from a browser.

| Placeholder | Value |
| --- | --- |
| `%voicegate_connected%` | `true` while the player is in voice chat through the page, otherwise `false` |

Simple Voice Chat has its own placeholders, which stay empty until you give them a text in `plugins/voicechat/translations.properties`. `%voicechat_installed%` only shows its text for players with the mod, so use it together with `%voicegate_connected%` to find everyone who has voice chat. `%voicechat_disabled%` also works for browser players, and shows its text while they are deafened.
