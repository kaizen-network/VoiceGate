import * as audio from './audio.js';
import {strings} from './i18n.js';

const $ = (id) => document.getElementById(id);
const BACKOFF = [1000, 2000, 4000, 8000, 15000];
const GROUP_TIMEOUT = 6000;
const CODE_TTL = 5 * 60 * 1000;
const COMMAND = /^[a-z0-9_-]{1,32}$/;
const DARK_TEXT = '#15181c';
const hasMic = Boolean(navigator.mediaDevices && navigator.mediaDevices.getUserMedia);
const SYSTEM_FONT = 'system-ui, -apple-system, "Segoe UI", Roboto, "Noto Sans", sans-serif';
const isPhone = navigator.userAgentData ? navigator.userAgentData.mobile : /Android|iPhone|iPad|Mobile/i.test(navigator.userAgent);

// Storage can throw in private windows or with site data blocked; the page then simply forgets.
const store = {
    get(key) { try { return localStorage.getItem(key); } catch { return null; } },
    set(key, value) { try { localStorage.setItem(key, value); } catch { } },
    remove(key) { try { localStorage.removeItem(key); } catch { } },
};

const st = {
    lang: pickLang(),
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
    speakers: [],
    muted: false,
    deafened: false,
    groupError: null,
    command: 'voice',
    // Push to talk needs a held key or button, which a phone player in the game cannot reach.
    mode: !isPhone && store.get('voice.mode') === 'ptt' ? 'ptt' : 'vad',
    volume: storedFactor(store.get('voice.volume')),
    recent: [],
    micDeviceError: false,
};
let caps = {opus: true, pip: false};
let ws = null;
let started = false;
let failures = 0;
let retryTimer = null;
let audioOn = false;
let sentToken = false;
let groupTimer = null;
let openJoin = null;
const speakerNames = new Map();
const MAX_NAMES = 500;
const MAX_VOLUMES = 100;

function pickLang() {
    const saved = store.get('voice.lang');
    if (saved === 'id' || saved === 'en') return saved;
    return (navigator.language || '').toLowerCase().startsWith('id') ? 'id' : 'en';
}

function t(key, vars = {}) {
    const text = strings[st.lang][key] ?? strings.en[key] ?? key;
    return text.replace(/\{(\w+)\}/g, (m, name) => vars[name] ?? m);
}

// The audio engine reads and drives the page only through this object.
// nameOf(uuid) gives the player name for a heard sender uuid (hyphenated, any case), or null while the server has not named it.
// setRecent([{uuid, name}]) lists recently heard speakers for the volume sliders; volumeOf(uuid) is a speaker's saved volume (0 to 2).
// setMicError(on) says whether the chosen microphone failed to open.
const ui = {
    t,
    nameOf(uuid) {
        return speakerNames.get(String(uuid).toLowerCase()) ?? null;
    },
    get state() {
        return {screen: st.screen, code: st.code, expiresAt: st.expiresAt, name: st.name, server: st.server,
            group: st.group ? st.group.name : null, muted: st.muted, deafened: st.deafened, lang: st.lang, command: st.command};
    },
    setLevel(level) {
        $('mute').style.setProperty('--level', String(Math.max(0, Math.min(1, Number(level) || 0))));
    },
    setSpeakers(names) {
        st.speakers = Array.isArray(names) ? names.map(String) : [];
        renderSpeakers();
    },
    setMuted(on) { setMuted(on); },
    setRecent(list) {
        st.recent = Array.isArray(list) ? list : [];
        renderVolumes();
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
    sock.onopen = () => {
        if (ws !== sock) return;
        const token = store.get('voice.token');
        sentToken = Boolean(token);
        const hello = {t: 'hello', v: 1, lang: st.lang};
        if (token) hello.token = token;
        sock.send(JSON.stringify(hello));
    };
    sock.onmessage = (event) => {
        if (ws !== sock) return;
        if (typeof event.data !== 'string') {
            audio.onBinary(event.data);
            return;
        }
        let msg;
        try { msg = JSON.parse(event.data); } catch { return; }
        onMessage(msg);
    };
    sock.onclose = (event) => {
        if (ws !== sock) return;
        ws = null;
        stopAudio();
        if (event.code === 4002) {
            replaced();
            return;
        }
        if (!started) return;
        st.reconnecting = true;
        render();
        retryTimer = setTimeout(connect, BACKOFF[Math.min(failures++, BACKOFF.length - 1)]);
    };
}

function onMessage(msg) {
    switch (msg.t) {
        case 'code':
            // A stored token that the relay answered with a code is no longer valid.
            if (sentToken) store.remove('voice.token');
            sentToken = false;
            st.code = String(msg.code ?? '');
            // The relay's expiresAt is on the relay's clock and a phone clock can be minutes off, so count the TTL from now.
            st.expiresAt = Date.now() + CODE_TTL;
            healthy();
            show('code');
            break;
        case 'linked':
            if (typeof msg.token === 'string') store.set('voice.token', msg.token);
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
            st.deafened = msg.disabled === true;
            audio.setDeafened(st.deafened);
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
        audio.start(ws, ui);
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
    started = false;
    clearTimeout(retryTimer);
    stopAudio();
    audio.release();
    st.connecting = false;
    st.reconnecting = false;
    show('replaced');
}

function hangUp() {
    started = false;
    clearTimeout(retryTimer);
    const sock = ws;
    ws = null;
    if (sock) sock.close(1000);
    stopAudio();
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
    render();
    prepareAndConnect();
}

async function prepareAndConnect() {
    if (hasMic) {
        try {
            await audio.prepare();
        } catch (e) {
            // Listening still works without a microphone, so the page goes on and says why nobody hears the player.
            st.micBlocked = !e || e.name === 'NotAllowedError' || e.name === 'SecurityError';
            st.micDeviceError = !st.micBlocked;
        }
    }
    started = true;
    connect();
}

function setMuted(on) {
    st.muted = Boolean(on);
    audio.setMuted(st.muted);
    render();
}

function setDeafened(on) {
    st.deafened = on;
    send({t: 'deafen', on});
    audio.setDeafened(on);
    render();
}

function unlink() {
    send({t: 'unlink'});
    store.remove('voice.token');
    hangUp();
    audio.release();
    speakerNames.clear();
    Object.assign(st, {name: null, server: null, group: null, groups: [], speakers: [], code: null, groupError: null,
        connecting: false, reconnecting: false, micDeviceError: false});
    show('start');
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
    $('notice-pip').hidden = !(usable && isPhone && !caps.pip);
    $('notice-no-mic').hidden = !(usable && !hasMic);
    $('notice-mic').hidden = !(usable && st.micBlocked);
    $('notice-mic-device').hidden = !(usable && st.micDeviceError);
    $('notice-reconnect').hidden = !st.reconnecting;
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
    for (const button of document.querySelectorAll('.pip-open')) button.hidden = !caps.pip;
    // On a phone the window is what keeps the code in sight over the game, and the start tap may not have opened it.
    $('code-pip').classList.toggle('prominent', isPhone);
    $('code-pip-hint').hidden = !(isPhone && caps.pip);

    $('live-as').hidden = !st.name;
    $('live-as').textContent = st.name ? t('liveAs', {name: st.name}) : '';
    $('live-server').textContent = st.server ?? '';
    $('live-group').textContent = st.group ? st.group.name : t('liveNoGroup');
    $('mute').setAttribute('aria-pressed', String(st.muted));
    $('deafen').setAttribute('aria-pressed', String(st.deafened));
    $('talk-mode').hidden = isPhone;
    for (const radio of document.querySelectorAll('input[name="mode"]')) radio.checked = radio.value === st.mode;
    $('ptt').hidden = st.mode !== 'ptt';
    setText($('volume-out'), $('volume').value + '%');
    renderSpeakers();
    renderVolumes();
    renderGroups();
}

function renderCode() {
    const code = st.code ?? '';
    $('code-a').textContent = code.slice(0, 3);
    $('code-b').textContent = code.slice(3);
    // Spaced digits so screen readers read them one by one.
    $('code').setAttribute('aria-label', t('codeLabel', {digits: code.split('').join(' ')}));
    const left = Math.max(0, Math.min(CODE_TTL, st.expiresAt - Date.now()));
    const expired = left <= 0;
    const seconds = Math.ceil(left / 1000);
    $('countdown').textContent = expired ? t('codeExpired')
        : t('codeExpires', {time: Math.floor(seconds / 60) + ':' + String(seconds % 60).padStart(2, '0')});
    $('code').classList.toggle('expired', expired);
    $('drain').style.setProperty('--left', String(left / CODE_TTL));
    $('new-code').hidden = !expired;
}

function setText(el, text) {
    if (el.textContent !== text) el.textContent = text;
}

function renderSpeakers() {
    const list = $('speakers');
    list.replaceChildren(...st.speakers.map((name) => {
        const li = document.createElement('li');
        li.textContent = name;
        return li;
    }));
    $('speakers-none').hidden = st.speakers.length > 0;
}

// Rows are kept and only added or removed, so a slider being dragged is never rebuilt.
function renderVolumes() {
    const list = $('volume-list');
    const rows = new Map([...list.children].map((li) => [li.dataset.uuid, li]));
    const wanted = new Set(st.recent.map((r) => r.uuid));
    for (const [uuid, li] of rows) if (!wanted.has(uuid)) li.remove();
    for (const {uuid, name} of st.recent) {
        let li = rows.get(uuid);
        if (!li) {
            li = $('volume-row').content.firstElementChild.cloneNode(true);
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
        setText(li.querySelector('.volume-name'), name);
        const input = li.querySelector('input');
        const label = t('volumeLabel', {name});
        if (input.getAttribute('aria-label') !== label) input.setAttribute('aria-label', label);
        setText(li.querySelector('output'), input.value + '%');
    }
    $('volumes-none').hidden = st.recent.length > 0;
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

async function applyBrand() {
    let brand = {};
    try {
        const res = await fetch('/brand.json', {cache: 'no-cache'});
        if (res.ok) brand = await res.json();
    } catch {
        return;
    }
    const root = document.documentElement.style;
    if (typeof brand.name === 'string' && brand.name.trim()) {
        document.title = brand.name.trim();
        $('brand-name').textContent = brand.name.trim();
    }
    if (typeof brand.logoUrl === 'string' && brand.logoUrl.startsWith('https://')) {
        $('logo').src = brand.logoUrl;
        $('logo').hidden = false;
        $('mark').hidden = true;
    }
    if (typeof brand.homeUrl === 'string' && /^https?:\/\//.test(brand.homeUrl)) {
        // A new tab, so following the link does not end the call.
        $('brand').href = brand.homeUrl;
        $('brand').target = '_blank';
        $('brand').rel = 'noopener';
    }
    const accent = typeof brand.accent === 'string' ? hex(brand.accent) : null;
    if (accent) {
        root.setProperty('--accent', accent);
        root.setProperty('--on-accent', onAccent(accent));
    }
    if (typeof brand.command === 'string' && COMMAND.test(brand.command)) {
        st.command = brand.command;
        render();
    }
    font(brand.fontDisplay, '--font-display');
    font(brand.fontBody, '--font-body');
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

function font(family, variable) {
    if (typeof family !== 'string' || !/^[A-Za-z0-9 ]{1,60}$/.test(family.trim())) return;
    const name = family.trim();
    const url = (weights) => 'https://fonts.googleapis.com/css2?family=' + encodeURIComponent(name).replace(/%20/g, '+')
        + weights + '&display=swap';
    const link = document.createElement('link');
    link.rel = 'stylesheet';
    // Google answers an error when a family lacks one of the listed weights, so each failure asks for fewer.
    const tries = [':wght@400;700;800', ':wght@400;700', ''];
    link.href = url(tries.shift());
    link.onerror = () => {
        if (tries.length) link.href = url(tries.shift());
    };
    document.head.append(link);
    document.documentElement.style.setProperty(variable, `"${name}", ${SYSTEM_FONT}`);
}

/* Wiring */

$('start').addEventListener('click', begin);
$('new-code').addEventListener('click', () => send({t: 'newCode'}));
// The microphone was let go when another tab took over, so taking it back is a start tap like the first one.
$('take-over').addEventListener('click', begin);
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
$('lang').addEventListener('click', () => {
    st.lang = st.lang === 'id' ? 'en' : 'id';
    store.set('voice.lang', st.lang);
    render();
});
setInterval(() => { if (st.screen === 'code') renderCode(); }, 1000);

render();
applyBrand();
audio.supported().then((result) => {
    caps = result;
    if (!caps.opus || !isSecureContext) show('unsupported');
    else render();
});
