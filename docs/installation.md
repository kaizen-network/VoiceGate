---
title: Installation
description: Set up the relay with Docker or without it, then connect your game servers.
order: 2
---

# Installation

## Requirements

| Part | Needs |
| --- | --- |
| Plugin | Paper or Purpur 1.21.11 or newer, Java 21 or newer (Minecraft 26.1 and newer need Java 25), Simple Voice Chat 2.6.11 or newer |
| Relay | A domain or subdomain with HTTPS, and Docker or Java 21 or newer. About 640 MB of memory. |

Floodgate, ViaVersion, and PlaceholderAPI are optional. With Floodgate, Bedrock players get a form for the code. With ViaVersion, the plugin can tell which Java players are too old for the dialog box and shows them a chat message instead. With PlaceholderAPI, other plugins can show [who uses voice from a browser](commands.md#placeholder).

The relay does not have to run next to a game server. It only has to be reachable over HTTPS, by players and by your game servers.

## 1. Start the relay

Choose the one that fits your server.

### Docker, with HTTPS included

Use this when nothing else on the machine uses ports 80 and 443.

1. Point your domain at the machine, for example `voice.example.com`, and open ports 80 and 443 in the firewall. Use an A record (IPv4) only: Docker can make all IPv6 visitors look like one address, and they would then share one limit.
2. Download [`compose.yaml`](../compose.yaml) and [`.env.example`](../.env.example), and make a `page` folder next to them:

   ```
   mkdir voicegate && cd voicegate && mkdir page
   curl -O https://raw.githubusercontent.com/kaizen-network/VoiceGate/main/compose.yaml
   curl -o .env https://raw.githubusercontent.com/kaizen-network/VoiceGate/main/.env.example
   ```

3. In `.env`, set `VOICE_DOMAIN`, `RELAY_SECRET`, and `BACKEND_SECRET`. The secrets must differ and need at least 32 characters. `openssl rand -hex 32` makes one.
4. Run `docker compose up -d`.

Caddy gets the HTTPS certificate by itself. Open `https://voice.example.com` and press Start. A 6-digit code means that the relay works.

### Docker, behind your own web server

Run only the relay, and let your web server handle HTTPS. In an empty folder, make a `page` folder and a file `.env`:

```
RELAY_SECRET=<first secret>
BACKEND_SECRET=<second secret>
CLIENT_IP_HEADER=X-Forwarded-For
```

Then run this in that folder:

```
docker run -d --name voicegate-relay --restart unless-stopped \
  -p 127.0.0.1:8080:8080 --memory 640m --env-file .env \
  -v voicegate-data:/app/data -v "$PWD/page:/app/data/page:ro" \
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

Any web server works if it passes WebSocket connections on `/ws` and `/backend` and does not close quiet ones within 30 seconds. Open the page and press Start: a 6-digit code means that both work.

### Without Docker

The relay needs Java 21 or newer. These steps are for Linux with systemd, as root.

1. Download `VoiceGate-Relay-<version>.zip` from the [releases](https://github.com/kaizen-network/VoiceGate/releases). Unpack it to `/opt/voicegate`, so that `/opt/voicegate/bin/relay` exists.
2. Create a user for it: `useradd --system voicegate`, then `chown -R voicegate /opt/voicegate`.
3. Create `/opt/voicegate/relay.env`, and run `chmod 600` on it:

   ```
   RELAY_SECRET=<first secret>
   BACKEND_SECRET=<second secret>
   CLIENT_IP_HEADER=X-Forwarded-For
   JAVA_OPTS=-Xmx384m
   ```

4. Create `/etc/systemd/system/voicegate.service`, then run `systemctl enable --now voicegate`:

   ```
   [Unit]
   Description=VoiceGate relay
   After=network-online.target
   Wants=network-online.target

   [Service]
   User=voicegate
   EnvironmentFile=/opt/voicegate/relay.env
   ExecStart=/opt/voicegate/bin/relay
   Restart=always

   [Install]
   WantedBy=multi-user.target
   ```

5. The relay listens on port 8080 on every network address. Block that port in your firewall, and put a web server with HTTPS in front, as above.

On Windows, set the same variables and start `bin\relay.bat`. The relay keeps its data in the `data` folder next to `bin`.

### Behind Cloudflare

Leave WebSockets turned on in Cloudflare, which is the default, and set the SSL/TLS mode to Full (strict). Let your firewall accept ports 80 and 443 only from [Cloudflare's addresses](https://www.cloudflare.com/ips/), then set `CLIENT_IP_HEADER=CF-Connecting-IP` (in `.env` with Docker). Without it, many players count as one address and share the limit in `MAX_PER_ADDRESS`.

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

Give every server its own `server-name`. Players see it on the page. On a proxy network, the name the proxy uses is a good choice.

If a plugin on your server blocks unknown commands, allow `/voice` and `/vc`.

## 3. Try it

1. Open your voice page and press Start.
2. Join the server and type `/voice` followed by the code on the page.
3. Stand near a player who has the Simple Voice Chat mod, or link a second browser with another account, and talk.

If something does not work, see [troubleshooting](troubleshooting.md).

## Updating

Update the relay and the plugin together, and read the [changelog](../CHANGELOG.md) first.

- Docker Compose: `docker compose pull`, then `docker compose up -d`.
- Docker without Compose: `docker pull ghcr.io/kaizen-network/voicegate-relay:1`, then `docker rm -f voicegate-relay`, then the `docker run` command again. Do the last two also after a change in `.env`.
- Without Docker: stop the relay, replace `bin`, `lib`, and `web` with the new ones, and start it again.
- Plugin: replace the jar and restart. Your `config.yml` is kept, and a message that a new version adds has its default text.

If the two versions do not fit together, the server log says so, and pages that are still open ask the player to reload.
