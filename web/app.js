import * as audio from './audio.js';

const $ = (id) => document.getElementById(id);
const BACKOFF = [1000, 2000, 4000, 8000, 15000];
const GROUP_TIMEOUT = 6000;
const CODE_TTL = 5 * 60 * 1000;
const COMMAND = /^[a-z0-9_-]{1,32}$/;
const DARK_TEXT = '#15181c';
const ENGLISH = {code: 'en', name: 'English'};
const hasMic = Boolean(navigator.mediaDevices && navigator.mediaDevices.getUserMedia);
const SYSTEM_FONT = 'system-ui, -apple-system, "Segoe UI", Roboto, "Noto Sans", sans-serif';
// Also true for tablets, which open pages as a desktop browser would and give themselves away only by being touched.
const isPhone = /Android|iPhone|iPad|Mobile/i.test(navigator.userAgent) || matchMedia('(hover: none) and (pointer: coarse)').matches;
// Two missed answers count as a dead connection, so it takes 8 to 12 seconds to notice.
const PING_EVERY = 4000;
const MAX_UNANSWERED = 2;
const UNLINK_TIMEOUT = 5000;

// Storage can throw in private windows or with site data blocked; the page then simply forgets.
const store = {
    get(key) { try { return localStorage.getItem(key); } catch { return null; } },
    set(key, value) { try { localStorage.setItem(key, value); } catch { } },
    remove(key) { try { localStorage.removeItem(key); } catch { } },
};

// Page texts by language, from /lang/<code>.json. English is always there and fills in whatever another language leaves out.
const strings = {en: {}};
let languages = [ENGLISH];

const st = {
    lang: 'en',
    screen: 'start',
    connecting: false,
    reconnecting: false,
    micBlocked: false,
    code: null,
    expiresAt: 0,
    name: null,
    server: null,
    group: null,
    groups: [],
    muted: false,
    deafened: false,
    groupError: null,
    command: 'voice',
    // Push to talk needs a held key or button, which a phone player in the game cannot reach.
    mode: !isPhone && store.get('voice.mode') === 'ptt' ? 'ptt' : 'vad',
    volume: storedFactor(store.get('voice.volume')),
    recent: [],
    micDeviceError: false,
    // The page forgot its link, but the relay did not say that it did too.
    unlinkUnsure: false,
};
// pip is null until the browser has answered.
let caps = {opus: true, pip: null};
let ws = null;
let started = false;
let failures = 0;
let retryTimer = null;
let audioOn = false;
// The token this page is linked with. Read from storage only on a tap: a tab left on its code screen must not pick up the token of the tab in use and take voice from it when it reconnects.
let token = null;
// What the player last chose here, or null to follow the game server. A new server or a reconnect starts out not deafened.
let deafenChoice = null;
// Whether the relay linked this page on the connection it has now. A code that comes after that means the player unlinked it in the game.
let linkedHere = false;
let unanswered = 0;
let codeAsked = false;
let groupTimer = null;
let openJoin = null;
const speakerNames = new Map();
const MAX_NAMES = 500;
const MAX_VOLUMES = 100;

/** The player's last choice, else the first of the browser's languages that the page has, else the owner's default. */
function pickLang(fallback) {
    const codes = languages.map((l) => l.code);
    const saved = store.get('voice.lang');
    if (codes.includes(saved)) return saved;
    for (const wanted of (navigator.languages ?? []).map((l) => l.toLowerCase())) {
        const base = wanted.split('-')[0];
        const found = codes.find((c) => c === wanted) ?? codes.find((c) => c === base) ?? codes.find((c) => c.startsWith(base + '-'));
        if (found) return found;
    }
    return codes.includes(fallback) ? fallback : 'en';
}

async function setLang(code) {
    strings[code] ??= await getJson(`/lang/${code}.json`) ?? undefined;
    // Another choice may have come in while this one loaded.
    if ($('lang').value && $('lang').value !== code) return;
    st.lang = strings[code] ? code : 'en';
    $('lang').value = st.lang;
    render();
}

async function getJson(url) {
    try {
        // Older browsers have no timeout for this and wait as long as the browser itself does.
        const res = await fetch(url, {cache: 'no-cache', signal: AbortSignal.timeout?.(8000)});
        return res.ok ? await res.json() : null;
    } catch {
        return null;
    }
}

function t(key, vars = {}) {
    const text = strings[st.lang]?.[key] ?? strings.en[key] ?? key;
    return text.replace(/\{(\w+)\}/g, (m, name) => vars[name] ?? m);
}

// The audio engine reads and drives the page only through this object.
// nameOf(uuid) gives the player name for a heard sender uuid (hyphenated, any case), or null while the server has not named it.
// setRecent([{uuid, name, talking}]) lists the players heard lately; volumeOf(uuid) is a player's saved volume (0 to 2).
// setMicError(on) says whether the chosen microphone failed to open.
const ui = {
    t,
    nameOf(uuid) {
        return speakerNames.get(String(uuid).toLowerCase()) ?? null;
    },
    get state() {
        return {screen: st.screen, code: st.code, expiresAt: st.expiresAt, name: st.name, server: st.server,
            group: st.group ? st.group.name : null, muted: st.muted, deafened: st.deafened, lang: st.lang, command: st.command,
            reconnecting: st.reconnecting, noMic: !hasMic || st.micBlocked || st.micDeviceError};
    },
    setLevel(level) {
        $('mute').style.setProperty('--level', String(Math.max(0, Math.min(1, Number(level) || 0))));
    },
    setMuted(on) { setMuted(on); },
    setRecent(list) {
        st.recent = Array.isArray(list) ? list : [];
        renderPlayers();
    },
    volumeOf,
    setMicError(on) {
        st.micDeviceError = Boolean(on);
        render();
    },
    micSelect: $('mic-device'),
    speakerSelect: $('speaker-device'),
};
window.voice = {state: st, ui};
// The floating window and the device lists are used before voice starts, so the engine gets the page early.
audio.init(ui);
audio.setMode(st.mode);
audio.setOutputVolume(st.volume);

/* Connection */

function send(msg) {
    if (ws && ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify(msg));
}

function connect() {
    clearTimeout(retryTimer);
    const sock = new WebSocket((location.protocol === 'https:' ? 'wss:' : 'ws:') + '//' + location.host + '/ws');
    sock.binaryType = 'arraybuffer';
    ws = sock;
    unanswered = 0;
    linkedHere = false;
    sock.onopen = () => {
        if (ws !== sock) return;
        const hello = {t: 'hello', v: 1, lang: st.lang};
        if (token) hello.token = token;
        sock.send(JSON.stringify(hello));
    };
    sock.onmessage = (event) => {
        if (ws !== sock) return;
        unanswered = 0;
        if (typeof event.data !== 'string') {
            audio.onBinary(event.data);
            return;
        }
        let msg;
        try { msg = JSON.parse(event.data); } catch { return; }
        onMessage(msg);
    };
    sock.onclose = (event) => lost(sock, event.code);
}

function lost(sock, code) {
    if (ws !== sock) return;
    ws = null;
    sock.close();
    stopAudio();
    if (code === 4002) {
        replaced();
        return;
    }
    if (code === 4004) {
        ended('outdated');
        return;
    }
    if (!started) return;
    st.reconnecting = true;
    render();
    retryTimer = setTimeout(connect, BACKOFF[Math.min(failures++, BACKOFF.length - 1)]);
}

// A phone that changes network can keep a dead connection for minutes without the browser saying so.
setInterval(() => {
    if (!ws) return;
    if (unanswered >= MAX_UNANSWERED) {
        lost(ws, 0);
        return;
    }
    unanswered++;
    send({t: 'ping'});
}, PING_EVERY);
addEventListener('online', () => {
    if (!st.reconnecting || ws) return;
    failures = 0;
    connect();
});

function onMessage(msg) {
    switch (msg.t) {
        case 'code':
            // No longer linked: the token was refused, or the player unlinked this page from the game.
            if (token && store.get('voice.token') === token) store.remove('voice.token');
            token = null;
            if (linkedHere) {
                // The microphone goes as well, and only a tap on Start opens it again.
                leave();
                break;
            }
            forget();
            st.code = String(msg.code ?? '');
            codeAsked = false;
            // The same screen with other digits: a screen reader would not notice.
            if (st.screen === 'code') announce(codeLabel());
            // The relay's expiresAt is on the relay's clock and a phone clock can be minutes off, so count the TTL from now.
            st.expiresAt = Date.now() + CODE_TTL;
            healthy();
            show('code');
            break;
        case 'linked':
            linkedHere = true;
            if (typeof msg.token === 'string') {
                token = msg.token;
                store.set('voice.token', token);
            }
            st.name = typeof msg.name === 'string' ? msg.name : null;
            st.code = null;
            healthy();
            render();
            break;
        case 'status':
            healthy();
            if (typeof msg.name === 'string') st.name = msg.name;
            onStatus(msg.state, typeof msg.server === 'string' ? msg.server : null);
            break;
        case 'vstate':
            st.group = msg.group && typeof msg.group.id === 'string' ? msg.group : null;
            st.groups = Array.isArray(msg.groups) ? msg.groups : [];
            if (deafenChoice === null) {
                st.deafened = msg.disabled === true;
                audio.setDeafened(st.deafened);
                // Deafened on the page this one took over from; from here on this page keeps it that way.
                if (st.deafened) deafenChoice = true;
            } else if (msg.disabled !== deafenChoice) {
                send({t: 'deafen', on: deafenChoice});
            }
            render();
            break;
        case 'groupResult':
            onGroupResult(msg);
            break;
        case 'pose':
            audio.onPose(msg);
            break;
        case 'names':
            if (msg.names && typeof msg.names === 'object') {
                for (const [uuid, name] of Object.entries(msg.names)) {
                    if (typeof name !== 'string') continue;
                    const key = uuid.toLowerCase();
                    // Deleted first so a renamed entry counts as newest; the oldest goes past the cap.
                    speakerNames.delete(key);
                    speakerNames.set(key, name);
                    if (speakerNames.size > MAX_NAMES) speakerNames.delete(speakerNames.keys().next().value);
                }
            }
            break;
    }
}

function healthy() {
    failures = 0;
    st.connecting = false;
    st.reconnecting = false;
}

function onStatus(state, server) {
    if (state === 'replaced') {
        replaced();
        return;
    }
    // Groups belong to one game server; the new one sends its own list.
    if (server !== st.server) {
        st.group = null;
        st.groups = [];
    }
    st.server = server;
    const screen = {waiting: 'waiting', ready: 'live', mod: 'mod'}[state];
    if (!screen) return;
    if (screen === 'live' && !audioOn) {
        audioOn = true;
        audio.start(ws);
    } else if (screen !== 'live') {
        stopAudio();
    }
    show(screen);
}

function stopAudio() {
    if (!audioOn) return;
    audioOn = false;
    audio.stop();
}

function replaced() {
    // The tab that took over may deafen or undeafen in the meantime.
    deafenChoice = null;
    ended('replaced');
}

/** Stops without trying again and shows why. */
function ended(screen) {
    started = false;
    clearTimeout(retryTimer);
    stopAudio();
    audio.release();
    st.connecting = false;
    st.reconnecting = false;
    show(screen);
}

/** Drops everything that belonged to the linked player. */
function forget() {
    stopAudio();
    speakerNames.clear();
    deafenChoice = null;
    st.deafened = false;
    audio.setDeafened(false);
    Object.assign(st, {name: null, server: null, group: null, groups: [], groupError: null});
}

function hangUp() {
    started = false;
    clearTimeout(retryTimer);
    const sock = ws;
    ws = null;
    if (sock) sock.close(1000);
    stopAudio();
}

/** Back to the start screen with nothing left running: no connection, no microphone, and nothing of the player. */
function leave() {
    hangUp();
    audio.release();
    // The floating window would have nothing left to show.
    if (document.pictureInPictureElement) document.exitPictureInPicture().catch(() => { });
    forget();
    Object.assign(st, {code: null, connecting: false, reconnecting: false, micDeviceError: false});
    show('start');
}

/* Actions */

// Read ahead of the tap, because the floating window must be requested inside the tap without awaiting anything first.
// Browsers that cannot report it count as not granted.
let micGranted = false;
try {
    navigator.permissions.query({name: 'microphone'}).then((status) => {
        micGranted = status.state === 'granted';
        status.onchange = () => { micGranted = status.state === 'granted'; };
    }, () => { });
} catch { }

// Called straight from a tap and before any await: picture in picture needs the tap's user activation, which the mic prompt can use up.
// Only when the mic will not ask: a prompt opened under the floating window can go unseen. Otherwise the mic asks first and the code screen offers the window.
function pipFromTap() {
    if (isPhone && caps.pip && micGranted) audio.openPip().catch(() => { });
}

function begin() {
    if (st.connecting) return;
    pipFromTap();
    st.connecting = true;
    st.micBlocked = false;
    st.unlinkUnsure = false;
    token = store.get('voice.token');
    render();
    prepareAndConnect();
}

async function openMic() {
    try {
        await audio.prepare();
        st.micBlocked = false;
    } catch (e) {
        // Listening still works without a microphone, so the page goes on and says why nobody hears the player.
        st.micBlocked = !e || e.name === 'NotAllowedError' || e.name === 'SecurityError';
        st.micDeviceError = !st.micBlocked;
    }
    render();
}

async function prepareAndConnect() {
    if (hasMic) await openMic();
    started = true;
    connect();
}

function setMuted(on) {
    st.muted = Boolean(on);
    audio.setMuted(st.muted);
    render();
}

function setDeafened(on) {
    deafenChoice = on;
    st.deafened = on;
    send({t: 'deafen', on});
    audio.setDeafened(on);
    render();
}

function unlink() {
    const sock = ws;
    const told = Boolean(sock) && sock.readyState === WebSocket.OPEN;
    if (told) {
        sock.send(JSON.stringify({t: 'unlink'}));
        // Kept open until the relay has answered, because it drops whatever is still waiting when a connection closes.
        ws = null;
    }
    store.remove('voice.token');
    token = null;
    leave();
    // The token is gone from this browser either way. Only the relay can refuse a copy of it, so without its answer the player is told how to make sure.
    const answered = (yes) => {
        // Not for a player who has tapped Start again meanwhile: the new link voids every older token anyway.
        if (started || st.connecting) return;
        st.unlinkUnsure = !yes;
        render();
    };
    if (!told) {
        answered(false);
        return;
    }
    const finish = (yes) => {
        clearTimeout(timer);
        sock.onmessage = null;
        sock.onclose = null;
        sock.close(1000);
        answered(yes);
    };
    const timer = setTimeout(finish, UNLINK_TIMEOUT, false);
    sock.onmessage = (event) => {
        if (typeof event.data !== 'string') return;
        try {
            if (JSON.parse(event.data).t === 'unlinked') finish(true);
        } catch { }
    };
    sock.onclose = () => finish(false);
}

function setMode(mode) {
    st.mode = mode === 'ptt' ? 'ptt' : 'vad';
    store.set('voice.mode', st.mode);
    holdToTalk(false);
    audio.setMode(st.mode);
    render();
}

function holdToTalk(on) {
    $('talk').setAttribute('aria-pressed', String(on));
    audio.setTalkHeld(on);
}

/** A factor from 0 to 2 out of a stored value ("factor" or "factor@time"), 1 when missing. */
function storedFactor(value) {
    const factor = parseFloat(value);
    return Number.isFinite(factor) ? Math.max(0, Math.min(2, factor)) : 1;
}

function volumeOf(uuid) {
    return storedFactor(store.get('voice.vol.' + String(uuid).toLowerCase()));
}

// Each entry carries when it was set, so past the cap the oldest go first.
function saveVolume(uuid, factor) {
    const key = 'voice.vol.' + uuid.toLowerCase();
    if (factor === 1) {
        store.remove(key);
        return;
    }
    store.set(key, factor + '@' + Date.now());
    try {
        const when = (k) => Number(String(localStorage.getItem(k)).split('@')[1]) || 0;
        const keys = Object.keys(localStorage).filter((k) => k.startsWith('voice.vol.')).sort((a, b) => when(a) - when(b));
        for (const k of keys.slice(0, Math.max(0, keys.length - MAX_VOLUMES))) localStorage.removeItem(k);
    } catch { }
}

function groupOp(msg) {
    st.groupError = null;
    send(Object.assign({t: 'group'}, msg));
    clearTimeout(groupTimer);
    // The game server stays silent when it cannot act for this player, so a missing answer counts as a failure.
    groupTimer = setTimeout(() => {
        st.groupError = 'unknown';
        renderGroups();
    }, GROUP_TIMEOUT);
    renderGroups();
}

function onGroupResult(msg) {
    clearTimeout(groupTimer);
    st.groupError = msg.ok === true ? null : (['permission', 'password', 'limited'].includes(msg.reason) ? msg.reason : 'unknown');
    if (msg.ok === true) {
        openJoin = null;
        $('group-create').reset();
        $('group-create').closest('details').open = false;
    }
    renderGroups();
}

/* Rendering */

function show(screen) {
    if (st.screen === screen) {
        render();
        return;
    }
    st.screen = screen;
    render();
    const section = $('screen-' + screen);
    const primary = section.querySelector('[data-focus]');
    // Focus follows the screen: its main control, else its heading (which screen readers then read out).
    if (primary && !primary.disabled) {
        primary.focus();
        announce(t(section.dataset.title));
    } else {
        section.querySelector('h1').focus();
    }
}

function announce(text) {
    const region = $('announce');
    region.textContent = '';
    // A short gap makes screen readers read the same text again.
    setTimeout(() => { region.textContent = text; }, 50);
}

function render() {
    document.documentElement.lang = st.lang;
    // Only real changes are written, so the notices inside role="status" are not read out again on every render.
    for (const el of document.querySelectorAll('[data-i18n]')) setText(el, t(el.dataset.i18n));
    for (const el of document.querySelectorAll('[data-i18n-aria]')) {
        const label = t(el.dataset.i18nAria);
        if (el.getAttribute('aria-label') !== label) el.setAttribute('aria-label', label);
    }
    for (const section of document.querySelectorAll('.screen')) section.hidden = section.id !== 'screen-' + st.screen;

    const usable = st.screen !== 'unsupported';
    $('notice-pip').hidden = !(usable && isPhone && caps.pip === false);
    $('notice-no-mic').hidden = !(usable && !hasMic);
    // Elsewhere the microphone is not in use, and the start button opens it by itself.
    const micWanted = ['code', 'waiting', 'live'].includes(st.screen);
    $('notice-mic').hidden = !(micWanted && st.micBlocked);
    $('notice-mic-device').hidden = !(micWanted && st.micDeviceError);
    $('notice-reconnect').hidden = !st.reconnecting;
    $('notice-unlink').hidden = !st.unlinkUnsure;
    setText($('notice-unlink'), t('noticeUnlink', {command: '/' + st.command}));
    $('mic-retry').hidden = !(micWanted && hasMic && (st.micBlocked || st.micDeviceError));
    setText($('unsupported-title'), t(isSecureContext ? 'unsupportedTitle' : 'insecureTitle'));
    setText($('unsupported-body'), t(isSecureContext ? 'unsupportedBody' : 'insecureBody'));

    $('start').disabled = st.connecting;
    setText($('start-label'), t(st.connecting ? 'startConnecting' : 'startButton'));
    $('take-over').disabled = st.connecting;

    const step = $('code-step2');
    const [before, after] = t('codeStep2').split('{command}');
    if (step.dataset.text !== before + st.command + after) {
        step.dataset.text = before + st.command + after;
        const kbd = document.createElement('kbd');
        kbd.textContent = '/' + st.command;
        const text = document.createElement('span');
        text.append(before, kbd, after ?? '');
        step.replaceChildren(text);
    }
    renderCode();
    // On a phone the window is what keeps the page alive behind the game, and it can be missing: the start tap may not have opened it, or the player closed it.
    const pipOpen = Boolean(document.pictureInPictureElement);
    const pipNeeded = Boolean(isPhone && caps.pip && !pipOpen);
    for (const button of document.querySelectorAll('.pip-open')) {
        button.hidden = !caps.pip || pipOpen;
        button.classList.toggle('prominent', pipNeeded);
    }
    for (const hint of document.querySelectorAll('.pip-hint')) hint.hidden = !pipNeeded;
    // On a phone it is the first step, since the code is out of sight once the game is in front; elsewhere it is an extra below the steps.
    $('code-pip-step').hidden = !(isPhone && caps.pip);
    $('code-pip-step').classList.toggle('done', !pipNeeded);
    $('code-pip-done').hidden = !pipOpen;
    if (isPhone) $('code-pip').hidden = true;

    $('live-as').hidden = !st.name;
    $('live-as').textContent = st.name ? t('liveAs', {name: st.name}) : '';
    $('live-server').textContent = st.server ?? '';
    setText($('live-title'), t(st.deafened ? 'liveDeafened' : st.muted ? 'liveMuted' : ui.state.noMic ? 'liveNoMic' : 'liveTitle'));
    setText($('mute-label'), t(st.muted ? 'muted' : 'mute'));
    setText($('deafen-label'), t(st.deafened ? 'deafened' : 'deafen'));
    $('mute').setAttribute('aria-pressed', String(st.muted));
    $('deafen').setAttribute('aria-pressed', String(st.deafened));
    $('talk-mode').hidden = isPhone;
    for (const radio of document.querySelectorAll('input[name="mode"]')) radio.checked = radio.value === st.mode;
    $('ptt').hidden = st.mode !== 'ptt';
    setText($('volume-out'), $('volume').value + '%');
    renderPlayers();
    renderGroups();
}

function renderCode() {
    const code = st.code ?? '';
    $('code-a').textContent = code.slice(0, 3);
    $('code-b').textContent = code.slice(3);
    $('code').setAttribute('aria-label', codeLabel());
    const left = Math.max(0, Math.min(CODE_TTL, st.expiresAt - Date.now()));
    const expired = left <= 0;
    const seconds = Math.ceil(left / 1000);
    $('countdown').textContent = expired ? t('codeExpired')
        : t('codeExpires', {time: Math.floor(seconds / 60) + ':' + String(seconds % 60).padStart(2, '0')});
    $('code').classList.toggle('expired', expired);
    $('drain').style.setProperty('--left', String(left / CODE_TTL));
    $('new-code').hidden = !expired;
    // Asked for by itself, because a player reading the code off the floating window cannot tap the button.
    if (expired && code && !codeAsked && ws) {
        codeAsked = true;
        send({t: 'newCode'});
    }
}

/** Spaced digits so screen readers read them one by one. */
function codeLabel() {
    return t('codeLabel', {digits: (st.code ?? '').split('').join(' ')});
}

function setText(el, text) {
    if (el.textContent !== text) el.textContent = text;
}

// Rows are kept and only added or removed, so a slider being dragged is never rebuilt.
function renderPlayers() {
    const list = $('players');
    const rows = new Map([...list.children].map((li) => [li.dataset.uuid, li]));
    const wanted = new Set(st.recent.map((r) => r.uuid));
    for (const [uuid, li] of rows) if (!wanted.has(uuid)) li.remove();
    for (const {uuid, name, talking} of st.recent) {
        let li = rows.get(uuid);
        if (!li) {
            li = $('player-row').content.firstElementChild.cloneNode(true);
            li.dataset.uuid = uuid;
            const input = li.querySelector('input');
            input.value = String(Math.round(volumeOf(uuid) * 100));
            input.addEventListener('input', () => {
                audio.setVolume(uuid, Number(input.value) / 100);
                setText(li.querySelector('output'), input.value + '%');
            });
            input.addEventListener('change', () => saveVolume(uuid, Number(input.value) / 100));
            list.append(li);
        }
        li.classList.toggle('talking', talking);
        setText(li.querySelector('.talking-text'), talking ? t('playerTalking') : '');
        setText(li.querySelector('.player-name'), name);
        const input = li.querySelector('input');
        const label = t('volumeLabel', {name});
        if (input.getAttribute('aria-label') !== label) input.setAttribute('aria-label', label);
        setText(li.querySelector('output'), input.value + '%');
    }
    $('players-none').hidden = st.recent.length > 0;
}

function renderGroups() {
    const current = st.group;
    $('group-current').hidden = !current;
    $('group-current-name').textContent = current ? current.name : '';
    const others = st.groups.filter((g) => !current || g.id !== current.id);
    const template = $('group-row');
    const focused = document.activeElement && document.activeElement.closest('.group');
    const focusedId = focused ? focused.dataset.id : null;
    const typing = document.activeElement && document.activeElement.matches('.join-form input');
    const typed = openJoin ? $('group-list').querySelector(`[data-id="${CSS.escape(openJoin)}"] .join-form:not([hidden]) input`) : null;
    const typedValue = typed ? typed.value : '';
    $('group-list').replaceChildren(...others.map((g) => {
        const li = template.content.firstElementChild.cloneNode(true);
        li.dataset.id = g.id;
        li.querySelector('.group-name').textContent = String(g.name ?? '');
        // An SVG element has no hidden property, only the attribute.
        li.querySelector('.lock').toggleAttribute('hidden', g.password !== true);
        li.querySelector('.locked-text').textContent = g.password === true ? t('groupLocked') : '';
        li.querySelector('.members').textContent = t('groupMembers', {n: Number(g.members) || 0});
        const join = li.querySelector('.join');
        join.textContent = t('groupJoin');
        const form = li.querySelector('.join-form');
        form.querySelector('.password-label').textContent = t('groupPassword');
        form.querySelector('button').textContent = t('groupJoin');
        if (g.password === true) {
            const open = openJoin === g.id;
            form.hidden = !open;
            join.setAttribute('aria-expanded', String(open));
            join.addEventListener('click', () => {
                openJoin = openJoin === g.id ? null : g.id;
                renderGroups();
                if (openJoin === g.id) $('group-list').querySelector(`[data-id="${CSS.escape(g.id)}"] input`).focus();
            });
            form.addEventListener('submit', (event) => {
                event.preventDefault();
                const input = form.querySelector('input');
                const password = input.value;
                input.value = '';
                groupOp({op: 'join', id: g.id, password});
            });
        } else {
            join.addEventListener('click', () => groupOp({op: 'join', id: g.id, password: ''}));
        }
        // Its password is known only to the mod.
        join.hidden = g.joinable === false;
        const note = li.querySelector('.group-note');
        note.hidden = !join.hidden;
        note.textContent = t('groupModOnly');
        return li;
    }));
    if (openJoin) {
        const input = $('group-list').querySelector(`[data-id="${CSS.escape(openJoin)}"] input`);
        if (input) input.value = typedValue;
    }
    if (focusedId) {
        const again = $('group-list').querySelector(`[data-id="${CSS.escape(focusedId)}"] ${typing ? 'input' : '.join'}`);
        if (again) again.focus();
    }
    $('groups-none').hidden = st.groups.length > 0;
    const error = st.groupError ? t('groupErr' + st.groupError[0].toUpperCase() + st.groupError.slice(1)) : '';
    if ($('group-error').textContent !== error) $('group-error').textContent = error;
}

/* Branding */

function applyBrand(brand) {
    const root = document.documentElement.style;
    if (typeof brand.name === 'string' && brand.name.trim()) {
        document.title = brand.name.trim();
        $('brand-name').textContent = brand.name.trim();
    }
    if (typeof brand.logoUrl === 'string' && /^(https:\/\/|\/custom\/)/.test(brand.logoUrl)) {
        $('logo').src = brand.logoUrl;
        $('logo').hidden = false;
        // An SVG element has no hidden property, only the attribute.
        $('mark').toggleAttribute('hidden', true);
    }
    if (typeof brand.homeUrl === 'string' && /^https?:\/\//.test(brand.homeUrl)) {
        // A new tab, so following the link does not end the call.
        $('brand').href = brand.homeUrl;
        $('brand').target = '_blank';
        $('brand').rel = 'noopener';
    }
    const accent = typeof brand.accent === 'string' ? hex(brand.accent) : null;
    if (accent) {
        // The page's own tab icon in the owner's colour; an icon file of theirs replaces it below.
        $('icon').href = 'data:image/svg+xml,' + encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 32 32">'
            + `<circle cx="16" cy="16" r="16" fill="${accent}"/><path d="${$('mark').querySelector('path').getAttribute('d')}" `
            + `stroke="${onAccent(accent)}" stroke-width="2.2" stroke-linecap="round"/></svg>`);
        root.setProperty('--accent', accent);
        root.setProperty('--on-accent', onAccent(accent));
    }
    if (typeof brand.command === 'string' && COMMAND.test(brand.command)) {
        st.command = brand.command;
    }
    if (typeof brand.iconUrl === 'string') $('icon').href = brand.iconUrl;
    if (brand.theme === 'light' || brand.theme === 'dark') {
        root.colorScheme = brand.theme;
        $('dark').media = brand.theme === 'dark' ? 'all' : 'not all';
    }
    if (Array.isArray(brand.languages) && brand.languages.length) languages = brand.languages;
    font(brand.fontDisplay, '--font-display');
    font(brand.fontBody, '--font-body');
    // Last, so the owner's rules win.
    if (typeof brand.cssUrl === 'string') stylesheet(brand.cssUrl);
}

function stylesheet(url) {
    const link = document.createElement('link');
    link.rel = 'stylesheet';
    link.href = url;
    document.head.append(link);
    return link;
}

/** The colour as #rrggbb, or null unless it is #rgb or #rrggbb. */
function hex(value) {
    const v = value.trim();
    if (/^#[0-9a-f]{6}$/i.test(v)) return v.toLowerCase();
    if (/^#[0-9a-f]{3}$/i.test(v)) return ('#' + v[1] + v[1] + v[2] + v[2] + v[3] + v[3]).toLowerCase();
    return null;
}

/** White or dark text, whichever has the higher WCAG contrast ratio on the colour. */
function onAccent(color) {
    const bg = luminance(color);
    const white = 1.05 / (bg + 0.05);
    const dark = (bg + 0.05) / (luminance(DARK_TEXT) + 0.05);
    return white >= dark ? '#ffffff' : DARK_TEXT;
}

function luminance(color) {
    const [r, g, b] = [1, 3, 5].map((i) => {
        const c = parseInt(color.slice(i, i + 2), 16) / 255;
        return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
    });
    return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

// Declared in theme.css and served with the page, so the browser does not have to contact Google for these.
const BUNDLED_FONTS = ['Inter', 'Plus Jakarta Sans'];

function font(family, variable) {
    if (typeof family !== 'string' || !/^[A-Za-z0-9 ]{1,60}$/.test(family.trim())) return;
    const name = family.trim();
    document.documentElement.style.setProperty(variable, `"${name}", ${SYSTEM_FONT}`);
    if (BUNDLED_FONTS.includes(name)) return;
    const url = (weights) => 'https://fonts.googleapis.com/css2?family=' + encodeURIComponent(name).replace(/%20/g, '+')
        + weights + '&display=swap';
    // Google answers an error when a family lacks one of the listed weights, so each failure asks for fewer.
    const tries = [':wght@400;700;800', ':wght@400;700', ''];
    const link = stylesheet(url(tries.shift()));
    link.onerror = () => {
        if (tries.length) link.href = url(tries.shift());
    };
}

/* Wiring */

$('start').addEventListener('click', begin);
$('new-code').addEventListener('click', () => send({t: 'newCode'}));
// The microphone was let go when another tab took over, so taking it back is a start tap like the first one.
$('take-over').addEventListener('click', begin);
$('reload').addEventListener('click', () => location.reload());
$('mic-retry').addEventListener('click', openMic);
for (const type of ['enterpictureinpicture', 'leavepictureinpicture']) document.addEventListener(type, render, true);
$('mute').addEventListener('click', () => setMuted(!st.muted));
$('deafen').addEventListener('click', () => setDeafened(!st.deafened));
for (const radio of document.querySelectorAll('input[name="mode"]')) radio.addEventListener('change', () => setMode(radio.value));
$('talk').addEventListener('pointerdown', (event) => {
    $('talk').setPointerCapture(event.pointerId);
    holdToTalk(true);
});
for (const type of ['pointerup', 'pointercancel', 'lostpointercapture', 'blur']) $('talk').addEventListener(type, () => holdToTalk(false));
$('talk').addEventListener('keydown', (event) => {
    if ((event.key === ' ' || event.key === 'Enter') && !event.repeat) {
        event.preventDefault();
        holdToTalk(true);
    }
});
$('talk').addEventListener('keyup', (event) => {
    if (event.key === ' ' || event.key === 'Enter') holdToTalk(false);
});
// A long press on a touch screen would open the context menu and end the hold.
$('talk').addEventListener('contextmenu', (event) => event.preventDefault());
$('volume').value = String(Math.round(st.volume * 100));
$('volume').addEventListener('input', () => {
    audio.setOutputVolume(Number($('volume').value) / 100);
    setText($('volume-out'), $('volume').value + '%');
});
$('volume').addEventListener('change', () => store.set('voice.volume', String(Number($('volume').value) / 100)));
for (const button of document.querySelectorAll('.pip-open')) button.addEventListener('click', () => { audio.openPip().catch(() => { }); });
$('unlink').addEventListener('click', unlink);
$('group-leave').addEventListener('click', () => groupOp({op: 'leave'}));
$('group-create').addEventListener('submit', (event) => {
    event.preventDefault();
    const name = $('create-name').value.trim();
    if (!name) return;
    const password = $('create-password').value;
    $('create-password').value = '';
    groupOp({op: 'create', name, password, type: $('create-type').value});
});
$('lang').addEventListener('change', () => {
    store.set('voice.lang', $('lang').value);
    setLang($('lang').value);
});
setInterval(() => { if (st.screen === 'code') renderCode(); }, 1000);

/** For what the page cannot start without: tried until it works, for example while the relay restarts. */
async function needJson(url) {
    for (;;) {
        const json = await getJson(url);
        if (json) return json;
        await new Promise((done) => { setTimeout(done, 2000); });
    }
}

async function boot() {
    const [texts, brand, support] = await Promise.all([needJson('/lang/en.json'), needJson('/brand.json'), audio.supported()]);
    strings.en = texts;
    caps = support;
    applyBrand(brand);
    $('lang').replaceChildren(...languages.map((l) => new Option(l.name, l.code)));
    $('lang').hidden = languages.length < 2;
    const lang = pickLang(brand.language);
    $('lang').value = lang;
    await setLang(lang);
    // Also when the player already chose another language, which is still loading.
    render();
    $('main').hidden = false;
    if (!caps.opus || !isSecureContext) show('unsupported');
}
boot();
