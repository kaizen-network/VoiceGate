---
title: Configuration
description: Every setting of the plugin and the relay.
order: 3
---

# Configuration

## Plugin

`plugins/VoiceGate/config.yml` on each game server. Changes take effect after a restart.

| Setting | Default | What it does |
| --- | --- | --- |
| `relay-url` | `wss://voice.example.com/backend` | The relay's address for game servers: your page's address with `wss://` and `/backend`. |
| `server-name` | empty | A name for this server, for example `survival`. Every server needs its own. Players see it on the page. VoiceGate does not connect while it is empty. |
| `secret` | empty | The same value as `BACKEND_SECRET` on the relay. |
| `command` | `voice` | The player command: lowercase letters, digits, `_`, or `-`. Set `VOICE_COMMAND` on the relay to the same name. |
| `aliases` | `[vc]` | Other names for the command. |
| `page-url` | `https://voice.example.com` | The page's address, shown when a player types the command. |
| `messages` | English and Indonesian | What players read in the game, by language. |

### Messages

Players get the messages in their game language. To add one, copy the `en` block and name it after the language, for example `es`, or `pt_br` for one country. A text you leave out is shown in English. Put Norwegian in quotes (`"no"`), because YAML reads a bare `no` as false.

`{command}` becomes the command's name. In `prompt`, `{url}` becomes `page-url`.

## Relay

The relay reads environment variables. With Docker Compose they go in `.env`. Changes take effect after a restart (`docker compose up -d`).

### Required

| Variable | What it does |
| --- | --- |
| `RELAY_SECRET` | Signs the tokens that let a browser come back without a code. At least 32 characters. If you change it, every player has to link again. |
| `BACKEND_SECRET` | Shared with the plugin on your game servers. At least 32 characters, and not the same as `RELAY_SECRET`. |

### Page

See [customizing the page](customization.md) for examples, and for texts, languages, and CSS.

| Variable | Default | What it does |
| --- | --- | --- |
| `BRAND_NAME` | `Voice` | Name at the top of the page and in the browser tab. |
| `BRAND_ACCENT` | `#22b8cf` | Main color, as `#rrggbb`. The rest of the page takes its tint from it. |
| `BRAND_THEME` | `auto` | `light`, `dark`, or `auto` to follow the player's device. |
| `BRAND_LOGO_URL` | none | `https://` address of a logo. A logo file works too. |
| `BRAND_HOME_URL` | none | Where the name and logo link to, for example your website. |
| `BRAND_FONT_DISPLAY` | `Plus Jakarta Sans` | Font for headings. |
| `BRAND_FONT_BODY` | the device's own | Font for text. |
| `DEFAULT_LANGUAGE` | `en` | Language for players whose browser asks for one the page does not have. |
| `VOICE_COMMAND` | `voice` | The command the page tells players to type. Set it to the plugin's `command`. |

`Inter` and `Plus Jakarta Sans` come with the page. Any other font name is loaded from Google Fonts, which means the player's browser contacts Google.

### Connections and files

| Variable | Default | What it does |
| --- | --- | --- |
| `CLIENT_IP_HEADER` | none | The header in which your web server passes on the player's address: `X-Forwarded-For`, or `CF-Connecting-IP` behind Cloudflare. It turns on the limit below. |
| `MAX_PER_ADDRESS` | `60` | Pages, and separately game servers, that one address may have connected at once. Players on the same mobile network can share an address, so do not set it too low. |
| `PORT` | `8080` | HTTP port. Do not change it with Docker Compose, because Caddy expects 8080. |
| `DATA_DIR` | `data` in the relay's folder | Folder for `revoked.txt` and your `page` folder. Keep it on a volume. |
| `WEB_ROOT` | `web` in the relay's folder | Folder with the page. |
| `JAVA_OPTS` | `-Xmx384m` in the Docker image | Java options. Your value replaces the default. For more than a few hundred pages at once, raise `-Xmx` and also the container's memory limit (`mem_limit` in `compose.yaml`, or `--memory`). The relay takes up to 2000 pages. |
