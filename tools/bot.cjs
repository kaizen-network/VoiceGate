// Test bots: offline-mode players that join and then take commands as JSON lines on stdin, printing what they see as JSON lines.
// node tools/bot.cjs --modules <node_modules dir> --port 25690 --names VgOne,VgTwo [--host 127.0.0.1] [--version 1.21.11] [--gap 300]
// stdin:  {"name": "VgOne", "cmd": "voice 123456"} | {"name": "VgOne", "quit": true} | {"name": "VgNew", "join": true} | {"exit": true}
// stdout: {"name": "VgOne", "type": "join" | "chat" | "position" | "respawn" | "kick" | "end" | "error", ...}
'use strict';
const path = require('node:path');
const readline = require('node:readline');

const args = {};
for (let i = 2; i < process.argv.length; i += 2) args[process.argv[i].replace(/^--/, '')] = process.argv[i + 1];
const mc = require(path.resolve(args.modules, 'minecraft-protocol'));
const version = args.version || '1.21.11';
const clients = new Map();

function emit(name, type, data) {
    process.stdout.write(JSON.stringify(Object.assign({name, type}, data)) + '\n');
}

function text(component) {
    if (component == null) return '';
    if (typeof component === 'string') {
        try { return text(JSON.parse(component)); } catch { return component; }
    }
    if (Array.isArray(component)) return component.map(text).join('');
    if (typeof component === 'object') {
        if (component.type && component.value !== undefined) return text(component.value); // NBT node
        let out = '';
        for (const [k, v] of Object.entries(component)) {
            if (k === 'text' || k === '' || k === 'translate' || k === 'extra' || k === 'with') out += text(v);
        }
        return out;
    }
    return String(component);
}

function join(name) {
    const client = mc.createClient({host: args.host || '127.0.0.1', port: Number(args.port), username: name, version, auth: 'offline',
        hideErrors: true});
    clients.set(name, client);
    client.on('login', (p) => emit(name, 'join', {entityId: p.entityId}));
    client.on('respawn', () => emit(name, 'respawn', {}));
    client.on('system_chat', (p) => { if (!p.isActionBar) emit(name, 'chat', {text: text(p.content)}); });
    client.on('position', (p) => {
        client.write('teleport_confirm', {teleportId: p.teleportId});
        emit(name, 'position', {x: p.x, y: p.y, z: p.z});
    });
    client.on('kick_disconnect', (p) => emit(name, 'kick', {text: text(p.reason)}));
    client.on('disconnect', (p) => emit(name, 'kick', {text: text(p.reason)}));
    client.on('error', (e) => emit(name, 'error', {text: String(e && e.message || e)}));
    client.on('end', (reason) => { emit(name, 'end', {text: String(reason || '')}); clients.delete(name); });
}

readline.createInterface({input: process.stdin}).on('line', (line) => {
    let step;
    try { step = JSON.parse(line); } catch { return; }
    if (step.exit) {
        for (const client of clients.values()) client.end('bot done');
        setTimeout(() => process.exit(0), 500);
        return;
    }
    if (step.join) return join(step.name);
    const client = clients.get(step.name);
    if (!client) return emit(step.name, 'error', {text: 'not connected'});
    if (step.cmd !== undefined) {
        client.write('chat_command', {command: step.cmd});
        emit(step.name, 'sent', {cmd: step.cmd});
    }
    if (step.quit) client.end('bot done');
});
// Started with a gap so many bots do not trip connection throttles.
const names = (args.names || '').split(',').filter(Boolean);
names.forEach((name, i) => setTimeout(() => join(name), i * Number(args.gap || 300)));
process.stdin.on('end', () => process.exit(0));
