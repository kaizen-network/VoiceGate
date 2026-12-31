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

Nothing by default. Only these settings make the player's browser contact another site:

- a `BRAND_FONT_DISPLAY` or `BRAND_FONT_BODY` that does not come with the page (Google Fonts)
- a `BRAND_LOGO_URL` on another site
- images from other sites in your `custom.css`

## Keeping the relay safe

- **Keep the secrets secret.** Anyone with `BACKEND_SECRET` can act as a game server for every player. Do not put `.env` or the plugin's `config.yml` in a public place.
- **Turn on the limit per address.** Set `CLIENT_IP_HEADER`, or one person can fill all 2000 places. `compose.yaml` does this for you. Set it only if every connection goes through your web server, which must write that header itself.
- **Close port 8080 to the outside**, so nobody can go around your web server.
- **If your game servers have fixed addresses**, let your web server accept only those on `/backend`.

To shut out a lost or stolen device, the player types `/voice unlink`. To sign out everyone, change `RELAY_SECRET`.

## Reporting a problem

See [SECURITY.md](../SECURITY.md).
