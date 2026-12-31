---
title: Installation
description: Set up the relay with Docker or without it, then connect your game servers.
order: 2
---

# Installation

## Requirements

| Part | Needs |
| --- | --- |
| Plugin | Paper or Purpur 1.21.11 or newer, Java 21 or newer, Simple Voice Chat 2.6.11 or newer |
| Relay | A domain or subdomain with HTTPS, and Docker or Java 21 or newer. About 640 MB of memory. |

Floodgate and ViaVersion are optional. With Floodgate, Bedrock players get a form for the code. With ViaVersion, the plugin can tell which Java players are too old for the dialog box and shows them a chat message instead.

The relay does not have to run next to a game server. It only has to be reachable over HTTPS, by players and by your game servers.

## 1. Start the relay

Choose the one that fits your server.

### Docker, with HTTPS included

Use this when nothing else on the machine uses ports 80 and 443.

1. Point your domain at the machine, for example `voice.example.com`.
2. Download [`compose.yaml`](../compose.yaml) and [`.env.example`](../.env.example) into an empty folder, and rename `.env.example` to `.env`.
3. In `.env`, set `VOICE_DOMAIN`, `RELAY_SECRET`, and `BACKEND_SECRET`. The secrets must differ and need at least 32 characters. `openssl rand -hex 32` makes one.
4. Run `docker compose up -d`.

Caddy gets the HTTPS certificate by itself. Open `https://voice.example.com`: the page should show a Start button.

### Docker, behind your own web server

Run only the relay, and let your web server handle HTTPS:

```
docker run -d --name voicegate-relay --restart unless-stopped \
  -p 127.0.0.1:8080:8080 -v voicegate-data:/app/data --memory 640m \
  -e RELAY_SECRET=<first secret> \
  -e BACKEND_SECRET=<second secret> \
  -e CLIENT_IP_HEADER=X-Forwarded-For \
  ghcr.io/kaizen-network/voicegate-relay:1
```

Then pass the domain on to it. For nginx:

```
location / {
    proxy_pass http://127.0.0.1:8080;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Host $host;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_read_timeout 120s;
}
```

Any web server works if it passes WebSocket connections on `/ws` and `/backend` and does not close quiet ones within 30 seconds.

### Without Docker

1. Download `VoiceGate-Relay-<version>.zip` from the [releases](https://github.com/kaizen-network/VoiceGate/releases) and unpack it.
2. Set `RELAY_SECRET` and `BACKEND_SECRET` as environment variables, and any other [relay setting](configuration.md#relay) you want.
3. Start `bin/relay` (`bin\relay.bat` on Windows). It listens on port 8080 and keeps its data in the `data` folder next to `bin`.
4. Put a web server with HTTPS in front, as above.

### Behind Cloudflare

Leave WebSockets turned on in Cloudflare, which is the default. If Cloudflare is the only way to reach the relay, set `CLIENT_IP_HEADER` to `CF-Connecting-IP`.

## 2. Install the plugin

Do this on every Paper server that has Simple Voice Chat. The proxy needs nothing.

1. Put `VoiceGate-Paper-<version>.jar` from the [releases](https://github.com/kaizen-network/VoiceGate/releases) in `plugins/`, and start the server once.
2. Edit `plugins/VoiceGate/config.yml`:

```yaml
relay-url: "wss://voice.example.com/backend"
server-name: "survival"
secret: "<BACKEND_SECRET from the relay>"
page-url: "https://voice.example.com"
```

3. Restart. The console says `Connected to the relay as survival`.

Give every server its own `server-name`. On a proxy network, use the name the proxy has for it. A single server without a proxy can use any name.

If a plugin on your server blocks unknown commands, allow `/voice` and `/vc`.

## 3. Try it

1. Open your voice page and press Start.
2. Join the server and type `/voice` followed by the code on the page.
3. Stand near a player who has the Simple Voice Chat mod, or link a second browser with another account, and talk.

If something does not work, see [troubleshooting](troubleshooting.md).

## Updating

Update the relay and the plugin together, and read the [changelog](../CHANGELOG.md) first.

- Docker Compose: `docker compose pull`, then `docker compose up -d`.
- Without Docker: unpack the new version, and move your `data` folder over.
- Plugin: replace the jar and restart. Your `config.yml` is kept, and a message that a new version adds has its default text.

If the two versions do not fit together, the server log says so, and pages that are still open ask the player to reload.
