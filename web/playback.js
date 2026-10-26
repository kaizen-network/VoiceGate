// Heard audio: one Opus decoder per voice channel, a short jitter buffer on the audio clock, and 3D placement like the voice chat mod.
const HEADER = 71;
const STATIC = 2;
const TARGET_DELAY = 0.06;
const MAX_DELAY = 0.2;
const IDLE_MS = 5000;
const TALKING_MS = 400;
const DECODER = {codec: 'opus', sampleRate: 48000, numberOfChannels: 1};

let ctx = null;
let output = null;
let storedVolume = () => 1;
const channels = new Map();
const lastHeard = new Map();
const volumes = new Map();
export const stats = {decoded: 0, dropped: 0};

/** volumeOf(uuid) gives the saved volume for a speaker heard for the first time this session. */
export function attach(audioContext, destination, volumeOf) {
    ctx = audioContext;
    output = destination;
    storedVolume = volumeOf;
}

export function onFrame(buffer) {
    if (!ctx || buffer.byteLength < HEADER) return;
    const view = new DataView(buffer);
    if (view.getUint8(0) !== 1) return;
    const id = hex(buffer, 1, 16);
    let ch = channels.get(id);
    if (buffer.byteLength === HEADER) {
        // End of stream: the next one may start its sequence again, and its first packet needs a fresh decoder.
        if (ch) {
            retire(ch);
            ch.seq = -1n;
        }
        return;
    }
    const seq = view.getBigInt64(63);
    if (ch && seq <= ch.seq) return;
    if (!ch) {
        const sender = uuid(buffer, 17);
        ch = {sender, seq: -1n, frames: 0, last: 0, next: 0, decoder: null, panner: null, out: new GainNode(ctx, {gain: volumeFor(sender)})};
        ch.out.connect(output);
        ch.node = ch.out;
        channels.set(id, ch);
    }
    ch.seq = seq;
    ch.last = performance.now();
    lastHeard.set(ch.sender, ch.last);
    if (view.getUint8(33) === STATIC) {
        ch.node = ch.out;
    } else {
        if (!ch.panner) {
            // Volume 1 - d / distance, Simple Voice Chat's client falloff (PositionalAudioUtils.getDistanceVolume). Its OpenAL path is the same line at twice the level, static audio included; audio.js adds that doubling on the master gain.
            ch.panner = new PannerNode(ctx, {panningModel: 'HRTF', distanceModel: 'linear', refDistance: 0, rolloffFactor: 1});
            ch.panner.connect(ch.out);
        }
        ch.panner.maxDistance = Math.max(1, view.getFloat32(35));
        place(ch.panner, view.getFloat64(39), view.getFloat64(47), view.getFloat64(55));
        ch.node = ch.panner;
    }
    if (!ch.decoder) ch.decoder = decoder(ch);
    ch.decoder.decode(new EncodedAudioChunk({type: 'key', timestamp: ch.frames++ * 20000, data: new Uint8Array(buffer, HEADER)}));
}

function decoder(ch) {
    const d = new AudioDecoder({
        output: (data) => play(ch, data),
        error: () => {
            if (ch.decoder === d) ch.decoder = null;
        },
    });
    d.configure(DECODER);
    return d;
}

function retire(ch) {
    const d = ch.decoder;
    ch.decoder = null;
    // Flushed, not closed, so the frames still in the decoder are played.
    if (d && d.state === 'configured') d.flush().then(() => d.close(), () => { });
}

function play(ch, data) {
    const samples = new Float32Array(data.numberOfFrames);
    data.copyTo(samples, {planeIndex: 0, format: 'f32-planar'});
    data.close();
    if (ch.closed) return;
    stats.decoded++;
    const now = ctx.currentTime;
    if (ch.next < now) {
        ch.next = now + TARGET_DELAY;
    } else if (ch.next - now > MAX_DELAY) {
        stats.dropped++;
        return;
    }
    const buffer = new AudioBuffer({length: samples.length, sampleRate: DECODER.sampleRate, numberOfChannels: 1});
    buffer.copyToChannel(samples, 0);
    const source = new AudioBufferSourceNode(ctx, {buffer});
    source.connect(ch.node);
    source.start(ch.next);
    ch.next += buffer.duration;
}

/** Minecraft eye position and rotation in degrees; the axes match Web Audio's (x east, y up, z south). */
export function setListener(pose) {
    if (!ctx || ![pose.x, pose.y, pose.z, pose.yaw, pose.pitch].every(Number.isFinite)) return;
    const yaw = pose.yaw * Math.PI / 180;
    const pitch = pose.pitch * Math.PI / 180;
    const l = ctx.listener;
    const f = [-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch)];
    const u = [-Math.sin(yaw) * Math.sin(pitch), Math.cos(pitch), Math.cos(yaw) * Math.sin(pitch)];
    place(l, pose.x, pose.y, pose.z);
    // Firefox has only the older setOrientation call.
    if (!l.forwardX) {
        l.setOrientation(...f, ...u);
        return;
    }
    [l.forwardX.value, l.forwardY.value, l.forwardZ.value] = f;
    [l.upX.value, l.upY.value, l.upZ.value] = u;
}

function place(node, x, y, z) {
    if (!node.positionX) {
        node.setPosition(x, y, z);
        return;
    }
    node.positionX.value = x;
    node.positionY.value = y;
    node.positionZ.value = z;
}

function volumeFor(sender) {
    if (!volumes.has(sender)) volumes.set(sender, clampVolume(storedVolume(sender)));
    return volumes.get(sender);
}

function clampVolume(factor) {
    return Math.max(0, Math.min(2, Number.isFinite(factor) ? factor : 1));
}

export function setVolume(sender, factor) {
    const key = String(sender).toLowerCase();
    volumes.set(key, clampVolume(factor));
    for (const ch of channels.values()) {
        if (ch.sender === key) ch.out.gain.value = volumes.get(key);
    }
}

/** Each live channel's gain by sender, for the page bench. */
export function gains() {
    return Object.fromEntries([...channels.values()].map((ch) => [ch.sender, ch.out.gain.value]));
}

/** Drops idle channels and returns the senders heard in the last moments, oldest first. */
export function tick() {
    const now = performance.now();
    for (const [id, ch] of channels) {
        if (now - ch.last > IDLE_MS) close(id, ch);
    }
    for (const [sender, at] of lastHeard) {
        if (now - at > TALKING_MS) lastHeard.delete(sender);
    }
    return [...lastHeard.keys()];
}

export function stopAll() {
    for (const [id, ch] of channels) close(id, ch);
    lastHeard.clear();
}

function close(id, ch) {
    ch.closed = true;
    if (ch.decoder && ch.decoder.state !== 'closed') ch.decoder.close();
    ch.decoder = null;
    ch.out.disconnect();
    if (ch.panner) ch.panner.disconnect();
    channels.delete(id);
}

function hex(buffer, from, length) {
    return Array.from(new Uint8Array(buffer, from, length), (b) => b.toString(16).padStart(2, '0')).join('');
}

function uuid(buffer, from) {
    const h = hex(buffer, from, 16);
    return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}
