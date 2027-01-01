"""End-to-end check of VoiceGate on real Paper servers with real Simple Voice Chat, a local Velocity, and the relay.

Each version pair runs Velocity with two Paper servers (s1, s2) and the relay, all on 127.0.0.1. Bots (tools/bot.cjs) are the players and tools/browser_standin.cjs is the web page. Server jars are downloaded once into .run/e2e/cache. Builds first unless --no-build. Needs Node 24+ and a node_modules folder with minecraft-protocol.

  python tools/run_e2e.py --modules <node_modules> [--pairs 1.21.11,26.3] [--only <scenario>] [--load 30] [--no-build]
  python tools/run_e2e.py --page-states [--no-build]

--load N runs the load check instead of the scenarios: N bots and N linked stand-ins on s1, MSPT before, during and after.
--page-states starts only the relay and runs the page against a scripted one in headless Chrome: no game server, about a minute.
Exits 1 if any check fails.
"""
import argparse
import hashlib
import json
import math
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.request
import uuid
from pathlib import Path

project = Path(__file__).resolve().parents[1]
FLAGS = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0
ROOT = project / ".run" / "e2e"
CACHE = ROOT / "cache"
VERSION = re.search(r"^version=(.+)$", (project / "gradle.properties").read_text(encoding="utf-8"), re.M)[1].strip()
FIXTURES = project / "tools" / "fixtures" / "opus"
PROXY_PORT = 25690
PORTS = {"s1": 25691, "s2": 25692}
VOICE_PORTS = {"s1": 24491, "s2": 24492}
RELAY_PORT = 18080
# Bench-only values, used nowhere else.
BACKEND_SECRET = "bench-backend-secret-0123456789abcdef"
RELAY_SECRET = "bench-relay-secret-0123456789abcdef0"
FORWARDING_SECRET = "bench-forwarding-secret"
# Pinned builds, so every run tests the same servers.
PAIRS = {
    "1.21.11": {"paper": 132, "svc": "bukkit-2.6.11", "via": False},
    "26.3": {"paper": 277, "svc": "bukkit-2.6.27", "via": True},
}
VELOCITY = ("3.5.1", 615)
VIA = "5.12.1"
PLACEHOLDER_API = "2.12.3"
# The bots speak 1.21.11 (the newest version minecraft-protocol knows well); 26.3 servers get ViaVersion and ViaBackwards for them.
CLIENT_VERSION = "1.21.11"
LINKED_TEXT = "Your browser is connected to voice chat"
UNLINKED_TEXT = "Your browser is disconnected from voice chat"

parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
parser.add_argument("--modules", type=Path, help="node_modules folder with minecraft-protocol")
parser.add_argument("--pairs", default="1.21.11,26.3", help="Paper versions to run, comma separated (" + ", ".join(PAIRS) + ")")
parser.add_argument("--only", help="Run only scenarios whose name contains this text")
parser.add_argument("--load", type=int, help="Run the load check with this many bots instead of the scenarios")
parser.add_argument("--page", action="store_true", help="Run the real page in headless Chrome instead of the scenarios (needs Playwright)")
parser.add_argument("--page-states", action="store_true", help="Run only what the page does on its own, against a scripted relay and"
                    " without any game server (needs Playwright)")
parser.add_argument("--plugin", type=Path, help="Use this VoiceGate-Paper jar instead of the built one, for example an older release against"
                    " the new relay and page")
parser.add_argument("--no-build", action="store_true", help="Use the jars already built")
parser.add_argument("--java", default=str(Path(os.environ["JAVA_HOME"]) / "bin" / "java") if os.environ.get("JAVA_HOME") else "java",
                    help="Java 25 to run everything with (default: JAVA_HOME's)")
args = parser.parse_args()
if not args.page_states and not args.modules:
    parser.error("--modules is required")

results = []


def check(name, ok, detail=""):
    results.append((name, bool(ok), detail))
    print(("PASS " if ok else "FAIL ") + name + ("" if ok else "  -> " + str(detail)[:900]), flush=True)
    return ok


def offline_uuid(name):
    h = bytearray(hashlib.md5(("OfflinePlayer:" + name).encode()).digest())
    h[6] = h[6] & 0x0F | 0x30
    h[8] = h[8] & 0x3F | 0x80
    return str(uuid.UUID(bytes=bytes(h)))


# ---------------------------------------------------------------- downloads

def fetch_json(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "VoiceGate-bench"}), timeout=60) as r:
        return json.load(r)


def download(url, target, algorithm, digest):
    if target.is_file():
        return target
    target.parent.mkdir(parents=True, exist_ok=True)
    print(f"downloading {target.name}", flush=True)
    part = target.with_suffix(".part")
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "VoiceGate-bench"}), timeout=300) as r:
        part.write_bytes(r.read())
    actual = hashlib.new(algorithm, part.read_bytes()).hexdigest()
    if actual != digest:
        part.unlink()
        raise SystemExit(f"{target.name}: {algorithm} mismatch")
    part.replace(target)
    return target


def papermc(project_id, version, build):
    target = CACHE / f"{project_id}-{version}-{build}.jar"
    if target.is_file():
        return target
    d = fetch_json(f"https://fill.papermc.io/v3/projects/{project_id}/versions/{version}/builds/{build}")["downloads"]["server:default"]
    return download(d["url"], target, "sha256", d["checksums"]["sha256"])


def modrinth(project_id, version_number, loader):
    for v in fetch_json(f'https://api.modrinth.com/v2/project/{project_id}/version?loaders=%5B%22{loader}%22%5D'):
        if v["version_number"] == version_number:
            f = next(f for f in v["files"] if f["primary"]) if any(f["primary"] for f in v["files"]) else v["files"][0]
            return download(f["url"], CACHE / f["filename"], "sha512", f["hashes"]["sha512"])
    raise SystemExit(f"{project_id} {version_number} not found on Modrinth")


# ---------------------------------------------------------------- processes

class Proc:
    """A process with its output in a log file, and a console on stdin."""

    def __init__(self, command, cwd, log_path, env=None):
        self.log_path = log_path
        self.log = open(log_path, "w", encoding="utf-8", errors="replace")
        self.process = subprocess.Popen(command, cwd=cwd, stdin=subprocess.PIPE, stdout=self.log, stderr=subprocess.STDOUT,
                                        creationflags=FLAGS, env=env)

    def text(self):
        return re.sub(r"\x1b\[[0-9;]*m", "", self.log_path.read_text(encoding="utf-8", errors="replace"))

    def mark(self):
        return len(self.text())

    def wait_for(self, pattern, timeout=180, start=0):
        deadline = time.time() + timeout
        while time.time() < deadline:
            m = re.search(pattern, self.text()[start:])
            if m:
                return m
            if self.process.poll() is not None:
                return None
            time.sleep(0.25)
        return None

    def command(self, line):
        self.process.stdin.write((line + "\n").encode())
        self.process.stdin.flush()

    def stop(self, line=None, timeout=60):
        if self.process.poll() is None:
            try:
                if line is None:
                    raise RuntimeError("kill")
                self.command(line)
                self.process.wait(timeout)
            except Exception:
                self.process.kill()
                self.process.wait(10)
        self.log.close()


class Node:
    """A Node tool that takes JSON lines on stdin and prints JSON lines; every line it prints is kept in events."""

    def __init__(self, command, log_path):
        self.events = []
        self.lock = threading.Lock()
        self.log = open(log_path, "w", encoding="utf-8")
        self.process = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self.log, text=True,
                                        encoding="utf-8", creationflags=FLAGS)
        threading.Thread(target=self._read, daemon=True).start()

    def _read(self):
        for line in self.process.stdout:
            self.log.write(line)
            self.log.flush()
            try:
                event = json.loads(line)
            except ValueError:
                continue
            with self.lock:
                self.events.append(event)

    def send(self, **msg):
        self.process.stdin.write(json.dumps(msg) + "\n")
        self.process.stdin.flush()

    def mark(self):
        with self.lock:
            return len(self.events)

    def since(self, start=0, **match):
        with self.lock:
            return [e for e in self.events[start:] if all(e.get(k) == v for k, v in match.items())]

    def wait(self, pred, timeout=15, start=0):
        deadline = time.time() + timeout
        while time.time() < deadline:
            with self.lock:
                for e in self.events[start:]:
                    if pred(e):
                        return e
            time.sleep(0.1)
        return None

    def stop(self):
        if self.process.poll() is None:
            try:
                self.send(exit=True)
                self.process.wait(5)
            except Exception:
                self.process.kill()
                self.process.wait(5)
        self.log.close()


def msg_of(t, s=None):
    return lambda e: e.get("type") == "msg" and e["msg"].get("t") == t and (s is None or e.get("s") == s)


# ---------------------------------------------------------------- environment

def build():
    gradlew = str(project / ("gradlew.bat" if os.name == "nt" else "gradlew"))
    for extra in ([[":relay:installDist"]] if args.page_states else [[":relay:installDist", ":platform-paper:shadowJar"], ["-p", "tools/e2e-helper", "jar"]]):
        subprocess.run([gradlew, "--no-daemon", "-q"] + extra, cwd=project, check=True)


def patched(version, paper_jar):
    """Paper patched once per version, so both servers copy it instead of downloading the game twice."""
    folder = CACHE / f"paper-{version}"
    if not (folder / "versions").exists():
        folder.mkdir(parents=True, exist_ok=True)
        shutil.copy2(paper_jar, folder / "paper.jar")
        subprocess.run([args.java, "-Dpaperclip.patchonly=true", "-jar", "paper.jar"], cwd=folder, check=True, creationflags=FLAGS,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    return folder


def write(path, content):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content, encoding="utf-8")


def prepare_paper(version, name, plugins):
    pair = PAIRS[version]
    folder = ROOT / version / name
    base = patched(version, papermc("paper", version, pair["paper"]))
    folder.mkdir(parents=True, exist_ok=True)
    for item in ("paper.jar", "cache", "libraries", "versions"):
        if not (folder / item).exists():
            (shutil.copytree if (base / item).is_dir() else shutil.copy2)(base / item, folder / item)
    # A fresh world and fresh plugin settings every run; the patched server and its libraries stay.
    for item in ("world", "world_nether", "world_the_end", "plugins", "logs"):
        shutil.rmtree(folder / item, ignore_errors=True)
    write(folder / "eula.txt", "eula=true\n")
    write(folder / "server.properties", "\n".join([
        "online-mode=false", f"server-port={PORTS[name]}", "server-ip=127.0.0.1", "level-type=minecraft\\:flat",
        "generate-structures=false", "view-distance=2", "simulation-distance=2", "spawn-protection=0", "allow-nether=false",
        "max-players=100", "motd=VoiceGate bench", "white-list=false", "difficulty=peaceful", "spawn-animals=false"]) + "\n")
    if not (folder / "config" / "paper-global.yml").exists():
        write(folder / "config" / "paper-global.yml",
              f"proxies:\n  velocity:\n    enabled: true\n    online-mode: false\n    secret: '{FORWARDING_SECRET}'\n")
    if not (folder / "bukkit.yml").exists():
        write(folder / "bukkit.yml", "settings:\n  allow-end: false\n  connection-throttle: -1\n")
    (folder / "plugins").mkdir()
    for jar in plugins:
        shutil.copy2(jar, folder / "plugins")
    # Bench servers are not real ones, so they stay out of every plugin's statistics.
    write(folder / "plugins" / "bStats" / "config.yml", "enabled: false\n")
    write(folder / "plugins" / "voicechat" / "voicechat-server.properties", f"port={VOICE_PORTS[name]}\nbind_address=127.0.0.1\n")
    # Simple Voice Chat's placeholders are empty until the owner gives them a text.
    write(folder / "plugins" / "voicechat" / "translations.properties", "placeholder_api_voicechat_installed=true\nplaceholder_api_voicechat_disabled=true\n")
    write(folder / "plugins" / "VoiceGate" / "config.yml", "\n".join([
        f'relay-url: "ws://127.0.0.1:{RELAY_PORT}/backend"', f'server-name: "{name}"', f'secret: "{BACKEND_SECRET}"',
        'page-url: "http://127.0.0.1:%d"' % RELAY_PORT]) + "\n")
    return folder


def prepare_proxy(version):
    folder = ROOT / version / "proxy"
    shutil.rmtree(folder, ignore_errors=True)
    folder.mkdir(parents=True)
    shutil.copy2(papermc("velocity", *VELOCITY), folder / "velocity.jar")
    write(folder / "forwarding.secret", FORWARDING_SECRET)
    write(folder / "velocity.toml", f"""config-version = "2.7"
bind = "127.0.0.1:{PROXY_PORT}"
motd = "VoiceGate bench"
show-max-players = 100
online-mode = false
force-key-authentication = false
player-info-forwarding-mode = "modern"
forwarding-secret-file = "forwarding.secret"

[servers]
s1 = "127.0.0.1:{PORTS['s1']}"
s2 = "127.0.0.1:{PORTS['s2']}"
try = ["s1"]

[forced-hosts]

[advanced]
login-ratelimit = 0

[query]
enabled = false
""")
    return folder


class Bench:
    """One version pair: the relay, two Paper servers and Velocity. Everything started is stopped in close()."""

    def __init__(self, version):
        self.version = version
        self.dir = ROOT / version
        self.procs = []
        self.relay = None
        self.relay_runs = 0
        self.bots = None
        self.web = None

    def start_relay(self):
        self.relay_runs += 1
        env = dict(os.environ, PORT=str(RELAY_PORT), RELAY_SECRET=RELAY_SECRET, BACKEND_SECRET=BACKEND_SECRET, WEB_ROOT=str(project / "web"),
                   DATA_DIR=str(self.dir))
        lib = project / "relay" / "build" / "install" / "VoiceGate-Relay" / "lib"
        self.relay = Proc([args.java, "-Xmx256m", "-cp", str(lib / "*"), "io.github.voicegate.relay.RelayMain"], self.dir,
                          self.dir / f"relay-{self.relay_runs}.log", env)
        self.procs.append(self.relay)
        return self.relay.wait_for(r"Relay listening on port", 60)

    def start(self):
        pair = PAIRS[self.version]
        plugins = [args.plugin or project / f"platform-paper/build/libs/VoiceGate-Paper-{VERSION}.jar", project / "tools/e2e-helper/build/libs/VoiceGateE2E.jar",
                   modrinth("simple-voice-chat", pair["svc"], "bukkit")]
        if pair["via"]:
            plugins += [modrinth("viaversion", VIA, "paper"), modrinth("viabackwards", VIA, "paper")]
        self.dir.mkdir(parents=True, exist_ok=True)
        # Only on s1, so s2 shows that the plugin also runs without it.
        placeholder_api = modrinth("placeholderapi", PLACEHOLDER_API, "paper")
        folders = {name: prepare_paper(self.version, name, plugins + [placeholder_api] * (name == "s1")) for name in PORTS}
        proxy_dir = prepare_proxy(self.version)
        if not self.start_relay():
            return check(f"[{self.version}] relay starts", False, self.relay.text()[-1500:])
        self.servers = {}
        for name, folder in folders.items():
            self.servers[name] = Proc([args.java, "-Xmx768m", "-Duser.language=en", "-Duser.country=US", "-jar", "paper.jar", "--nogui"], folder, folder / "run.log")
            self.servers[name].stop_command = "stop"
            self.procs.append(self.servers[name])
        self.proxy = Proc([args.java, "-Xmx256m", "-jar", "velocity.jar"], proxy_dir, proxy_dir / "run.log")
        self.proxy.stop_command = "end"
        self.procs.append(self.proxy)
        for name, server in list(self.servers.items()) + [("proxy", self.proxy)]:
            if not server.wait_for(r"Done \(", 300):
                return check(f"[{self.version}] {name} starts", False, server.text()[-2000:])
        for name, server in self.servers.items():
            if not server.wait_for(r"Connected to the relay as " + name, 30):
                return check(f"[{self.version}] {name} connects to the relay", False, server.text()[-1500:])
        check(f"[{self.version}] servers start and VoiceGate connects to the relay", True)
        if not list(FIXTURES.glob("*.bin")):
            mark = self.s1.mark()
            self.s1.command(f"vgh fixtures {FIXTURES} 10")
            if not check("helper writes Opus fixtures", self.s1.wait_for(r"VGH fixtures 10", 30, mark), self.s1.text()[mark:][-800:]):
                return False
        return True

    @property
    def s1(self):
        return self.servers["s1"]

    def bot_process(self, names):
        self.bots = Node(["node", str(project / "tools/bot.cjs"), "--modules", str(args.modules), "--port", str(PROXY_PORT),
                          "--version", CLIENT_VERSION, "--names", ",".join(names), "--gap", "400"], self.dir / "bots.log")
        return self.bots

    def web_process(self):
        self.web = Node(["node", str(project / "tools/browser_standin.cjs"), "--url", f"ws://127.0.0.1:{RELAY_PORT}/ws", "--fixtures",
                         str(FIXTURES)], self.dir / "standin.log")
        return self.web

    def close(self):
        for node in (self.web, self.bots):
            if node:
                node.stop()
        for proc in reversed(self.procs):
            proc.stop(getattr(proc, "stop_command", None))


# ---------------------------------------------------------------- scenarios

def helper(server, command, pattern, timeout=15):
    mark = server.mark()
    server.command("vgh " + command)
    return server.wait_for(pattern, timeout, mark)


def placeholders(server, player):
    """What PlaceholderAPI fills in for this player: on the voice page, has the mod, deafened."""
    mark = server.mark()
    server.command(f"papi parse {player} [%voicegate_connected%,%voicechat_installed%,%voicechat_disabled%]")
    found = server.wait_for(r"\[(\w*|%\w+%),(\w*|%\w+%),(\w*|%\w+%)\]", 15, mark)
    return found and found.groups()


def code_for(web, s, start=0, timeout=10):
    e = web.wait(msg_of("code", s), timeout, start)
    return e and e["msg"]["code"]


def link(bench, s, bot, prefix):
    """Opens a stand-in session and links it to the bot with /voice <code>. Returns the linked message or None."""
    web, bots = bench.web, bench.bots
    start = web.mark()
    web.send(s=s, op="open")
    code = code_for(web, s, start)
    if not code:
        check(prefix + "stand-in gets a code", False, web.since(start))
        return None
    bots.send(name=bot, cmd=f"voice {code}")
    return web.wait(msg_of("linked", s), 10, start)


def play_and_hear(bench, server, s, speaker, frames, timeout=10):
    """Plays a tone at the speaker and returns (helper match, first heard frame, stats)."""
    web = bench.web
    web.send(s=s, op="reset")
    start = web.mark()
    played = helper(server, f"play {speaker} {frames}", rf"VGH play {speaker} {frames} channel=\S+ eye=([-\d.]+),([-\d.]+),([-\d.]+)")
    heard = web.wait(lambda e: e.get("type") == "heard" and e.get("s") == s, timeout, start)
    time.sleep(frames * 0.02 + 1)
    stats_at = web.mark()
    web.send(s=s, op="stats")
    stats = web.wait(lambda e: e.get("type") == "stats" and e.get("s") == s, 5, stats_at)
    return played, heard, stats


def near(played, heard):
    if not played or not heard:
        return None
    eye = [float(played.group(i)) for i in (1, 2, 3)]
    return math.dist(eye, [heard["x"], heard["y"], heard["z"]])


def mic_count(server, player_uuid):
    m = helper(server, "mic", r"VGH mic[^\n]*")
    found = m and re.search(re.escape(player_uuid) + r"=(\d+)", m.group(0))
    return int(found.group(1)) if found else 0, m and m.group(0)


def wanted(name):
    return not args.only or args.only in name


def scenarios(bench):
    v = bench.version
    p = f"[{v}] "
    s1, s2 = bench.servers["s1"], bench.servers["s2"]
    listener, speaker = "VgListen", "VgSpeaker"
    bots = bench.bot_process([listener, speaker])
    web = bench.web_process()
    for name in (listener, speaker):
        if not bots.wait(lambda e, n=name: e.get("name") == n and e.get("type") == "join", 40):
            return check(p + "bots join through Velocity", False, bots.since(0)[-10:] + [bench.proxy.text()[-1000:]])
    # Presence is reported on the next VoiceGate tick after a join.
    time.sleep(2)
    conn = helper(s1, f"conn {listener}", r"VGH conn [^\n]*")
    print("  " + (conn.group(0) if conn else "no conn answer"), flush=True)

    # 1. Link by command.
    start = web.mark()
    bot_start = bots.mark()
    linked = link(bench, "a", listener, p)
    status = web.wait(lambda e: msg_of("status", "a")(e) and e["msg"]["state"] == "ready", 10, start)
    # The relay tells the page at once; the player's message goes through the server's main thread and the proxy, so it can come later.
    bots.wait(lambda e: e.get("name") == listener and e.get("type") == "chat" and LINKED_TEXT in e["text"], 5, bot_start)
    chat = [e["text"] for e in bots.since(bot_start, name=listener, type="chat")]
    check(p + "1 link_by_command: linked + status ready on s1, player told", linked and linked["msg"]["uuid"] == offline_uuid(listener)
          and status and status["msg"]["server"] == "s1" and any(LINKED_TEXT in t for t in chat), (web.since(start), chat))
    if not linked:
        return False
    time.sleep(1)

    # 6. Hidden players, before the page has learned any name.
    if wanted("hidden"):
        helper(s1, f"hide {speaker} on", rf"VGH hide {speaker} on")
        time.sleep(0.5)
        start = web.mark()
        played, heard, stats = play_and_hear(bench, s1, "a", speaker, 50, 2)
        named = any(speaker in e["msg"]["names"].values() for e in web.since(start, s="a", type="msg") if e["msg"]["t"] == "names")
        check(p + "6 hidden: a hidden speaker is neither heard nor named", played and stats and stats["heard"] == 0 and not named, (heard, stats))
        helper(s1, f"hide {speaker} off", rf"VGH hide {speaker} off")
        helper(s1, f"hide {listener} on", rf"VGH hide {listener} on")
        time.sleep(0.5)
        web.send(s="a", op="send", msg={"t": "deafen", "on": True})
        time.sleep(0.5)
        while_hidden = helper(s1, f"conn {listener}", r"VGH conn [^\n]*")
        helper(s1, f"hide {listener} off", rf"VGH hide {listener} off")
        time.sleep(0.5)
        shown = helper(s1, f"conn {listener}", r"VGH conn [^\n]*")
        check(p + "6b hidden: Simple Voice Chat is told about a hidden web player only once they show up",
              while_hidden and "disabled=false" in while_hidden.group(0) and shown and "connected=true disabled=true" in shown.group(0),
              (while_hidden and while_hidden.group(0), shown and shown.group(0)))
        page, other = placeholders(s1, listener), placeholders(s1, speaker)
        check(p + "6d placeholder: a web player counts as connected, and as deafened through Simple Voice Chat's own placeholder",
              page == ("true", "", "true") and other == ("false", "", ""), (page, other))
        web.send(s="a", op="send", msg={"t": "deafen", "on": False})
        s1.command(f"minecraft:gamemode spectator {speaker}")
        time.sleep(0.5)
        played, heard, stats = play_and_hear(bench, s1, "a", speaker, 50, 2)
        check(p + "6c hidden: a spectator nearby is not heard", played and stats and stats["heard"] == 0, (heard, stats))
        s1.command(f"minecraft:gamemode survival {speaker}")
        time.sleep(0.5)

    # 2. Game to web, with stock permissions: nobody is granted voicechat.listen, which SVC allows by default.
    if wanted("game_to_web"):
        start = web.mark()
        played, heard, stats = play_and_hear(bench, s1, "a", speaker, 50)
        d = near(played, heard)
        check(p + "2 game_to_web: entity frames at the speaker's position", heard and heard["kind"] == 0 and d is not None
              and d <= 1.0 and heard["opusBytes"] > 0, (heard, d, stats))
        print(f"  heard {stats and stats['heard']} of 50 frames, kinds {stats and stats['kinds']}, distance {d}", flush=True)
        named = web.wait(lambda e: msg_of("names", "a")(e) and heard and e["msg"]["names"].get(heard["sender"]) == speaker, 5, start)
        check(p + "2b game_to_web: the page is told the speaker's name", named, (heard and heard["sender"], web.since(start, s="a", type="msg")))

    # 3. Web to game.
    if wanted("web_to_game"):
        helper(s1, "mic reset", r"VGH mic")
        start = web.mark()
        web.send(s="a", op="mic", frames=50)
        web.wait(lambda e: e.get("type") == "micdone" and e.get("s") == "a", 5, start)
        time.sleep(1)
        count, line = mic_count(s1, offline_uuid(listener))
        check(p + "3 web_to_game: MicrophonePacketEvent for the bot's UUID", count > 0, line)
        print(f"  {count} of 50 mic frames reached SVC", flush=True)

    # 5. Relay restart (before the switch, while both bots are on s1).
    if wanted("relay_restart"):
        start = web.mark()
        bench.relay.stop()
        time.sleep(2)
        restarted = time.time()
        if not bench.start_relay():
            check(p + "5 relay_restart: relay starts again", False, bench.relay.text()[-1000:])
        else:
            again = web.wait(lambda e: msg_of("linked", "a")(e), 20, start)
            ready = web.wait(lambda e: msg_of("status", "a")(e) and e["msg"]["state"] == "ready", 20, start)
            # The backends reconnect on their own backoff; keep playing until frames come through.
            web.send(s="a", op="reset")
            heard_start = web.mark()
            helper(s1, f"play {speaker} 1500", rf"VGH play {speaker} 1500")
            heard = web.wait(lambda e: e.get("type") == "heard" and e.get("s") == "a", max(1, 20 - (time.time() - restarted)), heard_start)
            took = time.time() - restarted
            new_code = web.since(start, s="a", type="msg")
            check(p + "5 relay_restart: resumed by token without a new code, frames again within 20 s",
                  again and again["msg"]["uuid"] == offline_uuid(listener) and ready and heard
                  and not any(e["msg"]["t"] == "code" for e in new_code) and took <= 20,
                  (round(took, 1), [e["msg"] for e in new_code], s1.text()[-800:]))
            print(f"  frames back {took:.1f} s after the relay was started again", flush=True)
            time.sleep(31)  # let the long play end so it does not overlap the next scenario

    # 4. Server switch.
    if wanted("server_switch"):
        start = web.mark()
        bots.send(name=speaker, cmd="server s2")
        bots.send(name=listener, cmd="server s2")
        ready = web.wait(lambda e: msg_of("status", "a")(e) and e["msg"]["state"] == "ready" and e["msg"]["server"] == "s2", 20, start)
        if not ready:
            check(p + "4 server_switch: status ready on s2", False, (web.since(start, s="a"), bots.since(0)[-8:]))
        else:
            # Both on s2 now; give presence a tick.
            time.sleep(2)
            played, heard, stats = play_and_hear(bench, s2, "a", speaker, 50)
            d = near(played, heard)
            msgs = web.since(start, s="a", type="msg")
            check(p + "4 server_switch: frames resume on s2 without a new code", heard and heard["kind"] == 0 and d is not None and d <= 1.0
                  and not any(e["msg"]["t"] in ("code", "linked") for e in msgs), ([e["msg"] for e in msgs], heard, d, stats))
            helper(s2, "mic reset", r"VGH mic")
            mstart = web.mark()
            web.send(s="a", op="mic", frames=50)
            web.wait(lambda e: e.get("type") == "micdone" and e.get("s") == "a", 5, mstart)
            time.sleep(1)
            count, line = mic_count(s2, offline_uuid(listener))
            check(p + "4b server_switch: mic reaches SVC on s2", count > 0, line)

    # 7. Unlink from the game.
    if wanted("unlink"):
        start = web.mark()
        bot_start = bots.mark()
        bots.send(name=listener, cmd="voice unlink")
        code = code_for(web, "a", start)
        told = bots.wait(lambda e: e.get("name") == listener and e.get("type") == "chat" and UNLINKED_TEXT in e["text"], 5, bot_start)
        # The stand-in comes back with its old token, which must no longer count.
        start = web.mark()
        web.send(s="a", op="close")
        time.sleep(0.5)
        web.send(s="a", op="open")
        again = code_for(web, "a", start)
        check(p + "7 unlink: /voice unlink cuts the page off for good", code and told and again
              and not any(e["msg"]["t"] == "linked" for e in web.since(start, s="a", type="msg")), (web.since(start, s="a"), bots.since(bot_start)))
    return True


# ---------------------------------------------------------------- load

def mspt(server):
    """Paper's /mspt: average over the last 1 minute, as (avg, min, max)."""
    mark = server.mark()
    server.command("mspt")
    m = server.wait_for(r"from last 5s, 10s, 1m:\s*\n[^\n]*?([\d.]+)/([\d.]+)/([\d.]+), ([\d.]+)/([\d.]+)/([\d.]+), ([\d.]+)/([\d.]+)/([\d.]+)",
                        10, mark)
    return tuple(float(m.group(i)) for i in (7, 8, 9)) if m else None


# The busy readings (1-minute averages) may be at most this much above the baseline taken with the same bots online.
MSPT_TOLERANCE = 2.0


def load(bench, count):
    p = f"[{bench.version}] load "
    names = [f"VgLoad{i:02d}" for i in range(count)]
    bots = bench.bot_process(names)
    web = bench.web_process()
    joined = set()
    deadline = time.time() + 30 + count
    while time.time() < deadline and len(joined) < count:
        joined = {e["name"] for e in bots.since(0, type="join")}
        time.sleep(0.5)
    if not check(p + f"{count} bots join", len(joined) == count, (len(joined), bots.since(0)[-6:])):
        return
    s1 = bench.s1
    talkers = min(5, count)
    print("  settling 60 s, then baseline", flush=True)
    time.sleep(60)
    before = mspt(s1)
    for i, name in enumerate(names):
        link(bench, f"L{i:02d}", name, p)
    linked = {e["s"] for e in web.since(0) if msg_of("linked")(e)}
    check(p + f"{count} stand-ins linked", len(linked) == count, len(linked))
    for i in range(talkers):
        web.send(s=f"L{i:02d}", op="micloop", on=True)
    helper(s1, f"play {names[0]} 6000", r"VGH play")
    for i in range(count):
        web.send(s=f"L{i:02d}", op="reset")
    print(f"  {count} web players linked, {talkers} talking, a tone playing at {names[0]}; 120 s", flush=True)
    time.sleep(60)
    during_60 = mspt(s1)
    time.sleep(60)
    during_120 = mspt(s1)
    stats_at = web.mark()
    for i in range(count):
        web.send(s=f"L{i:02d}", op="stats")
    time.sleep(2)
    heard = [e["heard"] for e in web.since(stats_at, type="stats")]
    for i in range(count):
        web.send(s=f"L{i:02d}", op="micloop", on=False)
        web.send(s=f"L{i:02d}", op="close")
    print("  audio off and pages closed; 60 s, then after", flush=True)
    time.sleep(60)
    after = mspt(s1)
    print(f"  MSPT 1m avg/min/max: before {before}, during (60 s) {during_60}, during (120 s) {during_120}, after {after}", flush=True)
    print(f"  frames heard per page in the last 120 s: min {min(heard) if heard else None}, max {max(heard) if heard else None}", flush=True)
    readings = (before, during_60, during_120, after)
    if check(p + "MSPT readings taken", all(readings), readings):
        during = max(during_60[0], during_120[0])
        check(p + f"MSPT 1m average while busy is at most {MSPT_TOLERANCE} ms above the baseline (before {before[0]:.2f}, "
              f"during {during_60[0]:.2f} and {during_120[0]:.2f}, after {after[0]:.2f})", during <= before[0] + MSPT_TOLERANCE, readings)


# ---------------------------------------------------------------- page

# Counts the page's binary sends by kind, so the checks see the wire and not only the engine's own counters.
SEND_SPY = """(() => {
    const send = WebSocket.prototype.send;
    window.__sent = {opus: 0, end: 0};
    WebSocket.prototype.send = function (data) {
        if (typeof data !== 'string') {
            const b = new Uint8Array(data.buffer || data, data.byteOffset || 0);
            if (b[0] === 2 && b.length === 2 && b[1] & 2) window.__sent.end++;
            else if (b[0] === 2) window.__sent.opus++;
        }
        return send.call(this, data);
    };
})()"""
AUDIO = "import('./audio.js').then((a) => a.debug)"


def speech_wav(path):
    """Ten seconds of a voice-like sound for Chrome's fake microphone: harmonics of 150 Hz, swelling four times a second."""
    import wave
    rate = 48000
    frames = bytearray()
    for i in range(rate * 10):
        t = i / rate
        v = sum(math.sin(2 * math.pi * 150 * k * t) / k for k in range(1, 6)) * (0.6 + 0.4 * math.sin(2 * math.pi * 4 * t)) * 0.25
        frames += int(max(-1, min(1, v)) * 32767).to_bytes(2, "little", signed=True)
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes(bytes(frames))
    return path


def until(page, expression, timeout):
    """Polls from outside the page: Playwright's own waits evaluate strings in the page, which the relay's CSP blocks."""
    deadline = time.time() + timeout
    while time.time() < deadline:
        if page.evaluate(expression):
            return True
        time.sleep(0.1)
    return False


def snapshot(page, path):
    """Saves the floating window's canvas as a PNG, for a look at what the player sees over the game."""
    import base64
    data = page.evaluate("document.querySelector('canvas').toDataURL('image/png')")
    path.write_bytes(base64.b64decode(data.split(",", 1)[1]))


def open_pip(page):
    page.evaluate("document.querySelector('#code-pip').hidden = false; document.querySelector('#pip').hidden = false")
    page.click("#pip" if page.evaluate("!document.getElementById('screen-live').hidden") else "#code-pip")
    return until(page, "document.pictureInPictureElement !== null", 3)


FIRST_MIC_FAILS = """(() => {
    const real = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
    let first = true;
    navigator.mediaDevices.getUserMedia = (...args) => {
        if (!first) return real(...args);
        first = false;
        return Promise.reject(new DOMException('in use', 'NotReadableError'));
    };
})()"""
MEDIA_KEYS = """(() => {
    window.__keys = {};
    navigator.mediaSession.setActionHandler = (action, handler) => { window.__keys[action] = handler; };
})()"""


def page_states(pw, browser, p, shots):
    """What the page does on its own, against a scripted relay: no game server and no real link."""
    def shown(page, id):
        return page.evaluate(f"!document.getElementById('{id}').hidden")

    def open_with(on_message, context={}, script=None):
        ctx = browser.new_context(permissions=["microphone"], **context)
        page = ctx.new_page()
        if script:
            page.add_init_script(script)
        sent = []

        def relay(ws):
            def receive(raw):
                if isinstance(raw, str):
                    sent.append(json.loads(raw))
                    on_message(ws, sent[-1])
            ws.on_message(receive)
        page.route_web_socket("**/ws", relay)
        page.goto(f"http://127.0.0.1:{RELAY_PORT}/")
        page.click("#start")
        return page, sent

    def say(ws, **msg):
        ws.send(json.dumps(msg))

    def live(disabled=False, pong=True):
        def relay(ws, msg):
            if msg["t"] == "hello":
                say(ws, t="linked", uuid=offline_uuid("VgPage"), name="VgPage", token="x")
                say(ws, t="status", state="ready", server="s1", name="VgPage")
                say(ws, t="vstate", disabled=disabled, group=None, groups=[
                    {"id": offline_uuid("g"), "name": "From the mod", "type": "normal", "password": True, "joinable": False, "members": 2}])
            elif msg["t"] == "ping" and pong:
                say(ws, t="pong")
        return relay

    page = browser.new_context().new_page()
    asked = []
    page.on("request", lambda request: asked.append(request.url))
    page.route("**/brand.json", lambda route: route.fulfill(json={"name": "Voice", "fontDisplay": "Plus Jakarta Sans", "fontBody": "Inter"}))
    page.goto(f"http://127.0.0.1:{RELAY_PORT}/")
    loaded = until(page, "['Inter', 'Plus Jakarta Sans'].every((name) => [...document.fonts].some((f) => f.family.replaceAll('\"', '') === name"
                   " && f.status === 'loaded'))", 5)
    check(p + "the fonts that come with the page load from it, without asking Google", loaded and not any("google" in u for u in asked), asked)
    page.context.close()

    def branded(brand, texts={}, scheme="light", locale="en-US"):
        page = browser.new_context(color_scheme=scheme, locale=locale).new_page()
        page.route("**/brand.json", lambda route: route.fulfill(json={"name": "Voice", **brand}))
        page.route("**/custom/custom.css", lambda route: route.fulfill(body="h1 { color: rgb(1, 2, 3); }", content_type="text/css"))
        for code, own in texts.items():
            page.route(f"**/lang/{code}.json", (lambda own: lambda route: route.fulfill(json=own))(own))
        page.goto(f"http://127.0.0.1:{RELAY_PORT}/")
        until(page, "!document.getElementById('main').hidden", 5)
        return page

    title = "document.querySelector('#screen-start h1').textContent"
    langs = {"languages": [{"code": "en", "name": "English"}, {"code": "id", "name": "Bahasa Indonesia"}, {"code": "pt-br", "name": "Portugu\u00eas"}], "language": "id"}
    own = {"pt-br": {"startTitle": "Voz no navegador"}}
    page = branded(langs, own, locale="pt-PT")
    first = page.evaluate(title)
    rest = page.inner_text("#start")
    page.select_option("#lang", "id")
    until(page, "document.documentElement.lang === 'id'", 5)
    check(p + "an owner's language is picked by the browser's, falls back to English where it has no text, and can be switched",
          first == "Voz no navegador" and rest == "Start" and page.evaluate(title) not in (first, "Voice chat in your browser")
          and page.evaluate("localStorage.getItem('voice.lang')") == "id", (first, rest, page.evaluate(title)))
    page.context.close()
    page = branded(langs, own, locale="de-DE")
    check(p + "a browser in a language the page does not have gets the owner's default", page.evaluate("document.documentElement.lang") == "id",
          page.evaluate("document.documentElement.lang"))
    page.context.close()

    logo = "data:image/svg+xml,<svg xmlns='http://www.w3.org/2000/svg' width='30' height='30'/>"
    page = browser.new_context(viewport={"width": 360, "height": 740}, locale="id-ID").new_page()
    page.route("**/custom/logo.svg", lambda route: route.fulfill(body=logo.split(",", 1)[1], content_type="image/svg+xml"))
    page.route("**/brand.json", lambda route: route.fulfill(json={"name": "Example Network", "logoUrl": "/custom/logo.svg", **langs}))
    page.goto(f"http://127.0.0.1:{RELAY_PORT}/")
    until(page, "!document.getElementById('main').hidden", 5)
    check(p + "the owner's logo replaces the page's own, and the name fits beside it on a small phone", until(
        page, "document.getElementById('logo').getBoundingClientRect().width > 0", 3)
        and page.evaluate("getComputedStyle(document.getElementById('mark')).display === 'none'"
                          " && document.getElementById('brand-name').scrollWidth <= document.getElementById('brand-name').clientWidth"),
        page.evaluate("[document.getElementById('brand-name').scrollWidth, document.getElementById('brand-name').clientWidth]"))
    page.context.close()

    page = browser.new_context(locale="id-ID").new_page()
    failed = []

    def flaky(route):
        """A relay that is just restarting: the first request for each file fails."""
        if route.request.url in failed:
            return route.continue_()
        failed.append(route.request.url)
        route.fulfill(status=502)
    page.route("**/brand.json", flaky)
    page.route("**/lang/en.json", flaky)
    page.goto(f"http://127.0.0.1:{RELAY_PORT}/")
    check(p + "a page opened while the relay restarts starts by itself, with its settings and languages",
          until(page, "!document.getElementById('main').hidden && document.documentElement.lang === 'id'", 8) and len(failed) == 2, failed)
    page.context.close()

    background = "getComputedStyle(document.body).backgroundColor"
    seen = {}
    for theme in ("auto", "light", "dark"):
        for scheme in ("light", "dark"):
            page = branded({"theme": theme, "cssUrl": "/custom/custom.css"}, scheme=scheme)
            styled = until(page, "getComputedStyle(document.querySelector('h1')).color === 'rgb(1, 2, 3)'", 3)
            seen[theme, scheme] = page.evaluate(background)
            page.context.close()
    light, dark = seen["auto", "light"], seen["auto", "dark"]
    check(p + "the owner's theme wins over the browser's, and auto follows it", light != dark and seen["light", "dark"] == light and seen["dark", "light"] == dark, seen)
    check(p + "the owner's custom.css wins over the page's own styles", styled, None)

    page, _ = open_with(lambda ws, msg: ws.close(code=4004))
    check(p + "an outdated page says so and stops reconnecting", until(page, "!document.getElementById('screen-outdated').hidden", 5)
          and not shown(page, "notice-reconnect"), page.inner_text("main")[:200])
    page.context.close()

    codes = []
    conns = []

    def code_only(ws, msg):
        if msg["t"] == "hello":
            conns.append((ws, msg.get("token")))
            say(ws, t="code", code="123456")
        elif msg["t"] == "ping":
            say(ws, t="pong")
    page, _ = open_with(code_only)
    until(page, "document.getElementById('code-a').textContent === '123'", 5)
    # What another tab does when it links.
    page.evaluate("localStorage.setItem('voice.token', 'of-the-other-tab')")
    conns[0][0].close(code=1001)
    page.wait_for_timeout(2500)
    check(p + "a tab on its code screen does not take the token of another tab", [token for _, token in conns] == [None, None]
          and page.evaluate("localStorage.getItem('voice.token')") == "of-the-other-tab", [token for _, token in conns])
    page.context.close()

    def short_code(ws, msg):
        if msg["t"] in ("hello", "newCode"):
            codes.append(msg["t"])
            say(ws, t="code", code="123456")
        elif msg["t"] == "ping":
            say(ws, t="pong")
    page, _ = open_with(short_code)
    until(page, "document.getElementById('code-a').textContent === '123'", 5)
    page.evaluate("window.voice.state.expiresAt = Date.now() - 1")
    # Not time.sleep: the scripted relay only answers while Playwright runs.
    page.wait_for_timeout(2500)
    check(p + "an expired code is replaced by itself, once", codes == ["hello", "newCode"], codes)
    page.context.close()

    page, sent = open_with(live(pong=False), script=MEDIA_KEYS)
    until(page, "!document.getElementById('screen-live').hidden", 5)
    muted = "document.getElementById('mute').getAttribute('aria-pressed')"
    keys = []
    for _ in range(2):
        page.evaluate("window.__keys.pause()")
        keys.append(page.evaluate(muted))
    check(p + "the floating window's one button mutes and unmutes", keys == ["true", "false"], keys)
    check(p + "a group with an unknown password offers no Join button",
          page.evaluate("document.querySelector('.group .join').hidden && !document.querySelector('.group-note').hidden"), None)
    page.click("#deafen")
    started = time.time()
    lost = until(page, "!document.getElementById('notice-reconnect').hidden", 15)
    check(p + "a connection that stops answering is given up within 13 s", lost and time.time() - started < 13, round(time.time() - started, 1))
    back = until(page, "document.getElementById('notice-reconnect').hidden && !document.getElementById('screen-live').hidden", 5)
    page.wait_for_timeout(500)
    after = sent[max(i for i, m in enumerate(sent) if m["t"] == "hello"):]
    check(p + "deafen is kept over a reconnect and sent again", back and {"t": "deafen", "on": True} in after
          and page.evaluate("document.getElementById('deafen').getAttribute('aria-pressed')") == "true", after)
    page.context.close()

    page, sent = open_with(live(disabled=True))
    until(page, "!document.getElementById('screen-live').hidden", 5)
    page.wait_for_timeout(500)
    check(p + "a page that takes over follows the game server's deafen", not any(m["t"] == "deafen" for m in sent)
          and page.evaluate("document.getElementById('deafen').getAttribute('aria-pressed')") == "true", sent)
    page.context.close()

    page, _ = open_with(live(), script=FIRST_MIC_FAILS)
    until(page, "!document.getElementById('screen-live').hidden", 5)
    failed = shown(page, "notice-mic-device") and shown(page, "mic-retry")
    page.set_viewport_size({"width": 360, "height": 800})
    page.screenshot(path=str(shots / "mic-failed-360.png"), full_page=True)
    page.click("#mic-retry")
    check(p + "a microphone that failed can be tried again", failed and until(page, "document.getElementById('notice-mic-device').hidden", 5)
          and not shown(page, "mic-retry"), failed)
    page.context.close()

    mic_live = f"{AUDIO}.then((d) => d.micLive())"
    token_kept = "localStorage.getItem('voice.token')"

    def linked(conns, refuse_after=None, drop_after=None):
        """Links every connection, up to a number of them: later ones get a code instead, or are closed at once."""
        def relay(ws, msg):
            if msg["t"] == "hello":
                conns.append(ws)
                if drop_after is not None and len(conns) > drop_after:
                    return ws.close(code=1001)
                if refuse_after is not None and len(conns) > refuse_after:
                    return say(ws, t="code", code="123456")
            live()(ws, msg)
        return relay

    conns = []
    page, sent = open_with(linked(conns))
    until(page, "!document.getElementById('screen-live').hidden", 5)
    page.click("#unlink")
    page.wait_for_timeout(1000)
    gone = (shown(page, "screen-start") and sent[-1] == {"t": "unlink"} and not page.evaluate(mic_live)
            and page.evaluate(token_kept) is None)
    # Heard only if the page kept its connection open for the answer.
    say(conns[0], t="unlinked")
    page.wait_for_timeout(5500)
    check(p + "unlink forgets the link at once, and still hears the relay's answer a second later", gone
          and not shown(page, "notice-unlink"), (gone, sent[-3:]))
    page.context.close()

    page, sent = open_with(live())
    until(page, "!document.getElementById('screen-live').hidden", 5)
    page.click("#unlink")
    told = until(page, "!document.getElementById('notice-unlink').hidden", 9) and shown(page, "screen-start")
    page.set_viewport_size({"width": 360, "height": 800})
    page.screenshot(path=str(shots / "unlink-unconfirmed-360.png"), full_page=True)
    page.click("#start")
    # Waits for the new link as well: closing Chrome's context while it opens the microphone can take the whole browser down.
    check(p + "an unlink the relay did not answer says so, until the next start", told and until(
        page, "document.getElementById('notice-unlink').hidden && !document.getElementById('screen-live').hidden", 5), page.inner_text("main")[:300])
    page.context.close()

    conns = []
    page, sent = open_with(linked(conns, drop_after=1))
    until(page, "!document.getElementById('screen-live').hidden", 5)
    conns[0].close(code=1001)
    for _ in range(50):
        if len(conns) > 1:
            break
        page.wait_for_timeout(100)
    # The first new try has just failed, and the next is two seconds away.
    page.wait_for_timeout(300)
    page.click("#unlink")
    check(p + "an unlink without a connection says at once that the relay was not told", until(
        page, "!document.getElementById('notice-unlink').hidden", 1) and shown(page, "screen-start")
        and not any(m["t"] == "unlink" for m in sent) and page.evaluate(token_kept) is None, sent[-3:])
    page.context.close()

    page, sent = open_with(live())
    until(page, "!document.getElementById('screen-live').hidden", 5)
    page.click("#unlink")
    page.click("#start")
    again = until(page, "!document.getElementById('screen-live').hidden", 5)
    page.wait_for_timeout(5500)
    check(p + "a player who starts again right after an unlink is not told about it later", again and not shown(page, "notice-unlink"),
          page.inner_text("main")[:300])
    page.context.close()

    conns = []
    page, sent = open_with(linked(conns))
    until(page, "!document.getElementById('screen-live').hidden", 5)
    window = bool(page.evaluate("document.pictureInPictureEnabled")) and open_pip(page)
    if not window:
        print("  no floating window in this Chrome, closing it not checked", flush=True)
    say(conns[0], t="code", code="654321")
    check(p + "an unlink from the game sends the page back to Start, lets go of the microphone and closes the floating window", until(
        page, "!document.getElementById('screen-start').hidden", 3) and not page.evaluate(mic_live) and page.evaluate(token_kept) is None
        and not shown(page, "notice-unlink") and until(page, "document.pictureInPictureElement === null", 2),
        (window, page.inner_text("main")[:300]))
    page.context.close()

    conns = []
    page, sent = open_with(linked(conns, refuse_after=1))
    until(page, "!document.getElementById('screen-live').hidden", 5)
    conns[0].close(code=1001)
    check(p + "a token that is refused after a reconnect gets a code, with the microphone still open", until(
        page, "document.getElementById('code-a').textContent === '123'", 8) and shown(page, "screen-code") and page.evaluate(mic_live),
        page.inner_text("main")[:300])
    page.context.close()

    page, sent = open_with(code_only, script="localStorage.setItem('voice.token', 'refused')")
    check(p + "a token that is refused at the start gets a code", until(page, "document.getElementById('code-a').textContent === '123'", 5)
          and shown(page, "screen-code") and sent[0].get("token") == "refused" and page.evaluate(token_kept) is None, sent[:2])
    page.context.close()

    # Chrome on a large tablet says it is a desktop browser; only the touch screen gives it away.
    tablet = {"has_touch": True, "is_mobile": True, "viewport": {"width": 1000, "height": 700}, "user_agent": browser.new_context().new_page().evaluate(
        "navigator.userAgent")}
    for name, device in (("phone", {k: v for k, v in pw.devices["Pixel 7"].items() if k != "default_browser_type"}), ("tablet", tablet)):
        page, _ = open_with(live(), context=device)
        until(page, "!document.getElementById('screen-live').hidden", 5)
        ok = page.evaluate("document.getElementById('talk-mode').hidden")
        if page.evaluate("document.pictureInPictureEnabled"):
            hint = "[...document.querySelectorAll('#screen-live .pip-hint')].some((h) => !h.hidden)"
            # The microphone is already allowed here, so the start tap opened the window by itself.
            ok = ok and until(page, "document.pictureInPictureElement !== null", 3) and until(page, f"!({hint})", 2)
            page.evaluate("document.exitPictureInPicture()")
            ok = ok and until(page, hint, 2)
            page.screenshot(path=str(shots / f"{name}-live.png"), full_page=True)
            page.click("#pip")
            ok = ok and until(page, "document.pictureInPictureElement !== null", 3) and until(page, f"!({hint})", 2)
        else:
            print(f"  {name}: no picture in picture in this Chrome, hint not checked", flush=True)
        check(p + f"{name}: treated as one, and told to open the floating window whenever it is closed", ok, page.inner_text("#screen-live")[:300])
        page.context.close()

        page, _ = open_with(code_only, context={**device, "viewport": {"width": 360, "height": 640}})
        until(page, "document.getElementById('code-a').textContent === '123'", 5)
        first = "document.querySelector('.steps li:not([hidden])')"
        if page.evaluate("document.pictureInPictureEnabled"):
            until(page, "document.pictureInPictureElement !== null", 3)
            page.evaluate("document.exitPictureInPicture()")
            ok = until(page, f"{first}.id === 'code-pip-step' && !{first}.classList.contains('done')", 2) and page.evaluate(
                "document.getElementById('code-pip').hidden")
            page.screenshot(path=str(shots / f"{name}-code.png"), full_page=True)
            page.click("#code-pip-step .pip-open")
            ok = ok and until(page, f"document.pictureInPictureElement !== null && {first}.classList.contains('done')", 3)
            page.screenshot(path=str(shots / f"{name}-code-open.png"), full_page=True)
            check(p + f"{name}: opening the floating window is the first step on the code screen, and is ticked off", ok, page.inner_text("main")[:300])
        page.context.close()

    page, _ = open_with(code_only)
    until(page, "document.getElementById('code-a').textContent === '123'", 5)
    check(p + "a computer gets the code steps without the floating window step", page.evaluate(
        "document.getElementById('code-pip-step').hidden && document.getElementById('code-pip').hidden === !document.pictureInPictureEnabled"),
        page.inner_text("main")[:300])
    page.context.close()


def chrome(pw, wav):
    """Headless Chrome that allows the microphone without asking and plays the file into it."""
    return pw.chromium.launch(channel="chrome", headless=True, args=[
        "--use-fake-ui-for-media-stream", "--use-fake-device-for-media-stream", f"--use-file-for-fake-audio-capture={wav}",
        "--autoplay-policy=no-user-gesture-required"])


def page_states_only():
    """Only the relay runs, to serve the page; everything the page hears comes from the script."""
    from playwright.sync_api import sync_playwright
    bench = Bench("page-states")
    bench.dir.mkdir(parents=True, exist_ok=True)
    try:
        if not check("[page-states] the relay starts", bench.start_relay(), bench.relay.text()[-500:]):
            return
        with sync_playwright() as pw:
            browser = chrome(pw, speech_wav(bench.dir / "speech.wav"))
            try:
                screens = bench.dir / "screens"
                screens.mkdir(exist_ok=True)
                page_states(pw, browser, "[page-states] ", screens)
            finally:
                browser.close()
    finally:
        bench.close()


def page_check(bench):
    """The real page in headless Chrome with a fake microphone, linked to bots on s1."""
    from playwright.sync_api import sync_playwright
    p = f"[{bench.version}] page "
    listener, speaker = "VgListen", "VgSpeaker"
    bots = bench.bot_process([listener, speaker])
    for name in (listener, speaker):
        if not bots.wait(lambda e, n=name: e.get("name") == n and e.get("type") == "join", 40):
            return check(p + "bots join", False, bots.since(0)[-10:])
    time.sleep(2)
    s1 = bench.s1
    wav = speech_wav(bench.dir / "speech.wav")
    problems = []
    with sync_playwright() as pw:
        browser = chrome(pw, wav)
        try:
            screens = bench.dir / "screens"
            screens.mkdir(exist_ok=True)
            page_states(pw, browser, p, screens)

            def open_page(name, shot=None):
                """Opens a page and links it to the bot; None (with a FAIL recorded) if that does not work."""
                context = browser.new_context(permissions=["microphone"])
                context.add_init_script(SEND_SPY)
                page = context.new_page()
                page.on("pageerror", lambda e: problems.append(f"{name}: {e}"))
                page.on("console", lambda m: problems.append(f"{name}: {m.text}") if m.type == "error" or "Content Security Policy" in m.text else None)
                page.goto(f"http://127.0.0.1:{RELAY_PORT}/")
                page.click("#start")
                if not check(p + f"{name}: the page shows a code", until(page, "document.getElementById('code-a').textContent.length === 3", 15),
                             page.inner_text("main")[:300]):
                    return None
                code = page.text_content("#code-a") + page.text_content("#code-b")
                time.sleep(1)
                check(p + f"{name}: nothing is sent before voice is ready", page.evaluate("window.__sent") == {"opus": 0, "end": 0},
                      page.evaluate("window.__sent"))
                if shot and page.evaluate("document.pictureInPictureEnabled") and open_pip(page):
                    time.sleep(0.3)
                    snapshot(page, bench.dir / shot)
                bots.send(name=name, cmd=f"voice {code}")
                live = until(page, "!document.getElementById('screen-live').hidden", 15)
                shown = (page.text_content("#live-as"), page.text_content("#live-server"))
                ok = live and name in shown[0] and shown[1] == "s1"
                check(p + f"{name}: links by the bot typing the code (live screen with the player's name and server)", ok,
                      (shown, page.inner_text("main")[:300]))
                return page if ok else None

            def sent(page):
                return page.evaluate("window.__sent")

            def hold_check(page, what, press, release):
                before = sent(page)
                press()
                time.sleep(1)
                held = sent(page)
                release()
                time.sleep(0.5)
                after = sent(page)
                return held["opus"] > before["opus"] and after["end"] == held["end"] + 1, (what, before, held, after)

            a = open_page(listener)
            if not a:
                return
            check(p + "push to talk is offered on a desktop browser", a.evaluate("!document.getElementById('talk-mode').hidden"), None)

            # Like windows: the page's frames and SVC's count both run from the helper's reset to the reading.
            first = sent(a)
            helper(s1, "mic reset", r"VGH mic")
            time.sleep(3)
            last = sent(a)
            count, line = mic_count(s1, offline_uuid(listener))
            check(p + "b: page mic frames reach SVC as the bot (MicrophonePacketEvent)", count > 0 and last["opus"] > first["opus"], (line, last))
            print(f"  {count} mic packets in SVC from {last['opus'] - first['opus']} frames the page sent in the same 3 s", flush=True)

            a.click("label:has(input[value='ptt'])")
            time.sleep(0.5)
            quiet = sent(a)
            time.sleep(1.5)
            check(p + "push to talk: nothing is sent without holding, and the choice is stored",
                  sent(a)["opus"] == quiet["opus"] and a.evaluate("localStorage.getItem('voice.mode')") == "ptt"
                  and a.evaluate("!document.getElementById('talk').closest('.ptt').hidden"), (quiet, sent(a)))
            check(p + "push to talk: holding V sends, letting go sends one end frame",
                  *hold_check(a, "V", lambda: a.keyboard.down("KeyV"), lambda: a.keyboard.up("KeyV")))
            a.hover("#talk")
            check(p + "push to talk: holding the button sends, letting go sends one end frame",
                  *hold_check(a, "button", a.mouse.down, a.mouse.up))
            a.click("label:has(input[value='vad'])")
            time.sleep(1)

            # Mute the page first, so its own voice does not come back from the other page later and the counts stay clean.
            before = sent(a)
            a.click("#mute")
            time.sleep(1)
            after_mute = sent(a)
            time.sleep(1)
            later = sent(a)
            check(p + "e: mute sends one end-of-speech frame and then nothing", after_mute["end"] == before["end"] + 1
                  and later["opus"] == after_mute["opus"] and later["end"] == after_mute["end"], (before, after_mute, later))

            pip = a.evaluate("document.pictureInPictureEnabled")
            if pip:
                check(p + "f: floating window opens from a click", open_pip(a), a.evaluate("String(document.pictureInPictureElement)"))
            else:
                print("  f: this Chrome reports document.pictureInPictureEnabled = false, floating window not testable here", flush=True)

            chain = a.evaluate(f"{AUDIO}.then((d) => d.chain())")
            check(p + "master gain x2 (after the limiter's own makeup gain) into a -3 dB limiter",
                  abs(chain["gain"] * 1.218 - 2) < 0.01 and chain["threshold"] == -3 and chain["ratio"] == 20, chain)

            a.evaluate(f"{AUDIO}.then((d) => {{ const t = d.tap(); const buf = new Float32Array(t.fftSize); window.__peak = 0;"
                       " window.__peakTimer = setInterval(() => { t.getFloatTimeDomainData(buf);"
                       " for (const v of buf) window.__peak = Math.max(window.__peak, Math.abs(v)); }, 20); })")
            decoded = a.evaluate(f"{AUDIO}.then((d) => d.playback.decoded)")
            helper(s1, f"play {speaker} 150", rf"VGH play {speaker} 150")
            named = until(a, f"[...document.querySelectorAll('#players .talking .player-name')].some((n) => n.textContent === '{speaker}')", 5)
            if pip:
                time.sleep(0.3)
                snapshot(a, bench.dir / "pip-live-muted.png")
            speaker_uuid = offline_uuid(speaker)
            row = f"#players li[data-uuid='{speaker_uuid}'] input"
            slide = "(v) => { const i = document.querySelector(\"" + row + "\"); i.value = v; i.dispatchEvent(new Event('input'));" \
                    " i.dispatchEvent(new Event('change')); }"
            if check(p + "the speaker gets a volume slider", until(a, f"document.querySelector(\"{row}\") !== null", 3), a.inner_html("#players")):
                a.evaluate(slide, 50)
                gains = a.evaluate(f"{AUDIO}.then((d) => d.gains())")
                stored = a.evaluate(f"localStorage.getItem('voice.vol.{speaker_uuid}')")
                check(p + "per-speaker volume sets that channel's gain and is stored", gains.get(speaker_uuid) == 0.5
                      and str(stored).startswith("0.5@"), (gains, stored))
                a.evaluate(slide, 100)
                check(p + "per-speaker volume back at 100% clears the stored entry",
                      a.evaluate(f"localStorage.getItem('voice.vol.{speaker_uuid}')") is None
                      and a.evaluate(f"{AUDIO}.then((d) => d.gains())").get(speaker_uuid) == 1, None)
            time.sleep(3.5)
            stats = a.evaluate(f"{AUDIO}.then((d) => d.playback)")
            peak = a.evaluate("window.__peak")
            check(p + "c: tone from SVC is decoded and played (non-silent output)", stats["decoded"] - decoded >= 140 and peak > 0.01,
                  (stats, decoded, peak))
            print(f"  decoded {stats['decoded'] - decoded} of 150 frames, {stats['dropped']} dropped, output peak {peak:.3f}", flush=True)
            check(p + "d: the speaker is marked as talking", named, a.inner_html("#players"))
            time.sleep(1)
            check(p + "d2: the mark clears after the tone ends, and the player stays listed", a.evaluate(
                "document.querySelectorAll('#players .talking').length === 0 && document.querySelectorAll('#players li').length > 0"), a.inner_html("#players"))

            phone = browser.new_context(**pw.devices["Pixel 7"])
            ph = phone.new_page()
            ph.goto(f"http://127.0.0.1:{RELAY_PORT}/")
            check(p + "push to talk is hidden on a phone", until(ph, "!document.getElementById('main').hidden && document.getElementById('talk-mode').hidden", 5), None)
            phone.close()

            # Two pages, each linked as one of the two bots standing together: each hears the other through SVC.
            b = open_page(speaker, "pip-code.png")
            if b:
                a.click("#mute")
                time.sleep(1)
                heard = {}
                for name, page in ((listener, a), (speaker, b)):
                    heard[name] = page.evaluate(f"{AUDIO}.then((d) => d.playback.decoded)")
                time.sleep(4)
                other = {listener: speaker, speaker: listener}
                for name, page in ((listener, a), (speaker, b)):
                    got = page.evaluate(f"{AUDIO}.then((d) => d.playback.decoded)") - heard[name]
                    talking = page.evaluate("[...document.querySelectorAll('#players .talking .player-name')].map((n) => n.textContent)")
                    check(p + f"two pages: {name}'s page hears {other[name]}'s page", got > 50, (got, talking))
                    print(f"  {name}'s page decoded {got} frames in 4 s, talking now {talking}", flush=True)
                if pip:
                    snapshot(b, bench.dir / "pip-live.png")

                a.evaluate("document.querySelectorAll('details.drawer').forEach((d) => { d.open = true; })")
                for width, height in ((360, 800), (1280, 900)):
                    for scheme in ("light", "dark"):
                        a.set_viewport_size({"width": width, "height": height})
                        a.emulate_media(color_scheme=scheme)
                        time.sleep(0.4)
                        a.screenshot(path=str(screens / f"live-{width}-{scheme}.png"), full_page=True)
                a.click("label:has(input[value='ptt'])")
                a.set_viewport_size({"width": 360, "height": 800})
                a.emulate_media(color_scheme="light")
                time.sleep(0.4)
                a.screenshot(path=str(screens / "live-ptt-360-light.png"), full_page=True)
                a.click("label:has(input[value='vad'])")

                check(p + "the microphone is open while linked", b.evaluate(f"{AUDIO}.then((d) => d.micLive())"), None)
                b.click("#unlink")
                time.sleep(0.5)
                unlinked = sent(b)
                time.sleep(1.5)
                check(p + "nothing is sent after unlink", sent(b) == unlinked
                      and b.evaluate("!document.getElementById('screen-start').hidden"), (unlinked, sent(b)))
                check(p + "unlink lets go of the microphone (track stopped)", not b.evaluate(f"{AUDIO}.then((d) => d.micLive())"), None)
                time.sleep(4)
                check(p + "the relay answers the unlink, so the page has nothing to warn about",
                      b.evaluate("document.getElementById('notice-unlink').hidden"), b.inner_text("main")[:300])
        finally:
            browser.close()
    check(p + "no page errors or CSP reports", not problems, problems[:10])


# ---------------------------------------------------------------- main

def main():
    if not args.no_build:
        build()
    if args.page_states:
        page_states_only()
        return summary()
    for jar in (f"platform-paper/build/libs/VoiceGate-Paper-{VERSION}.jar", "tools/e2e-helper/build/libs/VoiceGateE2E.jar",
                f"relay/build/install/VoiceGate-Relay/lib/relay-{VERSION}.jar"):
        assert (project / jar).is_file(), "Build first (" + jar + ")"
    for version in args.pairs.split(","):
        bench = Bench(version)
        try:
            print(f"== Paper {version} + Simple Voice Chat {PAIRS[version]['svc']}", flush=True)
            if bench.start():
                if args.page:
                    page_check(bench)
                elif args.load:
                    load(bench, args.load)
                else:
                    scenarios(bench)
        finally:
            bench.close()
        logs = [l for name in PORTS for l in (ROOT / version / name / "run.log").read_text(encoding="utf-8", errors="replace").splitlines()
                if ("ERROR" in l or "Exception" in l or "SEVERE" in l) and re.search("voicegate", l, re.I)
                and "No connection to the relay" not in l]  # expected while the relay restarts
        logs += [l for f in (ROOT / version).glob("relay-*.log") for l in f.read_text(encoding="utf-8", errors="replace").splitlines()
                 if "ERROR" in l or "Exception" in l]
        check(f"[{version}] no VoiceGate or relay errors in the logs", not logs, logs[:10])
    return summary()


def summary():
    failed = [r for r in results if not r[1]]
    print(f"\n{len(results) - len(failed)}/{len(results)} checks passed")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
