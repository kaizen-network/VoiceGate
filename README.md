# VoiceGate

VoiceGate lets players without the Simple Voice Chat mod join voice chat from a web browser. It works for Java players who have not installed the mod and for Bedrock players who join through Geyser. Browser players hear nearby players and talk back like anyone running the mod.

Built against the Simple Voice Chat API 2.6.0. Tested with Simple Voice Chat 2.6.11 and 2.6.27, on Paper 1.21.11 and 26.3.

## How it works

1. A player opens the voice page (for example `https://voice.example.com`) and taps Start. The page shows a 6-digit code.
2. In the game the player types `/voice <code>`, or runs `/voice` and enters the code in the box that opens.
3. The page is now linked to that player and voice starts. Next time the same browser starts without a code, for 7 days.
4. `/voice unlink` in the game disconnects the linked browser and stops it from coming back, for example after typing a code that someone else sent.

Three parts make this work: the relay (one per network, serves the page), the plugin (on each Paper server with Simple Voice Chat), and the page.

## Modules

- `core`: the wire protocol shared by the plugin and the relay.
- `relay`: a standalone Java server that the browser and the game servers connect to.
- `platform-paper`: the Paper plugin that connects a game server to the relay.
- `web`: the voice page, served by the relay.

## Build

```
./gradlew build
```

Requires JDK 25 to build. The jars run on Java 21 or newer. The plugin is `platform-paper/build/libs/VoiceGate-Paper-<version>.jar`.

## Plugin

Put the jar in `plugins/` on every Paper server that runs Simple Voice Chat, start the server once, then edit `plugins/VoiceGate/config.yml` and restart. Each server connects to the relay on its own, so no proxy plugin is needed.

Needs Simple Voice Chat. Optional:

- Floodgate: Bedrock players get a form to type the code into.
- ViaVersion: tells which Java clients are older than 1.21.6. Those get a chat message to type `/voice <code>`; newer clients get a dialog box.

| Key | Default | Purpose |
|---|---|---|
| `relay-url` | `wss://voice.example.com/backend` | The relay's endpoint for game servers. |
| `server-name` | empty | This server's name exactly as the proxy knows it (the name in Velocity's `[servers]` list), for example `survival`. Every server needs its own name. VoiceGate does not connect while it is empty. |
| `secret` | empty | The same value as `BACKEND_SECRET` on the relay, at least 32 characters. Keep it out of public files. |
| `command` | `voice` | The player command. Set the relay's `VOICE_COMMAND` to the same name, so the page shows the right command. Lowercase letters, digits, `_` or `-`. |
| `aliases` | `[vc]` | Other names for the command. |
| `page-url` | `https://voice.example.com` | The page players open, shown when they run the command. |
| `messages` | English and Indonesian | Player messages. Players whose game language is Indonesian get `id`, everyone else `en`. `{command}` becomes the command, and in `prompt` `{url}` becomes `page-url`. |

Permissions (Simple Voice Chat's own, checked for browser players too):

| Permission | Default | What it allows |
|---|---|---|
| `voicechat.listen` | true | Hearing others. |
| `voicechat.speak` | Simple Voice Chat's default | Talking. The browser's microphone goes through Simple Voice Chat's normal path, so its own checks apply. |
| `voicechat.groups` | true | Joining, leaving and creating groups from the page. |

Browser players do not hear nearby players who are hidden from them (vanished with a plugin that uses Bukkit's `hidePlayer`, or in spectator mode), the same as with the mod. In a shared group they do hear them, as "Someone". A hidden player who uses web voice is not shown as connected to anyone.

## Relay

The relay serves the voice page at `/`, the page branding at `/brand.json`, browsers at `/ws` and game servers at `/backend`. Links survive a restart because the resume token is signed with `RELAY_SECRET`. The only thing it keeps on disk is `revoked.txt` in `DATA_DIR`: which players' older tokens no longer count, written when a page unlinks, a player types `/voice unlink`, or the player links again with a new code. Mount a volume there, or an unlink stops holding after the container is recreated.

| Variable | Default | Required | Purpose |
|---|---|---|---|
| `RELAY_SECRET` | | yes, 32+ characters | Signs the tokens that let a browser rejoin without a new code. Changing it signs everyone out. |
| `DATA_DIR` | `/app/data` | no | Writable folder for `revoked.txt`. The relay will not start if it is missing or read-only. |
| `BACKEND_SECRET` | | yes, 32+ characters | Shared with the game server plugin. Must differ from `RELAY_SECRET`. |
| `PORT` | `8080` | no | HTTP port. |
| `WEB_ROOT` | `/app/web` | no | Folder with the page files. |
| `BRAND_NAME` | `Voice` | no | Name shown on the page. |
| `BRAND_LOGO_URL` | none | no | `https://` URL of a logo image. |
| `BRAND_ACCENT` | `#5b8def` | no | Accent color. |
| `BRAND_FONT_DISPLAY` | system font | no | Font family for headings: `Inter` and `Plus Jakarta Sans` come with the page, any other name is loaded from Google Fonts. |
| `BRAND_FONT_BODY` | system font | no | Font family for text, same choices. |
| `BRAND_HOME_URL` | none | no | Link back to your site. |
| `VOICE_COMMAND` | `voice` | no | The in-game command the page tells players to type, without the slash. Set it to the plugin's `command`. Letters a-z, digits, `_` or `-`, up to 32. |

`/brand.json` returns these as `name`, `logoUrl`, `accent`, `fontDisplay`, `fontBody`, `homeUrl` and `command` (unset values are `null`).

The `Dockerfile` at the repository root builds the relay image:

```
docker build -t voicegate-relay .
docker run -d -p 8080:8080 -v voicegate-data:/app/data \
  -e RELAY_SECRET=change-me-to-a-long-random-string-1 \
  -e BACKEND_SECRET=change-me-to-a-long-random-string-2 \
  -e BRAND_NAME="Example Voice" \
  -e BRAND_HOME_URL=https://example.com \
  voicegate-relay
```

Then point the plugin at `wss://voice.example.com/backend` and players at `https://voice.example.com`.

The image has a health check and gives Java a 384 MB heap (`JAVA_OPTS`), so a container memory limit of 640 MB fits. That is meant for a few hundred pages at once; raise both for more. The relay refuses pages past 2000.

Update the relay and the plugin together. When a new version changes the protocol, an older plugin says so in the server log, and an open page asks the player to reload it.

The relay logs which game servers connect and disconnect, connection counts every 5 minutes, and errors. It never logs audio, codes, tokens or secrets.

### Reverse proxy and Cloudflare

Run the relay behind a proxy that serves HTTPS. Browsers only allow the microphone on `https://` pages (and on `localhost`), so a plain `http://` address works for listening only.

- The proxy must pass WebSocket upgrades on `/ws` and `/backend`.
- Its idle timeout must be longer than 30 seconds. The relay pings both sides every 30 seconds, so a quiet call stays open. Cloudflare's 100 second limit is fine.

An nginx example:

```
location / {
    proxy_pass http://127.0.0.1:8080;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Host $host;
    proxy_read_timeout 120s;
}
```

With Cloudflare in front, keep WebSockets turned on (the default).

Anyone who knows `BACKEND_SECRET` can act as a game server for every player. If your game servers have fixed addresses, let only those reach `/backend` at the proxy. The relay does not see player addresses, so also limit connections per address on `/ws` at the proxy. Otherwise one person can fill the 2000 places.

## Browser support

The page needs WebCodecs with Opus for audio, and picture in picture to keep a phone's microphone working while the game is in front.

| Browser | Support |
|---|---|
| Chrome, Edge and other Chromium-based browsers on Android | Supported. One phone for both the game and voice works through the floating window. |
| Chrome, Edge and other Chromium-based browsers on desktop | Supported. |
| Firefox on desktop | Best effort. |
| Safari and every browser on iPhone or iPad | Not supported in this version. |

## Privacy

- Audio passes through the relay and is never decoded or stored, there or on the game servers.
- The relay keeps the UUIDs of players who unlinked or linked again in the last 7 days, with the time, in `revoked.txt`.
- The page stores its resume token, language, talk mode and volumes in the browser's local storage. Unlinking removes the token.
- The page loads nothing from other sites, except fonts from Google Fonts when `BRAND_FONT_DISPLAY` or `BRAND_FONT_BODY` names a font that does not come with it, and the logo from `BRAND_LOGO_URL` when set.

## License

GPL-3.0. See [LICENSE](LICENSE). Bundled libraries are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
