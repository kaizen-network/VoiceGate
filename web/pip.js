// Floating window: a canvas streamed into a muted video that goes picture in picture, so a phone player sees voice state over the game.
// Built at load and kept playing, so open() can ask for the window straight from the tap without awaiting anything first.
const W = 320;
const H = 180;
const PAD = 16;
const BG = '#15181c';
const FG = '#ffffff';
const DIM = '#a9b0ba';
const OFF = '#f05d5e';
const FONT = 'system-ui, -apple-system, "Segoe UI", Roboto, sans-serif';

let ui = null;
let view = {level: 0, speakers: []};
let timer = 0;

const canvas = document.createElement('canvas');
canvas.width = W;
canvas.height = H;
canvas.hidden = true;
const g = canvas.getContext('2d');
const video = document.createElement('video');
video.muted = true;
video.playsInline = true;
video.hidden = true;
video.srcObject = canvas.captureStream(10);
document.body.append(canvas, video);
draw();
video.play().catch(() => { });

// Drawn on a timer: requestAnimationFrame stops while the page is hidden, which is exactly when the window matters.
video.addEventListener('enterpictureinpicture', () => {
    clearInterval(timer);
    timer = setInterval(draw, 100);
    draw();
});
video.addEventListener('leavepictureinpicture', () => {
    clearInterval(timer);
    timer = 0;
});

export function init(pageUi, liveView) {
    ui = pageUi;
    view = liveView;
    draw();
}

/** While voice is on, the window's play and pause buttons switch mute: the only control a phone player can reach from the game. */
export function mediaKeys(on, muted = false) {
    if (!('mediaSession' in navigator)) return;
    // Both switch, because the window can keep showing pause: its video never stops, muted or not.
    for (const action of ['play', 'pause']) {
        try { navigator.mediaSession.setActionHandler(action, on ? () => ui.setMuted(!ui.state.muted) : null); } catch { }
    }
    navigator.mediaSession.playbackState = on ? (muted ? 'paused' : 'playing') : 'none';
}

export function supported() {
    return document.pictureInPictureEnabled === true && typeof video.requestPictureInPicture === 'function' && !video.disablePictureInPicture;
}

export function open() {
    if (document.pictureInPictureElement === video) return Promise.resolve();
    const request = video.requestPictureInPicture();
    if (video.paused) video.play().catch(() => { });
    return request;
}

function draw() {
    g.fillStyle = BG;
    g.fillRect(0, 0, W, H);
    if (!ui) return;
    const s = ui.state;
    const accent = getComputedStyle(document.documentElement).getPropertyValue('--accent').trim() || '#5b8def';
    if (s.reconnecting) {
        wrap(ui.t('noticeReconnect'), 26, 60);
        return;
    }
    if (s.screen === 'code' && s.code) {
        line(ui.t('codeTitle'), PAD, 30, 16, DIM);
        line(s.code.slice(0, 3) + ' ' + s.code.slice(3), PAD, 92, 60, FG, '800');
        line(ui.t('codeStep2', {command: '/' + s.command}), PAD, 128, 18, FG, '700');
        const left = Math.max(0, Math.ceil((s.expiresAt - Date.now()) / 1000));
        line(left > 0 ? ui.t('codeExpires', {time: Math.floor(left / 60) + ':' + String(left % 60).padStart(2, '0')}) : ui.t('codeExpired'),
            PAD, 162, 15, DIM);
        return;
    }
    if (s.screen !== 'live') {
        const title = {start: 'startConnecting', waiting: 'waitingTitle', mod: 'modTitle', replaced: 'replacedTitle',
            outdated: 'outdatedTitle', unsupported: 'unsupportedTitle'}[s.screen] ?? 'startConnecting';
        wrap(ui.t(title), 26, 60);
        if (s.server) line(s.server, PAD, H - PAD, 15, DIM);
        return;
    }
    mic(PAD, 18, s.muted || s.noMic, accent);
    if (s.noMic) {
        line(ui.t('pipNoMic'), 56, 42, 18, OFF, '700');
    } else {
        g.fillStyle = 'rgba(255,255,255,0.14)';
        g.fillRect(56, 30, W - 56 - PAD, 12);
        if (!s.muted) {
            g.fillStyle = accent;
            g.fillRect(56, 30, (W - 56 - PAD) * Math.max(0, Math.min(1, view.level)), 12);
        }
    }
    if (view.speakers.length) {
        view.speakers.slice(0, 3).forEach((name, i) => line(name, PAD, 86 + i * 26, 21, FG, '700'));
    } else {
        line(ui.t('talkingNone'), PAD, 86, 18, DIM);
    }
    line([s.server, ui.t('liveGroup') + ': ' + (s.group ?? ui.t('liveNoGroup'))].filter(Boolean).join('  ·  '), PAD, H - PAD, 15, DIM);
}

/** A microphone glyph, struck through when muted. */
function mic(x, y, muted, accent) {
    g.lineWidth = 3;
    g.lineCap = 'round';
    g.strokeStyle = muted ? DIM : accent;
    g.beginPath();
    g.roundRect(x + 9, y, 10, 18, 5);
    g.moveTo(x + 4, y + 12);
    g.arc(x + 14, y + 12, 10, Math.PI, 0, true);
    g.moveTo(x + 14, y + 22);
    g.lineTo(x + 14, y + 28);
    g.stroke();
    if (muted) {
        g.strokeStyle = OFF;
        g.beginPath();
        g.moveTo(x + 2, y);
        g.lineTo(x + 26, y + 28);
        g.stroke();
    }
}

function line(text, x, y, size, color, weight = '400') {
    g.font = `${weight} ${size}px ${FONT}`;
    g.fillStyle = color;
    g.fillText(fit(String(text), W - x - PAD), x, y);
}

function wrap(text, size, top) {
    g.font = `700 ${size}px ${FONT}`;
    const lines = [''];
    for (const word of text.split(' ')) {
        const next = lines[lines.length - 1] ? lines[lines.length - 1] + ' ' + word : word;
        if (g.measureText(next).width > W - 2 * PAD && lines[lines.length - 1]) lines.push(word);
        else lines[lines.length - 1] = next;
    }
    lines.slice(0, 3).forEach((text, i) => line(text, PAD, top + i * (size + 8), size, FG, '700'));
}

function fit(text, width) {
    if (g.measureText(text).width <= width) return text;
    while (text && g.measureText(text + '…').width > width) text = text.slice(0, -1);
    return text + '…';
}
