![VoiceGate: Simple Voice Chat from a browser, no mod needed](docs/images/banner.webp)

# VoiceGate

VoiceGate lets players join [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat) from a web browser, without installing the mod. It works for Java players and for Bedrock players who join through Geyser, also on the same phone they play on. They hear nearby players and talk back like anyone who has the mod.

- **Proximity voice:** sound comes from where the other player stands and fades with distance. Players on the page also hear whispers and can use groups.
- **Link once:** the page shows a 6-digit code, the player types `/voice <code>`. The same browser comes back without a code for 7 days, unless the player links another one.
- **Made for phones:** a floating window keeps voice running on Android while Minecraft is in front.
- **Whole network:** one relay serves every server, and voice follows the player from server to server.
- **Your own look:** name, colors, logo, texts, languages, and your own CSS. See [customizing the page](docs/customization.md).
- **Private:** audio goes through your own relay, and is never stored or decoded on the way.

<p>
  <img src="docs/images/live-desktop.png" height="380" alt="The voice page on a computer, with the mute button, the players nearby with a volume slider each, and the list of groups">
  <img src="docs/images/code-phone.png" height="380" alt="The code screen on a phone, with a 6-digit code and four steps">
</p>

## How it works

![A browser and the game servers both connect to the relay. The plugin on each game server hands the audio to Simple Voice Chat.](docs/images/how-it-works.webp)

You run one small web server, the **relay**, which also serves the voice page. The **plugin** goes on every Paper server that has Simple Voice Chat. Game servers need no extra open port.

## Requirements

| Part | Needs |
| --- | --- |
| Plugin | Paper or Purpur 1.21.11 or newer, Java 21 or newer (Minecraft 26.1 and newer need Java 25), Simple Voice Chat 2.6.11 or newer |
| Relay | A domain or subdomain, and a Linux server with Docker, or any machine with Java 21 or newer |
| Players | Chrome, Edge, or another Chromium browser on Android or a computer. iPhone and iPad are [not supported](docs/compatibility.md#browsers). |

## Quick start

1. Point a domain, for example `voice.example.com`, at the server that will run the relay, with an A record. Ports 80 and 443 must be free there, and open in the firewall.
2. Download the two files on that server:

   ```
   mkdir voicegate && cd voicegate && mkdir page
   curl -O https://raw.githubusercontent.com/kaizen-network/VoiceGate/main/compose.yaml
   curl -o .env https://raw.githubusercontent.com/kaizen-network/VoiceGate/main/.env.example
   ```

3. In `.env`, set your domain and two different secrets. `openssl rand -hex 32` makes one.
4. Run `docker compose up -d`, open `https://voice.example.com`, and press Start. A 6-digit code means that the relay works.
5. Put `VoiceGate-Paper-<version>.jar` from the [releases](https://github.com/kaizen-network/VoiceGate/releases) in `plugins/` on each server and start it once.
6. In `plugins/VoiceGate/config.yml`, set `relay-url`, `server-name`, `secret`, and `page-url`, and restart. The console says `Connected to the relay as <server-name>`.
7. Join the server and type `/voice <code>` with the code from the page.

Already have a web server, use Cloudflare, or do not want Docker? See [installation](docs/installation.md).

## Documentation

Read the docs on the web at [kaizenmc.id/software/voicegate](https://kaizenmc.id/software/voicegate), or here on GitHub:

- [Overview](docs/index.md)
- [Installation](docs/installation.md)
- [Configuration](docs/configuration.md)
- [Customizing the page](docs/customization.md)
- [Commands and permissions](docs/commands.md)
- [How it works](docs/how-it-works.md)
- [Compatibility](docs/compatibility.md)
- [Security and privacy](docs/security-and-privacy.md)
- [Troubleshooting](docs/troubleshooting.md)
- [Changelog](CHANGELOG.md)

Working on VoiceGate itself? See [contributing](docs/contributing/README.md).

## License

GPL-3.0-only. See [LICENSE](LICENSE) and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). VoiceGate is a separate project and is not made or endorsed by the author of Simple Voice Chat.
