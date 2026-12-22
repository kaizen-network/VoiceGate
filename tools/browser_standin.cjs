// Browser stand-in: speaks the page's side of the relay protocol over WebSocket, for one or many sessions in one process.
// node tools/browser_standin.cjs --url ws://127.0.0.1:18080/ws --fixtures tools/fixtures/opus
// stdin:  {"s": "a", "op": "open"}            connect and say hello (with the stored token once there is one)
//         {"s": "a", "op": "mic", "frames": 50}  send fixture frames every 20 ms, then an end of speech frame
//         {"s": "a", "op": "micloop", "on": true}  keep sending fixture frames until turned off
//         {"s": "a", "op": "send", "msg": {...}}  send a control message
//         {"s": "a", "op": "reset"} | {"s": "a", "op": "stats"} | {"s": "a", "op": "close"} | {"exit": true}
// stdout: {"s": "a", "type": "msg", "msg": {...}} for every control message except pose (counted instead),
//         {"s": "a", "type": "heard", ...} for the first audio frame after open or reset, plus open, close and stats lines.
// A closed connection reconnects with backoff and resumes by token, like the page; close code 4002 (replaced) does not.
'use strict';
const fs = require('node:fs');
const path = require('node:path');
const readline = require('node:readline');

const args = {};
for (let i = 2; i < process.argv.length; i += 2) args[process.argv[i].replace(/^--/, '')] = process.argv[i + 1];
const fixtures = fs.readdirSync(args.fixtures).filter((f) => f.endsWith('.bin')).sort()
    .map((f) => fs.readFileSync(path.join(args.fixtures, f)));
const BACKOFF = [1000, 2000, 4000, 5000];
const sessions = new Map();

function emit(s, type, data) {
    process.stdout.write(JSON.stringify(Object.assign({s, type}, data)) + '\n');
}

function uuidAt(view, offset) {
    let hex = '';
    for (let i = 0; i < 16; i++) hex += view.getUint8(offset + i).toString(16).padStart(2, '0');
    return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

// 0x01 | channelId(16) | sender(16) | kind(1) | flags(1) | distance f32 | x,y,z f64 | seq i64 | opus
function heard(buffer) {
    const v = new DataView(buffer);
    if (v.byteLength < 71 || v.getUint8(0) !== 1) return null;
    return {channel: uuidAt(v, 1), sender: uuidAt(v, 17), kind: v.getUint8(33), whisper: (v.getUint8(34) & 1) === 1,
        distance: v.getFloat32(35), x: v.getFloat64(39), y: v.getFloat64(47), z: v.getFloat64(55), seq: Number(v.getBigInt64(63)),
        opusBytes: v.byteLength - 71};
}

function session(id) {
    let s = sessions.get(id);
    if (!s) {
        s = {id, token: null, ws: null, closing: false, failures: 0, heard: 0, kinds: {}, poses: 0, last: null, loop: null};
        sessions.set(id, s);
    }
    return s;
}

function open(s) {
    s.closing = false;
    const ws = new WebSocket(args.url);
    ws.binaryType = 'arraybuffer';
    s.ws = ws;
    ws.onopen = () => {
        s.failures = 0;
        const hello = {t: 'hello', v: 1, lang: 'en'};
        if (s.token) hello.token = s.token;
        ws.send(JSON.stringify(hello));
        emit(s.id, 'open', {withToken: Boolean(s.token)});
    };
    ws.onmessage = (event) => {
        if (typeof event.data === 'string') {
            const msg = JSON.parse(event.data);
            if (msg.t === 'pose') { s.poses++; return; }
            if (msg.t === 'linked') s.token = msg.token;
            emit(s.id, 'msg', {msg});
            return;
        }
        const frame = heard(event.data);
        if (!frame) return;
        s.heard++;
        s.kinds[frame.kind] = (s.kinds[frame.kind] || 0) + 1;
        s.last = frame;
        if (s.heard === 1) emit(s.id, 'heard', frame);
    };
    ws.onclose = (event) => {
        if (s.ws !== ws) return;
        emit(s.id, 'close', {code: event.code});
        s.ws = null;
        if (s.closing || event.code === 4002) return;
        const delay = BACKOFF[Math.min(s.failures++, BACKOFF.length - 1)];
        setTimeout(() => { if (!s.closing && !s.ws) open(s); }, delay);
    };
    ws.onerror = () => { };
}

function sendMic(s, opus, end) {
    if (!s.ws || s.ws.readyState !== WebSocket.OPEN) return;
    const frame = new Uint8Array(2 + (end ? 0 : opus.length));
    frame[0] = 2;
    frame[1] = end ? 2 : 0;
    if (!end) frame.set(opus, 2);
    s.ws.send(frame);
}

function mic(s, frames) {
    let i = 0;
    const timer = setInterval(() => {
        if (i >= frames) {
            clearInterval(timer);
            sendMic(s, null, true);
            emit(s.id, 'micdone', {frames});
            return;
        }
        sendMic(s, fixtures[i++ % fixtures.length], false);
    }, 20);
}

readline.createInterface({input: process.stdin}).on('line', (line) => {
    let cmd;
    try { cmd = JSON.parse(line); } catch { return; }
    if (cmd.exit) {
        for (const s of sessions.values()) { s.closing = true; if (s.ws) s.ws.close(1000); }
        setTimeout(() => process.exit(0), 300);
        return;
    }
    const s = session(cmd.s);
    switch (cmd.op) {
        case 'open': open(s); break;
        case 'mic': mic(s, cmd.frames || 50); break;
        case 'micloop':
            clearInterval(s.loop);
            s.loop = null;
            if (cmd.on) { let i = 0; s.loop = setInterval(() => sendMic(s, fixtures[i++ % fixtures.length], false), 20); }
            break;
        case 'send': if (s.ws && s.ws.readyState === WebSocket.OPEN) s.ws.send(JSON.stringify(cmd.msg)); break;
        case 'reset': s.heard = 0; s.kinds = {}; s.poses = 0; s.last = null; break;
        case 'stats': emit(s.id, 'stats', {heard: s.heard, kinds: s.kinds, poses: s.poses, last: s.last}); break;
        case 'close': s.closing = true; if (s.ws) s.ws.close(1000); break;
    }
});
process.stdin.on('end', () => process.exit(0));
