# Testing

## Unit tests

`./gradlew build` runs them. They need no network besides the dependencies.

## Docs and tools

```
python tools/check_docs.py
python -m unittest discover -s tools -p "test_*.py"
```

The first checks the front matter, links, and headings of the docs, and the changelog's version headings. The website renders the docs from this repository.

## End-to-end run

`run_e2e.py` starts real servers on this machine and checks that a browser player can link, hear and speak through VoiceGate. Everything runs on 127.0.0.1 with throwaway secrets. Nothing is sent anywhere except the downloads of the server jars.

### What you need

- Java 25 (`JAVA_HOME`), Python 3, Node 24 or newer.
- A `node_modules` folder with `minecraft-protocol` (`npm install minecraft-protocol`).

### Run it

```
python tools/run_e2e.py --modules <node_modules>
```

It builds VoiceGate, the relay and the bench helper first (`--no-build` skips that). Then, for each version pair, it starts the relay, Velocity and two Paper servers with Simple Voice Chat, runs the scenarios, and stops everything again. Each check prints PASS or FAIL, and the script exits with 1 if any check failed.

| Paper | Simple Voice Chat | Extra |
| --- | --- | --- |
| 1.21.11 | 2.6.11 | |
| 26.3 | 2.6.27 | ViaVersion and ViaBackwards, because the bots speak 1.21.11 |

PlaceholderAPI is installed on the first server only, so the second one shows that VoiceGate runs without it.

Options:

- `--pairs 1.21.11` runs one pair only.
- `--only game_to_web` runs one scenario (link always runs first).
- `--plugin <jar>` tests that plugin jar instead of the built one, for example the last release against the new relay and page.
- `--load 30` runs the load check instead: 30 bots and 30 linked pages on one server, with Paper's MSPT before, during and after. It fails if either reading taken while the pages are linked and audio plays (1-minute average) is more than 2 ms above the reading taken before, with the same bots online.
- `--page` runs the real web page instead of the stand-in: headless Chrome with a fake microphone, linked to two bots. It checks linking, mic frames reaching Simple Voice Chat, a tone being decoded and played, the mark on a talking player, mute, push to talk, player and master volume, the floating window, two pages hearing each other, that nothing is sent outside a call, and that unlinking lets go of the microphone. Against a scripted relay it also checks owner languages, themes and CSS, an outdated page, a connection that stops answering, deafen over a reconnect, an expired code, a microphone that fails, unlinking with and without an answer from the relay, an unlink from the game, and the phone and tablet layout. Screenshots of the live screen go to `.run/e2e/<version>/screens/`. Needs Google Chrome and Python Playwright (`pip install playwright`). Snapshots of the floating window go to `.run/e2e/<version>/pip-*.png`.
- `--page-states` runs only that scripted part. It starts just the relay, needs no `--modules`, and takes about a minute.

### Scenarios

1. `link_by_command`: the page gets a code, the bot types `/voice <code>`, the page is linked and ready.
2. `game_to_web`: the helper plays a tone at another bot; the page hears it as entity audio at that bot's position.
3. `web_to_game`: the page sends Opus; Simple Voice Chat gets microphone packets from the bot.
4. `server_switch`: the bot moves to the second server; audio works there without a new code.
5. `relay_restart`: the relay is killed and started again; the page resumes with its token and audio is back within 20 seconds.
6. `hidden`: a hidden speaker is neither heard nor named, and Simple Voice Chat is not told about a hidden web player until they show up. Also reads `%voicegate_connected%` through PlaceholderAPI. Runs right after linking.
7. `unlink`: after `/voice unlink` the stand-in gets a new code, and its old token no longer works. The real page goes back to its start screen.

### Files

- `bot.cjs`: test players. Commands come as JSON lines on stdin.
- `browser_standin.cjs`: plays the web page's side of the relay protocol.
- `e2e-helper/`: a small Paper plugin for the bench only (plays a tone, counts microphone packets, hides a player). It is a separate build and never part of VoiceGate's jars.
- `fixtures/opus/`: a few 20 ms Opus frames of a 440 Hz tone, made with Simple Voice Chat's encoder.

Server folders, logs and downloads go to `.run/e2e/`.
