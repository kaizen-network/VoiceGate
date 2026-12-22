// Audio engine: microphone to Opus frames on the socket, heard frames to the speakers, and the floating window.
// app.js calls init(ui) once on load, prepare() from a start tap, start(ws, ui) when voice is ready, stop() when it is not, and release() when the microphone is no longer wanted (unlink, replaced). Page controls call setMuted, setDeafened, setMode, setTalkHeld, setVolume (one speaker) and setOutputVolume (everything).
import * as playback from './playback.js';
import * as pip from './pip.js';

const OPUS = {codec: 'opus', sampleRate: 48000, numberOfChannels: 1};
// 20 ms frames and no DTX: the voice chat mod always decodes 960-sample frames.
const ENCODER = {...OPUS, opus: {format: 'opus', frameDuration: 20000, application: 'voip', useinbandfec: true, packetlossperc: 5, usedtx: false}};
const MIC = {echoCancellation: true, noiseSuppression: true, autoGainControl: true};
const FRAME_MS = 20;
const VAD_OPEN_DB = -50;
const VAD_CLOSE_DB = -55;
const VAD_HANG_MS = 300;
const MAX_BUFFERED = 64 * 1024;
const MIC_FLAG_END = 2;
const MAX_RECENT = 8;
// Simple Voice Chat plays voices at twice the decoded level (see playback.js); the limiter keeps that from clipping.
const LEVEL = 2;
// Chrome's compressor adds makeup gain below its threshold, (1 / curve(1))^0.6 = x1.218 (+1.7 dB) at these settings, measured.
const MAKEUP = 1.218;
const LIMITER = {threshold: -3, knee: 0, ratio: 20, attack: 0.001, release: 0.1};

let ui = null;
let ctx = null;
let master = null;
let limiter = null;
let worklet = null;
let source = null;
let stream = null;
// Bumped by every acquire() and release(), so a getUserMedia that finishes after a newer call knows its stream is unwanted.
let micGen = 0;
let ws = null;
let encoder = null;
let frames = 0;
let muted = false;
let deafened = false;
let volume = 1;
let mode = 'vad';
let vadOpen = false;
let quietMs = 0;
let keyHeld = false;
let buttonHeld = false;
let talking = false;
let tickTimer = 0;
let shownSpeakers = '';
let shownRecent = '';
const recent = new Map();
const view = {level: 0, speakers: []};
const micStats = {frames: 0, sent: 0, ends: 0};

// Read by the page bench to check audio end to end.
export const debug = {
    mic: micStats,
    playback: playback.stats,
    gains: playback.gains,
    tap() {
        const analyser = new AnalyserNode(ctx, {fftSize: 2048});
        limiter.connect(analyser);
        return analyser;
    },
    chain() {
        return {gain: master.gain.value, threshold: limiter.threshold.value, ratio: limiter.ratio.value};
    },
    micLive() {
        return Boolean(stream && stream.getAudioTracks().some((t) => t.readyState === 'live'));
    },
};

export async function supported() {
    let opus = false;
    try {
        opus = typeof AudioEncoder === 'function' && typeof AudioDecoder === 'function'
            && (await AudioEncoder.isConfigSupported(ENCODER)).supported === true
            && (await AudioDecoder.isConfigSupported(OPUS)).supported === true;
    } catch {
        opus = false;
    }
    return {opus, pip: pip.supported()};
}

export function init(pageUi) {
    ui = pageUi;
    pip.init(ui, view);
    if (!(window.AudioContext && 'setSinkId' in AudioContext.prototype)) ui.speakerSelect.closest('label').hidden = true;
    ui.micSelect.addEventListener('change', () => {
        if (!worklet) return;
        acquire().then(() => ui.setMicError(false), () => ui.setMicError(true));
    });
    ui.speakerSelect.addEventListener('change', () => {
        if (ctx && ctx.setSinkId) ctx.setSinkId(ui.speakerSelect.value).catch(() => { });
    });
}

// Called from the tap before prepare(); the window must be requested before anything is awaited, while the tap still counts.
// Async only so a throw becomes a rejection; the body up to the request runs inside the tap.
export async function openPip() {
    return pip.open();
}

export async function prepare() {
    context();
    // Not awaited: without the tap's activation it stays pending until the next gesture, and the mic does not need it.
    ctx.resume().catch(() => { });
    if (!worklet) {
        await ctx.audioWorklet.addModule(new URL('mic-worklet.js', import.meta.url));
        worklet = new AudioWorkletNode(ctx, 'mic-frames', {numberOfInputs: 1, numberOfOutputs: 0, channelCount: 1, channelCountMode: 'explicit'});
        worklet.port.onmessage = (event) => onMicFrame(event.data);
        navigator.mediaDevices.addEventListener('devicechange', () => fillDevices().catch(() => { }));
    }
    try {
        // Not active once every track ended, for example when the microphone was unplugged.
        if (!stream || !stream.active) await acquire();
        ui.setMicError(false);
    } finally {
        // Also after a failure, so the player can pick another microphone.
        await fillDevices().catch(() => { });
    }
}

export function start(socket, pageUi) {
    ui = pageUi;
    ws = socket;
    context();
    ctx.resume().catch(() => { });
    vadOpen = false;
    quietMs = 0;
    talking = false;
    addEventListener('keydown', onKey);
    addEventListener('keyup', onKey);
    addEventListener('blur', releaseKey);
    clearInterval(tickTimer);
    tickTimer = setInterval(tick, 250);
    pip.mediaKeys(true, muted);
}

export function stop() {
    ws = null;
    talking = false;
    if (encoder && encoder.state !== 'closed') encoder.close();
    encoder = null;
    clearInterval(tickTimer);
    removeEventListener('keydown', onKey);
    removeEventListener('keyup', onKey);
    removeEventListener('blur', releaseKey);
    keyHeld = false;
    pip.mediaKeys(false);
    playback.stopAll();
    recent.clear();
    view.level = 0;
    view.speakers = [];
    shownSpeakers = '';
    shownRecent = '';
    if (ui) {
        ui.setLevel(0);
        ui.setSpeakers([]);
        ui.setRecent([]);
    }
}

/** Lets go of the microphone (the browser's mic indicator goes off); the next prepare() opens it again. */
export function release() {
    micGen++;
    dropMic();
}

function dropMic() {
    if (source) source.disconnect();
    source = null;
    if (stream) for (const track of stream.getTracks()) track.stop();
    stream = null;
}

export function setMuted(on) {
    muted = Boolean(on);
    if (muted) endSpeech();
    if (ws) pip.mediaKeys(true, muted);
}

export function setDeafened(on) {
    deafened = Boolean(on);
    applyGain();
}

/** 'vad' sends while voice is detected; 'ptt' only while V or the hold button is held. */
export function setMode(value) {
    mode = value === 'ptt' ? 'ptt' : 'vad';
}

export function setTalkHeld(on) {
    buttonHeld = Boolean(on);
}

/** Volume for one speaker, 0 to 2 (1 = as sent). */
export function setVolume(uuid, factor) {
    playback.setVolume(uuid, factor);
}

/** Volume for everything heard, 0 to 2 (1 = the voice chat mod's own level). */
export function setOutputVolume(factor) {
    volume = Math.max(0, Math.min(2, Number(factor) || 0));
    applyGain();
}

export function onPose(msg) {
    playback.setListener(msg);
}

export function onBinary(buffer) {
    if (ws && !deafened) playback.onFrame(buffer);
}

function context() {
    if (ctx) return;
    ctx = new AudioContext({sampleRate: 48000});
    master = new GainNode(ctx);
    limiter = new DynamicsCompressorNode(ctx, LIMITER);
    master.connect(limiter).connect(ctx.destination);
    applyGain();
    playback.attach(ctx, master, (uuid) => ui.volumeOf(uuid));
    if (ui && ui.speakerSelect.value && ctx.setSinkId) ctx.setSinkId(ui.speakerSelect.value).catch(() => { });
    // A phone call or another app taking audio focus suspends the context; it comes back when the browser allows it.
    ctx.addEventListener('statechange', () => {
        if (ws && (ctx.state === 'suspended' || ctx.state === 'interrupted')) ctx.resume().catch(() => { });
    });
}

function applyGain() {
    if (master) master.gain.value = deafened ? 0 : LEVEL / MAKEUP * volume;
}

async function acquire() {
    const id = ui ? ui.micSelect.value : '';
    // The old tracks go first: phones with one microphone cannot open a second stream while the first is live.
    dropMic();
    const gen = ++micGen;
    let opened;
    try {
        opened = await navigator.mediaDevices.getUserMedia({audio: id ? {...MIC, deviceId: {exact: id}} : MIC});
    } catch (e) {
        if (gen !== micGen) return;
        throw e;
    }
    // A newer acquire() or a release() ran while this one waited; that call decides, so this stream is let go.
    if (gen !== micGen) {
        for (const track of opened.getTracks()) track.stop();
        return;
    }
    stream = opened;
    // An unplugged microphone or a headset that lost its connection ends the track (stop() does not fire this). The player may be in the game and unable to act, so the page goes on with the default microphone. One that ends at once is broken and is only reported.
    const openedAt = performance.now();
    for (const track of opened.getAudioTracks()) {
        track.addEventListener('ended', () => {
            if (stream !== opened) return;
            if (performance.now() - openedAt < 3000) {
                ui.setMicError(true);
                return;
            }
            ui.micSelect.value = '';
            acquire().then(() => ui.setMicError(false), () => ui.setMicError(true));
        });
    }
    source = ctx.createMediaStreamSource(opened);
    source.connect(worklet);
}

async function fillDevices() {
    if (!ui) return;
    const devices = await navigator.mediaDevices.enumerateDevices();
    fill(ui.micSelect, devices.filter((d) => d.kind === 'audioinput'), 'deviceMic');
    fill(ui.speakerSelect, devices.filter((d) => d.kind === 'audiooutput'), 'deviceSpeaker');
}

function fill(select, devices, label) {
    const chosen = select.value;
    // The browser's own "default" and "communications" entries duplicate the page's Default option.
    const options = devices.filter((d) => d.deviceId && d.deviceId !== 'default' && d.deviceId !== 'communications')
        .map((d, i) => new Option(d.label || ui.t(label) + ' ' + (i + 1), d.deviceId));
    select.replaceChildren(select.options[0], ...options);
    select.value = options.some((o) => o.value === chosen) ? chosen : '';
}

function onMicFrame(samples) {
    if (!ws) return;
    micStats.frames++;
    let sum = 0;
    for (const s of samples) sum += s * s;
    const db = 10 * Math.log10(sum / samples.length + 1e-12);
    if (db >= VAD_OPEN_DB) vadOpen = true;
    if (db >= VAD_CLOSE_DB) quietMs = 0;
    else if ((quietMs += FRAME_MS) >= VAD_HANG_MS) vadOpen = false;
    view.level = muted ? 0 : Math.max(0, Math.min(1, (db + 60) / 50));
    ui.setLevel(view.level);

    const open = mode === 'ptt' ? keyHeld || buttonHeld : vadOpen;
    if (muted || !open) {
        endSpeech();
        return;
    }
    talking = true;
    if (!encoder) encoder = newEncoder();
    if (encoder.encodeQueueSize > 5) return;
    const data = new AudioData({format: 'f32-planar', sampleRate: 48000, numberOfFrames: samples.length, numberOfChannels: 1,
        timestamp: frames++ * FRAME_MS * 1000, data: samples});
    encoder.encode(data);
    data.close();
}

function newEncoder() {
    const enc = new AudioEncoder({
        output: (chunk) => sendOpus(chunk),
        error: () => {
            if (encoder === enc) encoder = null;
        },
    });
    enc.configure(ENCODER);
    return enc;
}

// Frames that come out of the encoder after speech ended are trailing silence and are dropped, so the end marker stays last.
function sendOpus(chunk) {
    if (!talking || !ws || ws.readyState !== WebSocket.OPEN || ws.bufferedAmount > MAX_BUFFERED) return;
    const frame = new Uint8Array(2 + chunk.byteLength);
    frame[0] = 0x02;
    chunk.copyTo(frame.subarray(2));
    ws.send(frame);
    micStats.sent++;
}

function endSpeech() {
    if (!talking) return;
    talking = false;
    if (ws && ws.readyState === WebSocket.OPEN) {
        ws.send(new Uint8Array([0x02, MIC_FLAG_END]));
        micStats.ends++;
    }
}

function onKey(event) {
    if (event.code !== 'KeyV') return;
    if (event.type === 'keyup') {
        keyHeld = false;
        return;
    }
    if (!typing(event.target) && !event.ctrlKey && !event.metaKey && !event.altKey) keyHeld = true;
}

function typing(el) {
    return el instanceof Element
        && (el.isContentEditable || el.matches('textarea, select, input:not([type="radio"], [type="checkbox"], [type="range"], [type="button"])'));
}

function releaseKey() {
    keyHeld = false;
}

function tick() {
    const now = performance.now();
    const talkers = playback.tick();
    for (const uuid of talkers) recent.set(uuid, now);
    while (recent.size > MAX_RECENT) {
        let oldest = null;
        for (const [uuid, at] of recent) if (oldest === null || at < recent.get(oldest)) oldest = uuid;
        recent.delete(oldest);
    }
    const nameOf = (uuid) => ui.nameOf(uuid) ?? ui.t('talkingUnknown');

    const names = [...new Set(talkers.map(nameOf))];
    view.speakers = names;
    if (names.join('\n') !== shownSpeakers) {
        shownSpeakers = names.join('\n');
        ui.setSpeakers(names);
    }
    // First heard first, so rows do not move under a finger on a slider.
    const list = [...recent.keys()].map((uuid) => ({uuid, name: nameOf(uuid)}));
    const key = list.map((e) => e.uuid + ' ' + e.name).join('\n');
    if (key !== shownRecent) {
        shownRecent = key;
        ui.setRecent(list);
    }
}
