---
title: Security and privacy
description: What is stored, what is sent where, and how to keep the relay safe.
order: 8
---

# Security and privacy

## What is stored

| Where | What | How long |
| --- | --- | --- |
| Relay, `revoked.txt` | UUIDs of players who linked or unlinked a browser, with the time | 7 days, then removed the next time anyone links or unlinks |
| The player's browser | Its token, language, talk mode, and volumes | Until the player unlinks (token) or clears the site's data |

Audio is never stored. The relay's log has no names, codes, tokens, or secrets. It shows which game servers connect, how many pages are open, and errors.

If your server has a privacy policy, mention that voice passes through the relay you run.

## What is sent to others

The plugin sends anonymous usage statistics to [bStats](#bstats). It is on by default, and you can turn it off.

The page contacts no other site by default. Only these settings make the player's browser do that:

- a `BRAND_FONT_DISPLAY` or `BRAND_FONT_BODY` that does not come with the page (Google Fonts)
- a `BRAND_LOGO_URL` on another site
- images from other sites in your `custom.css`

## bStats

VoiceGate uses [bStats](https://bstats.org) to count how many servers run it. No player names, UUIDs, IP addresses, or audio are sent. The relay and the page do not use bStats.

About every 30 minutes, the plugin sends:

- a random server ID, made by bStats the first time it runs
- the server software and its version, online mode, and the number of players online
- the Java version, operating system, and number of CPU cores
- the VoiceGate version

bStats also records the server's country. See its [notes for server owners](https://bstats.org/docs/server-owners). The combined charts are [public](https://bstats.org/plugin/bukkit/VoiceGate/36402).

To turn it off, set `enabled: false` in `plugins/bStats/config.yml` and restart. Every plugin on the server shares this file, so it turns off bStats for all of them.

## Keeping the relay safe

- **Keep the secrets secret.** Anyone with `BACKEND_SECRET` can act as a game server for every player. Do not put `.env` or the plugin's `config.yml` in a public place.
- **Turn on the limit per address.** Set `CLIENT_IP_HEADER`, or one person can fill all 2000 places. `compose.yaml` does this for you. Set it only if every connection goes through your web server, which must write that header itself.
- **Close port 8080 to the outside**, so nobody can go around your web server.
- **If your game servers have fixed addresses**, let your web server accept only those on `/backend`.

To shut out a lost or stolen device, the player types `/voice unlink`. To sign out everyone, change `RELAY_SECRET`.

## Reporting a problem

See [SECURITY.md](../SECURITY.md).
