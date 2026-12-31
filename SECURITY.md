# Security

Please do not report a vulnerability in a public issue, a pull request, or a public chat.

Report it privately on GitHub instead: open the repository's **Security** tab and choose **Report a vulnerability**. Only the maintainers can read the report.

Please include:

- the VoiceGate version, and whether the problem is in the plugin, the relay, or the page
- what is in front of the relay, such as Caddy, nginx, or Cloudflare
- the Simple Voice Chat version, and the other plugins involved, such as a vanish plugin
- the steps that show the problem

## What counts

Anything that lets someone:

- hear, or talk as, a player they are not linked to
- link a browser to another player without that player typing the code
- keep using a link after `/voice unlink`
- act as a game server without `BACKEND_SECRET`, or get one of the secrets
- hear or see a hidden player on the page
- stop voice for everyone from a few connections, with the limit per address turned on

## Supported versions

Security fixes go into the latest release only.
