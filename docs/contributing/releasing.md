# Releasing

## Publishing a version

1. Update `version` in `gradle.properties`. If the protocol changed in a way older versions cannot follow, raise `Protocol.VERSION` too.
2. Add a `## <version> (<date>)` section at the top of `CHANGELOG.md`. Modrinth, Hangar, and the GitHub release use it as the release notes.
3. Run the unit tests and the [end-to-end run](testing.md#end-to-end-run), with and without `--page`.
4. Run the end-to-end run once more with `--plugin <jar of the last release>`. Owners do not always update the relay and the plugin at the same moment.
5. Merge into `main` and push, and wait for the GitHub Actions run on that commit to pass. The store pages and the quick start load files from `main`.
6. Publish a GitHub release tagged `v<version>`. Attach `VoiceGate-Paper-<version>.jar` and `VoiceGate-Relay-<version>.zip` from that run. Do not rebuild them separately.

Publishing the release starts three workflows:

| Workflow | What it does |
| --- | --- |
| `image.yml` | Builds the relay image for x86-64 and ARM and pushes it to `ghcr.io/kaizen-network/voicegate-relay` as `<version>`, `<major>`, and `latest` |
| `modrinth.yml` | Uploads the plugin to Modrinth and copies `MODRINTH.md` to the project page |
| `hangar.yml` | The same for Hangar |

Each can be run again by hand with the release tag. Modrinth and Hangar skip a version that is already there. A version with a `-`, such as `1.1.0-beta.1`, is marked as a beta and does not move the `<major>` and `latest` image tags.

Only list versions that were tested. When a newer one passes, add it to the [compatibility](../compatibility.md) page and raise `max_game_version` in `tools/modrinth.json` and `max_version` in `tools/hangar.json`.

## Before the first release

1. Make the repository public. The store pages show images from it, and GitHub offers private vulnerability reports only on public repositories. Turn those on in the security settings, because `SECURITY.md` sends people there.
2. Register the plugin on [bStats](https://bstats.org) and put its number in `BSTATS_ID` in `VoiceGatePlugin.java`. Until then nothing is sent. Then describe it in `docs/security-and-privacy.md`.
3. Create the `voicegate` project on Modrinth and the `VoiceGate` project on Hangar by hand, with `Release` and `Snapshot` channels on Hangar. The workflows cannot do that.
4. Add the repository secrets `MODRINTH_TOKEN` (read and write projects, read and create versions) and `HANGAR_TOKEN` (`view_public_info`, `create_version`, `edit_page`).
5. After the first `image.yml` run, make the `voicegate-relay` package public in the organization's package settings. New packages start out private.

`python tools/publish_modrinth.py --tag v<version> --dist <folder with the jar> --dry-run` shows what would be uploaded. `publish_hangar.py` has the same options.
