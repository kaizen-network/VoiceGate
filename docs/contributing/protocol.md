# Protocol

The relay has two WebSocket endpoints: `/ws` for pages and `/backend` for game servers. Control messages are JSON text with a `t` field, and audio is binary. Numbers in binary frames are big-endian, and a UUID is 16 bytes. The code is in `Protocol`, `HeardFrame`, and `MicFrame` (`core`), and `Hub` (`relay`).

Both sides send `v` in their `hello`. It is `Protocol.VERSION`, and the relay closes a connection that has another one. New messages and fields do not need a new version, because every side ignores what it does not know. Raise it only when an older plugin or page can no longer work.

## Game server and relay

| From the game server | Meaning |
| --- | --- |
| `hello` (`v`, `server`, `secret`) | First message. The relay answers `welcome`. |
| `roster` (`players`) | Everyone online, after each `welcome`. Each entry has `uuid`, `name`, and `state`. |
| `presence` (`uuid`, `name`, `state`) | A player's state changed: `ready`, `mod` (has the mod), or `gone` |
| `link` (`uuid`, `name`, `code`) | The player typed a code |
| `unlink` (`uuid`) | The player typed `/voice unlink` |
| `pose` (`uuid`, `x`, `y`, `z`, `yaw`, `pitch`) | Where the player's head is, passed on to the page |
| `names` (`uuid`, `names`) | Names for speakers the page has not heard before |
| `vstate` (`uuid`, `disabled`, `group`, `groups`) | Deafened or not, the player's group, and all groups |
| `groupResult` (`uuid`, `ok`, `reason`) | Answer to `group` |

| From the relay | Meaning |
| --- | --- |
| `linkResult` (`uuid`, `ok`, `reason`) | `reason` is `wrong`, `expired`, `limited`, or `unavailable` (the relay does not know the player on that server yet) |
| `unlinked` (`uuid`) | Answer to `unlink` |
| `enable`, `disable` (`uuid`) | Start or stop voice for this player |
| `deafen` (`uuid`, `on`), `group` (`uuid`, `op`, ...) | Passed on from the page. `op` is `join`, `leave`, or `create`. |

## Page and relay

| From the page | Meaning |
| --- | --- |
| `hello` (`v`, `lang`, `token`) | First message. `token` only if the browser was linked before. |
| `newCode` | The code expired |
| `unlink` | Forget this browser. The page keeps the connection open until the relay answers `unlinked`. |
| `deafen`, `group` | As above, without `uuid`: the relay fills in the linked player |
| `ping` | Is the connection still alive? The relay answers `pong`. |

| From the relay | Meaning |
| --- | --- |
| `code` (`code`, `expiresAt`) | Not linked: show this code. After `linked` on the same connection it means the player typed `/voice unlink`, and the page goes back to its start screen. |
| `linked` (`uuid`, `name`, `token`) | Linked to this player |
| `unlinked` | Answer to `unlink`: the token no longer works |
| `status` (`state`, `server`, `name`) | `waiting` (not online), `ready`, `mod`, or `replaced` |
| `pose`, `names`, `vstate`, `groupResult` | From the game server, without `uuid` |

## Audio

Opus, 48 kHz, mono, 20 ms per frame.

| Frame | Layout |
| --- | --- |
| Heard, game server to relay | `0x01`, recipient, channel, sender, kind (1 byte), flags (1), distance (f32), x, y, z (f64), sequence (i64), Opus |
| Heard, relay to page | The same without the recipient |
| Microphone, page to relay | `0x02`, flags (1), Opus |
| Microphone, relay to game server | `0x02`, player, flags (1), Opus |

- Kind is 0 for sound from an entity, 1 for sound at a place, and 2 for sound without a place.
- Flag 1 means whispering. Flag 2 on a microphone frame marks the end of speech, and that frame has no Opus.
- A heard frame without Opus ends that channel.

## Close codes

| Code | Meaning |
| --- | --- |
| 1001 | The relay is stopping |
| 1013 | The relay is full, or this address has too many connections |
| 4000 | A page did not start with a valid `hello` |
| 4001 | A game server did not start with a valid `hello`, or its secret is wrong |
| 4002 | A newer connection for the same page or server name took over |
| 4003 | The other side reads too slowly or sends too much |
| 4004 | Another protocol version |
