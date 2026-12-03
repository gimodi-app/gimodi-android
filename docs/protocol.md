# Gimodi WebSocket Protocol Reference

Reference for implementing a native client (Android/Kotlin) against **gimodi-server 1.8.0**.
Derived from the server source (`src/ws/*.js`, `src/media/*.js`, `src/http/*.js`, `src/state.js`,
`src/permissions.js`) and cross-checked against how the desktop client (`gimodi-client` 1.13.2) uses it.

Scope: connection lifecycle, channels, text chat (incl. HTTP file upload), voice (mediasoup signaling),
administration, user info / icons. DMs, conversations, friends, presence and meet are out of scope.

All example values are placeholders (`gimodi.example.com`, `192.0.2.x`, made-up names and IDs).

---

## 0. Transport and conventions

### 0.1 Endpoints

| What | URL |
| --- | --- |
| WebSocket | `wss://<host>:<port>/` (default port **6833**; any path works, the desktop client uses the root) |
| HTTP base | `https://<host>:<port>` (same port, same TLS listener) |
| Health (no auth) | `GET /health` → `{"name": "...", "clients": 3, "channels": 5, "iconHash": "…" \| null}` |

- The server always speaks TLS. By default it generates a **self-signed certificate**
  (CN `Gimodi Server`). The desktop client disables certificate validation entirely; a native client
  should implement trust-on-first-use / certificate pinning instead.
- The desktop client turns a bare address `host:port` into `wss://host:port` and `https://host:port`.
- WebSocket `maxPayload` is **64 KiB** per inbound frame; larger frames close the socket (ws close code 1009).
- Max **5 concurrent connections per IP** (configurable `maxConnectionsPerIp`, 0 = unlimited). If exceeded the
  server sends `server:error {code:"TOO_MANY_CONNECTIONS"}` (no `id`) and closes the socket.

### 0.2 Envelope

Every frame in both directions is one JSON object:

```json
{ "type": "channel:join", "id": "17", "data": { "channelId": "lobby" } }
```

| Field | Type | Notes |
| --- | --- | --- |
| `type` | string | `namespace:action`. Missing/non-string → `server:error INVALID_TYPE` (no id). |
| `id` | string, optional | Request correlation id chosen by the client. Desktop uses incrementing integers as strings (`"1"`, `"2"`, …). |
| `data` | object | Payload. Server treats a missing `data` as `{}`. Server always sends `data` (possibly `{}`). |

Rules:

1. If a request carries an `id`, the server's direct reply carries **the same `id`**. The reply `type` is
   usually *different* from the request type (e.g. `voice:create-transport` → `voice:transport-created`).
   See the table in 0.4.
2. Errors are `{"type":"server:error","id":"<same id>","data":{"code":"…","message":"…"}}`.
3. Several requests produce **no direct reply at all** (fire-and-forget; the effect is visible only through
   broadcast events). Never block on a reply for these; the desktop client sends them without `id`.
4. Server-pushed events have no `id`. **Exception:** a few internally-triggered sends pass `id: null`
   explicitly, so the frame contains `"id": null` (e.g. the forced `channel:joined` sent to a user moved by
   `admin:move-user`). Treat `id == null` exactly like "no id".
5. Invalid JSON → `server:error {code:"INVALID_JSON"}` without id.
6. Any message other than `server:connect` / `meet:join` before a successful connect →
   `server:error {code:"NOT_CONNECTED", message:"Send server:connect first."}`.
7. Unknown type → `server:error {code:"UNKNOWN_TYPE", message:"Unknown message type: <type>"}`.
8. An exception inside a handler → `server:error {code:"INTERNAL_ERROR", message:<exception message>}`.
9. Desktop request timeout is 10 s; a native client should use a similar timeout.

Correlation in the desktop client: a frame whose `id` matches a pending request resolves/rejects that request
and is **not** additionally dispatched as an event. Frames without a matching id are dispatched as events.

### 0.3 Data conventions (important for Kotlin deserialization)

- All IDs (`clientId`, `userId`, `channelId`, message ids, role ids, …) are opaque strings. Most are UUIDv4,
  but the seed default channel has id `"lobby"` and the built-in roles are `"admin"`, `"user"`, `"guest"`.
- `clientId` is per connection (new on every connect). `userId` is the persistent identity (only present
  when the client connected with a `publicKey`), otherwise `null`.
- Timestamps are Unix epoch **milliseconds** (use `Long`).
- `rolePosition` is a number where **lower = higher rank** (admin = 0). For users without roles/identity the
  server internally uses `Infinity`, which `JSON.stringify` emits as **`null`**. Model it as `Int?`
  (`null` = lowest rank).
- Several payloads omit fields instead of sending `null` (JS `undefined` is dropped). Mark every field as
  optional/nullable and ignore unknown fields.
- Some admin responses return raw database rows with **snake_case** keys (bans, audit log, tokens, role
  members). This is called out per message.

### 0.4 Request → reply type map

"—" means no direct reply on success (errors are still returned with the request id when an id was sent).

| Request | Success reply type | Permission |
| --- | --- | --- |
| `server:connect` | `server:welcome` | — |
| `server:upgrade` | `server:upgrade-ok` | — (observe → full) |
| `server:ping` | — (ignored) | — |
| `channel:join` | `channel:joined` | (channel ACLs) |
| `channel:leave` | `channel:left` | — |
| `channel:list` | `channel:list` | — |
| `channel:create` | `channel:created` | see 2.5 |
| `channel:update` | — (events only) | `channel.update` |
| `channel:delete` | — (events only) | `channel.delete` |
| `chat:send` | — (`chat:receive` broadcast) | (write ACL) |
| `chat:history` | `chat:history-result` | (read ACL) |
| `chat:context` | `chat:context-result` | (read ACL) |
| `chat:search` | `chat:search-result` | (read ACL) |
| `chat:edit` | `chat:edit-ok` | identity, own message |
| `chat:delete` | `chat:delete-ok` | identity, own or `chat.delete_any` |
| `chat:remove-preview` | `chat:remove-preview-ok` | identity, own or `chat.delete_any` |
| `chat:react` / `chat:unreact` | — (`chat:reaction-update`) | identity |
| `chat:pin-message` / `chat:unpin-message` | — (`chat:message-pinned` / `-unpinned`) | `chat.pin` |
| `chat:typing` | — | — |
| `chat:subscribe` | `chat:subscribed` | (channel ACLs) |
| `chat:unsubscribe` | — | — |
| `chat:server-send` | — (`chat:server-receive` broadcast) | `chat.server` |
| `chat:server-history` | `chat:server-history-result` | — |
| `chat:server-delete` | `chat:server-delete-ok` | identity, own or `chat.server_delete` |
| `chat:command` | — (events) / `chat:uptime` | `chat.slash.*` |
| `file:list` | `file:list-result` | `file.browse` |
| `file:delete` | `file:delete-ok` | `file.delete` |
| `voice:get-rtp-capabilities` | `voice:rtp-capabilities` | in a channel |
| `voice:rtp-capabilities` | `voice:rtp-capabilities-ok` | — |
| `voice:create-transport` | `voice:transport-created` | in a channel |
| `voice:connect-transport` | `voice:transport-connected` | — |
| `voice:produce` | `voice:produced` | moderation |
| `voice:consumer-resume` | `voice:consumer-resumed` | — |
| `voice:mute-state` | — | — |
| `voice:request` | `voice:request-ok` | moderated channel |
| `voice:cancel-request` | `voice:cancel-request-ok` | moderated channel |
| `screen:start` / `screen:stop` | `screen:start-ok` / `screen:stop-ok` | moderation (start) |
| `webcam:start` / `webcam:stop` | `webcam:start-ok` / `webcam:stop-ok` | moderation (start) |
| `user:get-info` | `user:info` | — (`user.view_ip` adds `ip`) |
| `user:get-nicknames` | `user:nicknames` | — |
| `user:get-public-key` | `user:public-key` | — |
| `token:redeem` | `token:redeemed` | identity |
| `token:list` | `token:list-result` | `token.list` |
| `token:create` | `token:created` | `token.create` |
| `token:delete` | `token:deleted` | `token.delete` |
| `admin:kick` | `admin:kick-ok` | `user.kick` |
| `admin:ban` | `admin:ban-ok` | `user.ban` |
| `admin:ban-user` | `admin:ban-user-ok` | `user.ban` |
| `admin:move-user` | `admin:move-user-ok` | `user.move` |
| `admin:poke` | `admin:poke-ok` | `user.poke` |
| `admin:list-bans` | `admin:bans-list` | `ban.list` |
| `admin:remove-ban` | `admin:ban-removed` | `ban.remove` |
| `admin:audit-log` | `admin:audit-log-result` | `server.admin_menu` |
| `admin:list-users` | `admin:users-list` | `server.admin_menu` |
| `admin:get-analytics` | `admin:analytics` | `server.admin_menu` |
| `admin:delete-user` | `admin:delete-user-ok` | `user.ban` |
| `admin:bulk-delete-users` | `admin:bulk-delete-users-ok` | `user.ban` |
| `admin:add-nickname` | `admin:add-nickname-ok` | `user.ban` |
| `admin:delete-nickname` | `admin:delete-nickname-ok` | `user.ban` |
| `admin:grant-voice` | `admin:grant-voice-ok` | `voice.grant` |
| `admin:revoke-voice` | `admin:revoke-voice-ok` | `voice.revoke` |
| `admin:get-user-roles` | `admin:user-roles` | `user.assign_role` |
| `admin:get-user-roles-by-userid` | `admin:user-roles-by-userid` | `user.assign_role` |
| `admin:assign-role` | `admin:assign-role-ok` | `user.assign_role` |
| `admin:remove-role` | `admin:remove-role-ok` | `user.assign_role` |
| `admin:assign-role-by-userid` | `admin:assign-role-by-userid-ok` | `user.assign_role` |
| `admin:remove-role-by-userid` | `admin:remove-role-by-userid-ok` | `user.assign_role` |
| `role:list` | `role:list-result` | `role.manage` |
| `role:list-permissions` | `role:permissions-list` | `role.manage` |
| `role:create` | `role:created` | `role.manage` |
| `role:update` | `role:updated` | `role.manage` |
| `role:delete` | `role:deleted` | `role.manage` |
| `role:set-permissions` | `role:permissions-set` | `role.manage` |
| `role:get-members` | `role:members` | `role.manage` |
| `role:remove-member` | `role:member-removed` | `role.manage` |
| `role:reorder` | `role:reorder-ok` | `role.manage` |
| `server:get-settings` | `server:settings` | `server.manage_settings` |
| `server:set-settings` | `server:settings-saved` | `server.manage_settings` |

Note: the desktop client also sends `server:set-mode {mode:"active"|"background"}` when switching servers.
**The server does not implement it** and answers `server:error UNKNOWN_TYPE` (without id). Do not send it.

### 0.5 Shared object shapes

#### Channel object (`ChannelInfo`)

Produced by `state.getChannelList()` (used in `server:welcome`, `server:upgrade-ok`, `channel:list`).
`channel:created` / `channel:updated` use the same shape **minus `lastMessageAt`** (see 2.x for further gaps).

```json
{
  "id": "5a4b3c2d-4444-4444-8444-444444444444",
  "name": "Gaming",
  "parentId": "7c6b5a4d-6666-4666-8666-666666666666",
  "hasPassword": false,
  "maxUsers": 10,
  "description": "Voice + chat for game nights",
  "isDefault": false,
  "sortOrder": 2,
  "moderated": false,
  "type": "channel",
  "isTemporary": false,
  "allowedRoles": [],
  "writeRoles": ["9d8c7b6a-7777-4777-8777-777777777777"],
  "readRoles": [],
  "visibilityRoles": [],
  "userCount": 3,
  "lastMessageAt": 1764790000000
}
```

| Field | Type | Meaning |
| --- | --- | --- |
| `id` | string | Channel id. |
| `name` | string | Display name. |
| `parentId` | string? | Id of the parent **group** (`type:"group"`), or `null` for top level. Only one nesting level: groups must be top level, parents must be groups. |
| `hasPassword` | bool | Channel requires a password to join / read (the password itself is never sent). |
| `maxUsers` | int? | User limit, `null` = unlimited. |
| `description` | string | Free text, `""` if unset. |
| `isDefault` | bool | Default channel flag. |
| `sortOrder` | int | Order among siblings (ascending). Clients sort siblings by this. |
| `moderated` | bool | Voice moderation on: only granted users (or `channel.bypass_moderation`) may produce audio/video. |
| `type` | string | `"channel"` (joinable), `"group"` (folder, not joinable), `"placeholder"` (label/separator, not joinable, no password/maxUsers/description). |
| `isTemporary` | bool | Auto-deleted `tempChannelDeleteDelay` seconds after it becomes empty. |
| `allowedRoles` | string[] | Role ids allowed to **join**. Empty = everyone. Also enforced from the parent group. |
| `writeRoles` | string[] | Role ids allowed to **send chat**. Empty = everyone. |
| `readRoles` | string[] | Role ids allowed to **read chat**. Empty = everyone. |
| `visibilityRoles` | string[] | Role ids that can **see** the channel at all. Empty = everyone. Hidden channels are filtered out of lists for the client. |
| `userCount` | int | Number of clients currently in the channel (snapshot; not live-updated — derive from the client list). |
| `lastMessageAt` | long? | Timestamp of the newest chat message (only in welcome/list). |

ACL evaluation (server side): read/write/visibility checks are recursive — if the parent group denies, the
child denies. Clients without identity (`userId == null`) fail every non-empty role restriction unless they
hold the corresponding bypass permission. A client always "sees" the channel it is currently in.

#### Client object (`ClientInfo`)

Produced by `state.getClientList()` (observe-mode clients are excluded). Includes yourself.

```json
{
  "id": "b2c3d4e5-2222-4222-8222-222222222222",
  "userId": "9e8d7c6b-3333-4333-8333-333333333333",
  "nickname": "bob",
  "channelId": "lobby",
  "badge": "Admin",
  "roleColor": "#ffd700",
  "rolePosition": 0,
  "muted": false,
  "deafened": false,
  "fingerprint": "0a1b2c3d4e5f60718293a4b5c6d7e8f901234567"
}
```

| Field | Type | Meaning |
| --- | --- | --- |
| `id` | string | clientId (connection id). |
| `userId` | string? | Persistent identity, `null` for anonymous. |
| `nickname` | string | 1–32 chars, unique case-insensitively among connected full clients. |
| `channelId` | string? | Current channel, `null` = not in any channel ("lobby state"). |
| `badge` | string? | Badge text of the highest-ranked role that has a badge. |
| `roleColor` | string? | Hex color (`#rrggbb`) of the highest-ranked role that has a color. |
| `rolePosition` | int? | Best (lowest) role position; `null` = no role/identity. |
| `muted` | bool | Last reported mute state (see 4.6). |
| `deafened` | bool | Last reported deafen state. |
| `fingerprint` | string? | OpenPGP fingerprint (lowercase hex) or `null`. |

Meet guests (web invite links) also appear in the client list (with `channelId` already set).

---

## 1. Connection lifecycle

### 1.1 Sequence

1. Open `wss://host:port/`.
2. Within 20 s send `server:connect` with an `id`.
3. Receive `server:welcome` (same id) or `server:error`.
4. Start the heartbeat (1.4). Start listening for events.
5. You are now connected but **in no channel** (`channelId == null`). Join one with `channel:join`.

After `server:welcome` the server may immediately push pending DM / conversation / friend-request
messages (out of scope; ignore unknown types).

### 1.2 `server:connect`

Authenticate and enter the server.

Request:

```json
{
  "type": "server:connect",
  "id": "1",
  "data": {
    "nickname": "alice",
    "password": "server-secret",
    "clientVersion": "1.13.2",
    "publicKey": "-----BEGIN PGP PUBLIC KEY BLOCK-----\n...\n-----END PGP PUBLIC KEY BLOCK-----\n",
    "mode": "full"
  }
}
```

| Field | Type | Required | Notes |
| --- | --- | --- | --- |
| `nickname` | string | yes | Trimmed; 1–32 chars. |
| `password` | string | no | Server password; only checked if the server has one. Omit if none. |
| `clientVersion` | string | no | Free string, shown in `user:info`. |
| `publicKey` | string | no | ASCII-armored **OpenPGP public key**. If valid, its fingerprint maps to a persistent `userId` (created on first use). If unparseable it is silently ignored (you connect anonymously). |
| `mode` | string | no | `"full"` (default) or `"observe"`. |

Identity notes:
- There is **no challenge/signature**: the server trusts the presented public key. Possession of the
  private key is never verified.
- A first-time identity is automatically given the `user` role. Anonymous clients (no `publicKey`) have
  **no roles and therefore no permissions at all**, cannot edit/delete/react, and cannot redeem tokens.
- Nickname registration: the first nickname used by an identity is registered to it. A registered nickname
  can only be used by its owner identity.

Validation order and errors (all as `server:error` with the request id):

| Code | Message | Cause |
| --- | --- | --- |
| `INVALID_NICKNAME` | `Nickname is required.` / `Nickname too long (max 32).` | empty / >32 chars |
| `BANNED` | `You are banned from this server.` | IP ban (checked first), later also userId ban |
| `NICKNAME_TAKEN` | `Nickname is already in use.` | another full client uses it (case-insensitive) |
| `SERVER_FULL` | `Server is full.` | `maxClients` full clients reached |
| `NICKNAME_REGISTERED` | `This nickname is registered to an identity. …` | registered nickname, you connected without key |
| `NICKNAME_REGISTERED` | `This nickname is registered to another identity. …` | registered to a different key |
| `BAD_PASSWORD` | `Incorrect server password.` | wrong/missing server password and no `server.bypass_password` |

The socket stays open after an error; you may retry `server:connect` on the same socket.

### 1.3 `server:welcome`

Reply to `server:connect` in full mode.

```json
{
  "type": "server:welcome",
  "id": "1",
  "data": {
    "clientId": "a1b2c3d4-1111-4111-8111-111111111111",
    "userId": "8f7e6d5c-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
    "badge": null,
    "roleColor": null,
    "permissions": ["chat.server", "channel.create_temporary"],
    "serverName": "Example Gimodi",
    "serverVersion": "1.8.0",
    "iconHash": "3b5d…e9a1",
    "maxFileSize": 10737418240,
    "tempChannelDeleteDelay": 180,
    "supportedVersions": { "minVersion": "1.8", "maxVersion": "1.8" },
    "channels": [ /* ChannelInfo[] (visible to you only) */ ],
    "clients":  [ /* ClientInfo[] incl. yourself (channelId null) */ ],
    "hasAdmin": true,
    "voiceGrantedClients": ["b2c3d4e5-2222-4222-8222-222222222222"],
    "voiceRequestClients": [],
    "mode": "full"
  }
}
```

| Field | Type | Meaning |
| --- | --- | --- |
| `clientId` | string | Your connection id. Needed for HTTP uploads (`X-Client-Id`). |
| `userId` | string? | Your identity id, `null` if anonymous. |
| `badge` | string? | Your badge. |
| `roleColor` | string? | Your role color. |
| `permissions` | string[] | Your effective permission strings (union over all your roles). See 5.1. |
| `serverName` | string | Configured server name. |
| `serverVersion` | string | Server package version (e.g. `"1.8.0"`). |
| `iconHash` | string? | SHA-256 hex of the server icon, `null` if none (see 6.3). |
| `maxFileSize` | long | Max upload size in bytes (default 10 GiB). |
| `tempChannelDeleteDelay` | int | Seconds until an empty temporary channel is deleted (default 180). |
| `supportedVersions` | object | `{minVersion, maxVersion}` (major.minor strings). The desktop compares its own `major.minor` and only shows a warning. Note: currently `1.8`–`1.8` while the desktop client is 1.13, i.e. this field is effectively informational. |
| `channels` | ChannelInfo[] | All channels **visible to you** (visibility ACL applied). |
| `clients` | ClientInfo[] | All connected full clients, including you. |
| `hasAdmin` | bool | `false` if no user holds the `admin` role yet. The desktop then prompts to redeem an admin token (5.6). |
| `voiceGrantedClients` | string[] | clientIds with voice granted in **any** moderated channel (flat list across channels). |
| `voiceRequestClients` | string[] | clientIds with a pending voice request in any moderated channel. |
| `mode` | string | `"full"`. |

Observe mode (brief): `mode:"observe"` connects without taking a nickname slot or appearing in client lists.
The welcome then only contains `{clientId, userId, serverName, iconHash, mode:"observe", clients}`.
Observers receive `notify:mention {channelId, channelName, nickname, content (≤200 chars), timestamp}` when
a channel message contains `@u(<their userId>)`. `server:upgrade` (no data) switches to full mode and
replies `server:upgrade-ok` with the same fields as `server:welcome` (errors: `ALREADY_FULL`, `SERVER_FULL`,
`NICKNAME_TAKEN`).

### 1.4 Heartbeat

- Server → client: `{"type":"server:ping","data":{}}` every **10 s** to every connected client
  (only after `server:connect` succeeded).
- Server timeout: the server terminates the socket if it receives **no frame of any kind for 20 s**
  (timer starts at socket open, reset by every inbound frame).
- Client → server: send `{"type":"server:ping","data":{}}` every 10 s (desktop behavior). The server ignores
  it (no reply) — its only purpose is resetting the server timer.
- Client timeout (desktop): if nothing is received for 20 s, treat the connection as lost.
- Desktop reconnect: exponential backoff 1 s, 2 s, 4 s … capped at 30 s, only for "connection lost" and
  "server shutdown" (not after kick/ban). A reconnect is a fresh `server:connect` → new `clientId`; you must
  re-join channels and re-subscribe chats.

### 1.5 Presence events (server-wide)

`server:client-joined` — a client connected (sent to everyone else, incl. observers):

```json
{
  "type": "server:client-joined",
  "data": {
    "clientId": "b2c3d4e5-2222-4222-8222-222222222222",
    "userId": "9e8d7c6b-3333-4333-8333-333333333333",
    "nickname": "bob",
    "channelId": null,
    "badge": null,
    "roleColor": null,
    "rolePosition": 1,
    "fingerprint": "0a1b2c3d4e5f60718293a4b5c6d7e8f901234567"
  }
}
```

Missing compared to `ClientInfo`: `muted`/`deafened` (assume `false`). If an **observe-mode** client with an
identity connects, you get `{clientId, fingerprint, observe:true}` instead — ignore it (desktop does).
Meet guests produce this event with `channelId` already set.

`server:client-left` — a client disconnected: `{"clientId": "…"}`. Also emitted for observe clients with an
identity (unknown clientId → ignore). Before this, peers in the leaver's channel get `channel:user-left`.

`server:client-moved` — a client joined a channel via `channel:join`/`admin:move-user` (sent to all full
clients, **including the mover**):

```json
{ "type": "server:client-moved",
  "data": { "clientId": "b2c3…", "fromChannelId": "lobby", "toChannelId": "5a4b…" } }
```

`fromChannelId` is `null` if the client was in no channel. Not sent for `channel:leave`, disconnects, or
moves caused by channel deletion (see 2.10).

Server chat also receives system lines on connect/disconnect, see 3.13 (`type:"event"`).

### 1.6 Server-initiated disconnects

All three are followed by the server closing the socket.

| Event | Payload | Trigger |
| --- | --- | --- |
| `server:kicked` | `{"reason": "Kicked by admin."}` | `admin:kick`, or your identity was deleted (`"Your identity has been deleted by an administrator."`) |
| `server:banned` | `{"reason": "Banned by admin."}` | `admin:ban` / `admin:ban-user` |
| `server:shutdown` | `{"reason": "Server is shutting down."}` | SIGTERM/SIGINT |

Desktop: no auto-reconnect after kick/ban; auto-reconnect after shutdown.

### 1.7 Poke

`server:poked` — another user poked you (see 5.4):

```json
{ "type": "server:poked", "data": { "fromNickname": "bob", "message": "Dinner is ready" } }
```

`message` is `null` if none was given (max 200 chars).

### 1.8 Permission / role change events

`server:permissions-changed` — **your** permissions changed: `{"permissions": ["…", "…"]}` (full replacement).

`server:admin-changed` — badge/color/rank of some client changed (broadcast to all full clients). Field set
varies by trigger: always `clientId` + `badge`; sometimes `roleColor`; sometimes `rolePosition`:

```json
{ "type": "server:admin-changed",
  "data": { "clientId": "b2c3…", "badge": "Moderator", "roleColor": "#3fa7ff", "rolePosition": 1 } }
```

Treat absent `rolePosition` as "unchanged". The desktop treats absent `badge`/`roleColor` as `null`.

`role:color-changed` — a role's color changed: `{"roleColor": "#3fa7ff" | null, "userIds": ["…"]}` (all
identities holding the role; update their chat name colors).

`server:icon-changed` — `{"hash": "<sha256 hex>" | null}` (see 6.3).

---

## 2. Channels

### 2.1 `channel:join`

Join (= enter voice + chat of) a channel. Leaves your previous channel and tears down all your media.

```json
{ "type": "channel:join", "id": "5", "data": { "channelId": "5a4b…", "password": "letmein" } }
```

`password` is only needed when `hasPassword` is true and you lack `channel.bypass_password`.

Reply `channel:joined`:

```json
{
  "type": "channel:joined",
  "id": "5",
  "data": {
    "channelId": "5a4b…",
    "clients": [
      { "id": "a1b2…", "nickname": "alice" },
      { "id": "b2c3…", "nickname": "bob" }
    ],
    "moderated": true,
    "voiceGranted": ["b2c3…"],
    "voiceRequests": [],
    "readRestricted": true,
    "writeRestricted": true
  }
}
```

| Field | Type | Present |
| --- | --- | --- |
| `channelId` | string | always |
| `clients` | `{id, nickname}[]` | always, includes you |
| `moderated` | bool (`true`) | only if moderated |
| `voiceGranted` | string[] | only if moderated |
| `voiceRequests` | string[] | only if moderated |
| `readRestricted` | bool (`true`) | only if you may not read the channel chat |
| `writeRestricted` | bool (`true`) | only if you may not write in it |

Side effects, in this order:
1. Peers in the old channel get `screen:stopped {clientId}` if you were screen sharing, then
   `channel:user-left {channelId: old, clientId}`.
2. If the old channel is no longer visible to you → you get `channel:deleted {channelId: old}`.
3. If the new channel has visibility roles → you get `channel:created {channel}` for it first.
4. You get `channel:joined` (with your id).
5. Peers in the new channel get `channel:user-joined`.
6. Everyone gets `server:client-moved`.

Errors:

| Code | Cause |
| --- | --- |
| `UNKNOWN_CHANNEL` | no such channel |
| `CANNOT_JOIN_GROUP` | `type:"group"` |
| `CANNOT_JOIN_PLACEHOLDER` | `type:"placeholder"` |
| `BAD_PASSWORD` | wrong/missing channel password (desktop then prompts and retries) |
| `CHANNEL_FULL` | `maxUsers` reached and no `channel.bypass_user_limit` |
| `CHANNEL_HIDDEN` | visibility restricted (message deliberately says "Channel not found.") |
| `ROLE_RESTRICTED` | `allowedRoles` of channel or its parent group not matched and no `channel.bypass_role_restriction` |
| `ALREADY_IN_CHANNEL` | you are already in it |

Unsolicited `channel:joined` (no id or `id:null`) = **forced join**: you were moved by an admin
(`admin:move-user`), your channel was deleted (moved to the default channel), or you created a temporary
channel (auto-join). Treat it as "my channel is now X": tear down local voice, update state, then rebuild
voice (section 4). The forced variant from channel deletion carries only `{channelId, clients}`.

### 2.2 `channel:leave`

Leave the current channel (stop voice). Desktop sends it without id.

```json
{ "type": "channel:leave", "id": "6", "data": {} }
```

Reply `channel:left`: `{"channelId": "5a4b…"}`, or `{}` if you were in no channel.
Peers get `screen:stopped` (if sharing) and `channel:user-left`. If the channel is now invisible to you, you
also get `channel:deleted`. **No** `server:client-moved` is broadcast, so clients outside the channel are
not told you left it.

### 2.3 `channel:list`

```json
{ "type": "channel:list", "id": "7", "data": {} }
```

Reply `channel:list`: `{"channels": [ChannelInfo…]}` (visibility-filtered, includes `lastMessageAt` and
current `userCount`). Desktop calls this after re-attaching to a server view to refresh the tree.

### 2.4 Channel membership events

`channel:user-joined` (to members of that channel, excluding the joiner):

```json
{ "type": "channel:user-joined",
  "data": { "channelId": "5a4b…", "clientId": "b2c3…", "userId": "9e8d…", "nickname": "bob" } }
```

`channel:user-left` (to remaining members): `{"channelId": "5a4b…", "clientId": "b2c3…"}`.
Sent on leave, on switching channel, and on disconnect.

### 2.5 `channel:create`

```json
{
  "type": "channel:create",
  "id": "8",
  "data": {
    "name": "Raid Night",
    "type": "channel",
    "parentId": "7c6b…",
    "password": "letmein",
    "maxUsers": 8,
    "description": "Friday raid",
    "moderated": false,
    "temporary": true
  }
}
```

| Field | Type | Notes |
| --- | --- | --- |
| `name` | string | required, trimmed, non-empty |
| `type` | string | `"channel"` (default) \| `"group"` \| `"placeholder"` |
| `parentId` | string? | must be an existing **group**; groups themselves cannot have a parent |
| `password` | string? | not allowed for group/placeholder |
| `maxUsers` | int? | ignored for placeholders; falsy → unlimited |
| `description` | string? | ignored for placeholders |
| `moderated` | bool? | |
| `temporary` | bool? | not allowed for group/placeholder |

Role ACL lists cannot be set on create (use `channel:update`). `sortOrder` is set to the current number of
channels.

Permission: `channel.group_create` (groups), `channel.placeholder_create` (placeholders),
`channel.create_temporary` (temporary channels), `channel.create` (other channels).

Reply `channel:created` with `{"channel": ChannelInfo}` (without `lastMessageAt`; `userCount: 0`).
The same event is **also broadcast to everyone including the creator** (creator receives it twice: once
without id, once with id) — de-duplicate by channel id.
For a temporary channel the creator is auto-joined: an unsolicited `channel:joined` follows.

Errors: `INVALID_TYPE` (bad type, temporary group/placeholder), `FORBIDDEN`, `INVALID_NAME`,
`INVALID_PARENT` (group with parent, parent not a group), `INVALID_GROUP` (group with password),
`INVALID_PLACEHOLDER` (placeholder with password), `UNKNOWN_PARENT`.

### 2.6 `channel:update`

Partial update; only fields present are changed. **No reply on success** (desktop sends without id); errors
are returned with the id if one was sent.

```json
{
  "type": "channel:update",
  "data": {
    "channelId": "5a4b…",
    "name": "Raid Night (EU)",
    "password": "",
    "maxUsers": 0,
    "description": "Friday raid, EU time",
    "parentId": null,
    "sortOrder": 3,
    "moderated": true,
    "allowedRoles": [],
    "writeRoles": ["9d8c…"],
    "readRoles": [],
    "visibilityRoles": []
  }
}
```

| Field | Notes |
| --- | --- |
| `name` | any string (not validated) |
| `password` | `""`/`null` removes the password; ignored for placeholders |
| `maxUsers` | `0`/`null` removes the limit; ignored for placeholders |
| `description` | ignored for placeholders |
| `parentId` | `null` = top level; must be a group; no self/cycles; groups must stay top level |
| `sortOrder` | int; to reorder, the desktop sends one `channel:update` per affected sibling |
| `moderated` | turning it **on** immediately closes the mic producers of all members without grant/bypass (silently — no event to them besides `channel:updated`); turning it **off** clears all grants/requests |
| `allowedRoles` / `writeRoles` / `readRoles` / `visibilityRoles` | full replacement arrays of role ids |

Permission: `channel.update`.
Errors: `FORBIDDEN`, `UNKNOWN_CHANNEL`, `INVALID_PARENT`, `UNKNOWN_PARENT`, `CIRCULAR_PARENT`.

Effect: every client gets either `channel:updated {channel}` (if it can see the channel) or
`channel:deleted {channelId}` (if it can no longer see it). If a **group**'s ACLs changed, the same is
repeated for each child channel.

### 2.7 `channel:updated` event

```json
{ "type": "channel:updated", "data": { "channel": { /* ChannelInfo without lastMessageAt */ } } }
```

- Merge into your local channel by `channel.id`; if the id is unknown, **insert** it (a channel that just
  became visible arrives this way, not as `channel:created`).
- When `moderated` flips, re-evaluate your own mic (start it when unmoderated; stop it when moderated and you
  have neither grant nor `channel.bypass_moderation`). The desktop does this on every `channel:updated` of
  the current channel.
- When `moderated` is false, drop voice grant/request markers of that channel's members.
- Variant 1 (group deleted): children get `channel:updated` whose `channel` lacks `isTemporary` and
  `visibilityRoles`.
- Variant 2 (`server:set-settings` changed `defaultChannelId`): payload is
  **`{"channelId": "…", "updates": {"isDefault": true|false}}`** — no `channel` key. Handle both shapes.

### 2.8 `channel:delete`

```json
{ "type": "channel:delete", "data": { "channelId": "5a4b…" } }
```

Permission `channel.delete`. **No reply on success.** Errors: `FORBIDDEN`, `UNKNOWN_CHANNEL`,
`CANNOT_DELETE_DEFAULT` (`isDefault` channel).

Effect:
- Members of the channel are moved to the default channel and receive a forced `channel:joined
  {channelId, clients}` (no id). Their media is closed server-side.
- Deleting a **group**: its child channels are moved to the top level (`channel:updated`, parentId `null`).
  Deleting a non-group that somehow has children deletes those children too.
- All uploaded files and messages of the channel are deleted.
- Everyone gets `channel:deleted {channelId}`.

### 2.9 `channel:created` / `channel:deleted` events

`channel:created`: `{"channel": ChannelInfo}` (without `lastMessageAt`). Insert if unknown.

`channel:deleted`: `{"channelId": "…"}`. Remove locally. Also used to *hide* a channel that became
invisible to you. If it was your current chat-only subscription, unsubscribe.

### 2.10 Temporary channels

`isTemporary` channels are deleted `tempChannelDeleteDelay` seconds (welcome field) after the last client
leaves; a re-join cancels the timer. Deletion broadcasts `channel:deleted`.

### 2.11 Default channel

Determined by `config.defaultChannelId` if valid, else the first channel with `isDefault`, else the first
channel. Users start in no channel after connect; the desktop auto-joins the channel with `isDefault`
(non-group) when the user double-clicks the server, and re-joins the previous channel after a reconnect.

---

## 3. Text chat

Every channel has one chat. You receive a channel's chat events if you are **in** the channel (joined) or
**subscribed** to it (3.2). Messages are persisted only if `chat.persistMessages` is true (default); if false,
history/context/search return empty arrays.

### 3.1 Content format

`content` is a plain string, **max 4000 characters** (JS string length = UTF-16 code units, checked on the
raw string before trimming), must be
non-empty after trimming; the server stores and broadcasts the trimmed text. The desktop renders it as
Markdown (code blocks, inline code, links, …). Structured tokens inside the text:

| Token | Meaning |
| --- | --- |
| `@u(<id>)` | Mention. `<id>` is the target's `userId`, or its `clientId` for anonymous users. Render as `@nickname`. A message mentions you if it contains `@u(<your userId>)` or `@u(<your clientId>)`. |
| `#c(<channelId>)` | Channel reference, render as `#channelName`. |

File messages: `content` is a JSON **string** (see 3.14):

```json
"{\"type\":\"file\",\"fileId\":\"…\",\"filename\":\"photo.png\",\"size\":204800,\"mimeType\":\"image/png\",\"url\":\"/files/…/photo.png\"}"
```

Detect with: parse as JSON, object with `type == "file"`. `url` is normally relative — prefix the HTTP base.
(Very old messages may hold an absolute URL; use it unchanged if it does not start with `/`.)

### 3.2 `chat:subscribe` / `chat:unsubscribe`

Read/write a channel's chat **without joining** it (desktop "channel view" tabs).

```json
{ "type": "chat:subscribe", "id": "9", "data": { "channelId": "5a4b…", "password": "letmein" } }
```

Reply `chat:subscribed`: `{"channelId": "5a4b…", "readRestricted": true, "writeRestricted": true}` (the two
flags only when true).

- Access check (skipped if you are in that channel): `UNKNOWN_CHANNEL`, `BAD_PASSWORD`, `ROLE_RESTRICTED`
  (allowedRoles), `READ_RESTRICTED`.
- If the request has **no id** and access is denied, the server is completely silent. Unknown/missing
  `channelId` is always silent. Send it with an id.
- The password is not remembered: `chat:history`/`chat:context` for a subscribed (not joined) channel must
  include `password` again.
- Subscriptions are per connection and are lost on reconnect.

`chat:unsubscribe {channelId}` — no reply.

### 3.3 `chat:send`

```json
{
  "type": "chat:send",
  "data": {
    "channelId": "5a4b…",
    "content": "Hey @u(9e8d7c6b-3333-4333-8333-333333333333), see #c(lobby)",
    "replyTo": "6f5e4d3c-5555-4555-8555-555555555555"
  }
}
```

`replyTo` = id of the message being replied to, or `null`/absent.

**No direct reply.** The sender receives its own message as a normal `chat:receive` event (only if the sender
has read access). Desktop sends without id.

Errors: `EMPTY_MESSAGE`, `MESSAGE_TOO_LONG`, `NOT_IN_CHANNEL` (neither joined nor subscribed),
`WRITE_RESTRICTED` (channel's own `writeRoles`, bypass `channel.bypass_write_restriction`).
Unknown channel → silently dropped.

### 3.4 `chat:receive` event

Sent to channel members and subscribers that have read access.

```json
{
  "type": "chat:receive",
  "data": {
    "id": "7a6b5c4d-8888-4888-8888-888888888888",
    "channelId": "5a4b…",
    "clientId": "b2c3…",
    "userId": "9e8d…",
    "nickname": "bob",
    "badge": "Moderator",
    "roleColor": "#3fa7ff",
    "content": "Sounds good",
    "replyTo": "6f5e4d3c-5555-4555-8555-555555555555",
    "replyToNickname": "alice",
    "replyToContent": "Raid at 8?",
    "replyToUserId": "8f7e…",
    "timestamp": 1764790123456
  }
}
```

`replyTo`, `replyToNickname`, `replyToContent`, `replyToUserId` are `null` when not a reply (or the replied
message was not found). `replyToContent` is the full original content (may itself be a file JSON).

Variant from HTTP file upload: only `{id, channelId, clientId, userId, nickname, content, timestamp}` (no
badge/roleColor/reply fields), and it is sent only to **joined members** (not to subscribers).

### 3.5 `chat:history`

Paginated channel history, newest first.

```json
{ "type": "chat:history", "id": "10",
  "data": { "channelId": "5a4b…", "before": 1764790000000, "limit": 50, "password": "letmein" } }
```

| Field | Type | Notes |
| --- | --- | --- |
| `channelId` | string | required |
| `before` | long? | return messages with `timestamp < before`; omit for the newest page |
| `limit` | int? | default 50, max 200 |
| `password` | string? | needed for password channels you have not joined |

Reply `chat:history-result`:

```json
{
  "type": "chat:history-result",
  "id": "10",
  "data": {
    "channelId": "5a4b…",
    "messages": [
      {
        "id": "7a6b…",
        "channelId": "5a4b…",
        "clientId": "b2c3…",
        "userId": "9e8d…",
        "badge": "Moderator",
        "roleColor": "#3fa7ff",
        "content": "Sounds good",
        "replyTo": "6f5e…",
        "replyToNickname": "alice",
        "replyToUserId": "8f7e…",
        "replyToContent": "Raid at 8?",
        "timestamp": 1764790123456,
        "editedAt": 1764790200000,
        "linkPreviews": [ /* LinkPreview[] */ ],
        "reactions": [ { "emoji": "👍", "count": 2, "userIds": ["9e8d…", "8f7e…"], "currentUser": true } ]
      }
    ],
    "pinnedMessageIds": ["6f5e…"]
  }
}
```

- Ordered **newest → oldest**. Next page: `before = timestamp of the oldest message received`.
  (Strict `<`: messages sharing that exact millisecond can be skipped.) An empty or short page ends paging.
- **No `nickname` field** in history items. Resolve via `userId` (`user:get-nicknames`, 6.2) or the live
  client list (`clientId`); the desktop falls back to `"[Anonymous]"`.
- `replyTo*`, `editedAt`, `linkPreviews`, `reactions` are **omitted** when empty.
- `badge`/`roleColor` are the author's *current* values (for anonymous authors: badge stored at send time).
- `pinnedMessageIds`: all pinned message ids of the channel (newest pin first). Only present when
  persistence is on.

Errors: `UNKNOWN_CHANNEL`, `BAD_PASSWORD`, `ROLE_RESTRICTED`, `READ_RESTRICTED`.

### 3.6 `chat:context` (jump to message)

```json
{ "type": "chat:context", "id": "11", "data": { "channelId": "5a4b…", "timestamp": 1764790123456, "password": null } }
```

Reply `chat:context-result {channelId, messages}`: up to 25 messages `<= timestamp` plus up to 25
`> timestamp`, ordered **oldest → newest**. Same item shape as history but **without `reactions`**.
Same errors as history.

### 3.7 `chat:search`

```json
{ "type": "chat:search", "id": "12", "data": { "channelId": "5a4b…", "query": "raid", "limit": 50 } }
```

`query` ≥ 3 chars after trim (substring match on raw content). `limit` default 50, max 100. No password
parameter (password channels you have not joined are not searchable).
Reply `chat:search-result {channelId, query, messages}`; items: `{id, channelId, clientId, userId, badge,
roleColor, content, timestamp}`, newest first.
Errors: `UNKNOWN_CHANNEL`, `QUERY_TOO_SHORT`, `BAD_PASSWORD`, `ROLE_RESTRICTED`, `READ_RESTRICTED`.

### 3.8 `chat:edit`

```json
{ "type": "chat:edit", "id": "13", "data": { "messageId": "7a6b…", "newContent": "Sounds great" } }
```

Only the author (by `userId`) can edit; requires identity. Note: `chat.edit_any` exists as a permission but is
**not honored** by the server.
Reply `chat:edit-ok {messageId}`. Event to members + subscribers:

```json
{ "type": "chat:message-edited",
  "data": { "messageId": "7a6b…", "channelId": "5a4b…", "newContent": "Sounds great", "editedAt": 1764790200000 } }
```

Errors: `INVALID_MESSAGE`, `EMPTY_MESSAGE`, `MESSAGE_TOO_LONG`, `IDENTITY_REQUIRED`, `MESSAGE_NOT_FOUND`,
`FORBIDDEN`. Link previews are not re-fetched on edit.

### 3.9 `chat:delete`

```json
{ "type": "chat:delete", "id": "14", "data": { "messageId": "7a6b…" } }
```

Requires identity; own message or `chat.delete_any`. If the content is a file message, the file is deleted
too. Reply `chat:delete-ok {messageId}`. Events to members + subscribers:
`chat:deleted {messageId, channelId}` and, if it was pinned, `chat:message-unpinned {messageId, channelId}`.
Errors: `INVALID_MESSAGE`, `IDENTITY_REQUIRED`, `MESSAGE_NOT_FOUND`, `FORBIDDEN`.

### 3.10 Reactions

```json
{ "type": "chat:react",   "data": { "messageId": "7a6b…", "emoji": "👍" } }
{ "type": "chat:unreact", "data": { "messageId": "7a6b…", "emoji": "👍" } }
```

`emoji` non-empty string, ≤ 10 UTF-16 code units for react. Requires identity. No reply on success.
Errors: `INVALID_MESSAGE`, `INVALID_EMOJI`, `IDENTITY_REQUIRED`, `MESSAGE_NOT_FOUND`, `DUPLICATE_REACTION`
(react only). Unreacting a non-existent reaction succeeds silently.

Event (members + subscribers, computed **per recipient** because of `currentUser`) — full replacement of the
message's reaction list:

```json
{
  "type": "chat:reaction-update",
  "data": {
    "messageId": "7a6b…",
    "reactions": [
      { "emoji": "👍", "count": 2, "userIds": ["9e8d…", "8f7e…"], "currentUser": true },
      { "emoji": "🎉", "count": 1, "userIds": ["9e8d…"], "currentUser": false }
    ]
  }
}
```

Note: no `channelId` in this event — look the message up by id. Empty array = no reactions.

### 3.11 Pins

```json
{ "type": "chat:pin-message",   "data": { "messageId": "7a6b…" } }
{ "type": "chat:unpin-message", "data": { "messageId": "7a6b…" } }
```

Permission `chat.pin`. No reply on success. Errors: `INVALID_MESSAGE`, `FORBIDDEN`, `MESSAGE_NOT_FOUND`,
`PIN_FAILED`.
Events (members + subscribers):
`chat:message-pinned {messageId, channelId, pinnedByUserId}` and `chat:message-unpinned {messageId, channelId}`.
The list of pinned ids comes from `chat:history-result.pinnedMessageIds`; there is no separate "list pins"
request (fetch the message itself via history/context).

### 3.12 Typing indicator

```json
{ "type": "chat:typing", "data": { "channelId": "5a4b…" } }
```

Silently ignored unless you are in or subscribed to the channel. Forwarded to members + subscribers except
you:

```json
{ "type": "chat:typing", "data": { "clientId": "b2c3…", "nickname": "bob", "channelId": "5a4b…" } }
```

There is no "stopped typing" message. Desktop: sends at most once per 2 s while typing; shows the indicator
for 3 s after the last event per client.

### 3.13 Server chat (server-wide)

`chat:server-send {content}` — permission `chat.server`, same length rules. No reply. Broadcast to **all**
clients (including observers):

```json
{
  "type": "chat:server-receive",
  "data": {
    "id": "1c2d…", "userId": "9e8d…", "clientId": "b2c3…", "nickname": "bob",
    "badge": null, "roleColor": null, "content": "Server restart at 23:00", "timestamp": 1764790300000
  }
}
```

System events also arrive as `chat:server-receive` with a different shape:
`{"id": "…", "type": "event", "content": "→ bob joined the server", "timestamp": …}` (leave:
`"← bob left the server"`). Not sent to observers.

`chat:server-history {before?, limit?}` (default 50, max 200) → `chat:server-history-result {messages}`,
newest first; items `{id, type: "message"|"event", userId, clientId, badge, roleColor, content, timestamp}`
(no nickname).

`chat:server-delete {messageId}` — identity required; own or `chat.server_delete`.
Reply `chat:server-delete-ok {messageId}`; broadcast `chat:server-deleted {messageId}`.
Errors: `INVALID_MESSAGE`, `IDENTITY_REQUIRED`, `MESSAGE_NOT_FOUND`, `FORBIDDEN`.

### 3.14 Link previews

After a `chat:send`, the server fetches up to 3 public `http(s)` URLs from the content (ignoring code
blocks/inline code; 5 s timeout) and, if any preview resolves, sends to members + subscribers with read
access:

```json
{
  "type": "chat:link-preview",
  "data": {
    "messageId": "7a6b…",
    "channelId": "5a4b…",
    "previews": [
      { "url": "https://www.example.com/article", "title": "Example article",
        "description": "Short summary", "image": "https://www.example.com/og.png", "siteName": "Example" }
    ]
  }
}
```

`image` may be `null`. History returns the same list as `linkPreviews`.

`chat:remove-preview {messageId}` — identity, own message or `chat.delete_any`. Reply
`chat:remove-preview-ok {messageId}`; event `chat:preview-removed {messageId, channelId}`.

### 3.15 Other chat events

| Event | Payload | Cause |
| --- | --- | --- |
| `chat:cleared` | `{channelId}` | `/clear` (all messages of the channel deleted) |
| `chat:purged` | `{clientId: string?, userId: string?}` | `/purge <nick>`: delete all messages from that client/user in all channels (broadcast to all) |
| `chat:uptime` | `{uptimeMs, startedAt}` | reply to `/uptime` |

`chat:command` request: `{"name": "clear", "channelId": "…"}` (perm `chat.slash.clear`, must be in/subscribed),
`{"name": "purge", "nickname": "bob"}` (perm `chat.slash.purge`, leading `@` stripped),
`{"name": "uptime"}` (perm `chat.slash.uptime`, replies `chat:uptime` with the request id).
Errors: `INVALID_COMMAND`, `UNKNOWN_COMMAND`, `NOT_IN_CHANNEL`, `FORBIDDEN`, `USER_NOT_FOUND`.

### 3.16 File upload (HTTP)

`POST https://<host>:<port>/files` — raw file bytes as the request body (no multipart).

| Header | Value |
| --- | --- |
| `X-Channel-Id` | target channel id — you must currently be **joined** to it (subscription is not enough) |
| `X-Client-Id` | your `clientId` from the welcome |
| `X-Filename` | original file name (sent raw by the desktop; `/`, `\` and `..` are replaced with `_`). HTTP headers are Latin-1 — non-ASCII names are a known weak spot. |
| `Content-Type` | ignored; MIME type is derived from the extension |

Responses (`Content-Type: application/json`):

| Status | Body |
| --- | --- |
| 200 | `{"fileId":"…","filename":"photo.png","size":204800,"mimeType":"image/png","url":"https://gimodi.example.com:6833/files/<fileId>/photo.png"}` |
| 400 | `{"error":"Missing required headers: X-Channel-Id, X-Client-Id, X-Filename"}` |
| 403 | `{"error":"Client not found or not in channel"}` |
| 404 | `{"error":"Channel not found"}` |
| 413 | `{"error":"File exceeds max size of <n>MB"}` (connection aborted once the limit is crossed) |
| 500 | `{"error":"Upload failed"}` |

On success the server itself posts the chat message (you must **not** send a `chat:send`): members receive
`chat:receive` with file-JSON content. The `url` in the response is absolute (`files.publicUrl` or
`https://<Host header>`), while the `url` inside the message content is **relative**
(`/files/<fileId>/<url-encoded filename>`). Write restrictions are not checked for uploads.

Download: `GET /files/<fileId>/<filename>` — no authentication. Supports `Range: bytes=start-end`
(206/416), `Accept-Ranges: bytes`, `Content-Disposition: inline; filename="…"; filename*=UTF-8''…`,
`Cache-Control: public, max-age=31536000, immutable`. 404 JSON `{error}` if unknown.

MIME types by extension: png, jpg/jpeg, gif, webp, svg, bmp, mp4, webm, ogg, mp3, wav, pdf, zip, json, txt,
html, css, js; otherwise `application/octet-stream`. The desktop shows `image/*` inline, `video/*` and
`audio/*` with players, anything else as a file card.

File browser (admin): `file:list {channelId, before?, limit?}` (perm `file.browse`, max 200) →
`file:list-result {channelId, files: [{id, channelId, nickname, userId, filename, size, mimeType, createdAt,
url}]}`; `file:delete {fileId}` (perm `file.delete`) → `file:delete-ok {fileId}` plus `chat:deleted` for the
file's message. Errors: `FORBIDDEN`, `UNKNOWN_CHANNEL`, `INVALID_FILE`, `FILE_NOT_FOUND`.

---

## 4. Voice (mediasoup signaling)

The server is a mediasoup v3 SFU (3.32). One mediasoup Router per channel (created lazily, closed when the
channel is empty). Router codecs: **audio/opus 48000 Hz, 2 channels** and **video/VP8 90000 Hz**
(`x-google-start-bitrate: 1000`). Transports are WebRTC transports on a shared WebRtcServer (UDP preferred,
TCP fallback; one port per worker starting at 40000). No TURN server is provided.

On Android use a mediasoup client library (libmediasoupclient-based). All signaling payloads below are the
standard mediasoup JSON objects (`rtpCapabilities`, `rtpParameters`, `iceParameters`, `iceCandidates`,
`dtlsParameters`) and can be passed through as JSON strings.

Prerequisite: you must be **joined** to a channel (`channel:join` succeeded). Voice state is per channel;
any channel change destroys it server-side.

### 4.1 Sequence (as performed by the desktop client)

```
client                                         server
  | channel:join ------------------------------> |
  | <------------------------------ channel:joined (id)
  | voice:get-rtp-capabilities ----------------> |
  | <------------------ voice:rtp-capabilities (id)   (router caps)
  |  device.load(routerRtpCapabilities)              |
  | voice:rtp-capabilities {device caps} -------> |
  | <------------------ voice:rtp-capabilities-ok (id)
  | voice:create-transport {direction:"send"} --> |
  | <------------------ voice:transport-created (id)
  |  device.createSendTransport(...)                 |
  | voice:create-transport {direction:"recv"} --> |
  | <------------------ voice:transport-created (id)
  |  device.createRecvTransport(...)                 |
  | <------------------ voice:consume (event) x N    (one per existing producer in the channel)
  | <------------------ screen:started / webcam:started (event, per peer that has them)
  |  recvTransport.consume(...)  -> first consume fires recvTransport "connect":
  | voice:connect-transport {recv id, dtls} ----> |
  | <------------------ voice:transport-connected (id)
  | voice:consumer-resume {consumerId} ---------> |   (for each consumer)
  | <------------------ voice:consumer-resumed (id)
  |  sendTransport.produce(mic track) -> fires sendTransport "connect":
  | voice:connect-transport {send id, dtls} ----> |
  | <------------------ voice:transport-connected (id)
  |  ... then fires "produce":
  | voice:produce {kind:"audio", rtpParameters} -> |
  | <------------------ voice:produced {producerId} (id)
  |                      (server pushes voice:consume to every peer with a recv transport)
  | voice:mute-state {muted, deafened} ---------> |
```

Ordering requirements:
- Send `voice:rtp-capabilities` **before** creating the recv transport. The server only pushes existing
  producers (`consumeExistingProducers`) at recv-transport creation time and only if your RTP capabilities
  are known.
- `voice:consume` events can arrive right after the `voice:transport-created` reply for `recv`, before your
  code has finished creating the local recv transport — queue them until it exists.
- In moderated channels skip the mic unless you hold `channel.bypass_moderation` or are in the voice-granted
  set (otherwise `voice:produce` fails with `MODERATED`).

### 4.2 `voice:get-rtp-capabilities`

```json
{ "type": "voice:get-rtp-capabilities", "id": "20", "data": {} }
```

Reply `voice:rtp-capabilities {"rtpCapabilities": {codecs: [...], headerExtensions: [...]}}` (router caps).
Errors: `NOT_IN_CHANNEL` ("You must join a channel first."), `NO_ROUTER`.

### 4.3 `voice:rtp-capabilities`

```json
{ "type": "voice:rtp-capabilities", "id": "21", "data": { "rtpCapabilities": { /* device.rtpCapabilities */ } } }
```

Reply `voice:rtp-capabilities-ok {}`. Stored per connection (survives channel switches, but re-sending is
harmless).

### 4.4 `voice:create-transport`

```json
{ "type": "voice:create-transport", "id": "22", "data": { "direction": "send" } }
```

`direction`: `"send"` or `"recv"` (anything other than `"send"` is treated as recv). Creating a second one
of the same direction replaces the reference (the old one is not closed).

Reply **`voice:transport-created`**:

```json
{
  "type": "voice:transport-created",
  "id": "22",
  "data": {
    "direction": "send",
    "id": "d7c6b5a4-9999-4999-8999-999999999999",
    "iceParameters": { "usernameFragment": "abc123", "password": "xyz789", "iceLite": true },
    "iceCandidates": [
      { "foundation": "udpcandidate", "priority": 1076302079, "ip": "192.0.2.10", "address": "192.0.2.10",
        "protocol": "udp", "port": 40000, "type": "host" },
      { "foundation": "tcpcandidate", "priority": 1076276479, "ip": "192.0.2.10", "address": "192.0.2.10",
        "protocol": "tcp", "port": 40000, "type": "host", "tcpType": "passive" }
    ],
    "dtlsParameters": {
      "role": "auto",
      "fingerprints": [ { "algorithm": "sha-256", "value": "AB:CD:…" } ]
    }
  }
}
```

Note: `id` inside `data` is the **transport id** (do not confuse with the envelope `id`).
Error: `NO_ROUTER` (e.g. not in a channel).

### 4.5 `voice:connect-transport`

Sent from the transport's `connect` callback.

```json
{ "type": "voice:connect-transport", "id": "23",
  "data": { "transportId": "d7c6…", "dtlsParameters": { "role": "client", "fingerprints": [ … ] } } }
```

Reply `voice:transport-connected {"transportId": "d7c6…"}`. Error: `UNKNOWN_TRANSPORT`.

### 4.6 `voice:produce`

Sent from the send transport's `produce` callback.

```json
{
  "type": "voice:produce",
  "id": "24",
  "data": {
    "transportId": "d7c6…",
    "kind": "audio",
    "rtpParameters": { /* from the client library */ },
    "appData": {}
  }
}
```

Reply `voice:produced {"producerId": "e8d7…"}` → return it to the library callback as `{id: producerId}`.
Errors: `MODERATED` ("This channel is moderated. You need voice permission to speak / use your webcam /
share your screen."), `UNKNOWN_TRANSPORT`.

`appData` conventions (the server forwards these flags to consumers):

| Producer | kind | appData |
| --- | --- | --- |
| Microphone | `audio` | `{}` (no flags) |
| Webcam | `video` | `{"webcam": true}` |
| Screen video | `video` | `{"screen": true}` |
| Screen audio | `audio` | `{"screen": true, "screenAudio": true}` |

After producing a webcam/screen track also send `webcam:start` / `screen:start` (4.10).

### 4.7 `voice:consume` (server → client event)

Pushed (no id) for each producer you should consume: on recv-transport creation (existing producers) and
whenever a peer in your channel produces a new track (only if you already have a recv transport and RTP
capabilities). Consumers are created server-side **paused**.

```json
{
  "type": "voice:consume",
  "data": {
    "consumerId": "f9e8d7c6-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
    "producerId": "e8d7…",
    "kind": "audio",
    "rtpParameters": { /* consumer rtpParameters */ },
    "clientId": "b2c3…",
    "nickname": "bob",
    "screen": false,
    "screenAudio": false,
    "webcam": false
  }
}
```

Classify: `kind=="audio" && !screenAudio` → voice; `kind=="audio" && screenAudio` → screen-share audio;
`kind=="video" && webcam` → webcam; `kind=="video" && screen` → screen share.

Then `recvTransport.consume({id: consumerId, producerId, kind, rtpParameters})` and resume:

```json
{ "type": "voice:consumer-resume", "id": "25", "data": { "consumerId": "f9e8…" } }
```

Reply `voice:consumer-resumed {"consumerId": "f9e8…"}`. Error: `UNKNOWN_CONSUMER`.

### 4.8 Producer / consumer closure — there are no close events

The server sends **no** `producer-closed` / `consumer-closed` messages. When a producer closes, the
server-side consumers close too and media simply stops. Infer closures from:

| Event | Close locally |
| --- | --- |
| `channel:user-left {channelId, clientId}` | all consumers of `clientId` |
| `server:client-left {clientId}` | all consumers of `clientId` (desktop does it only here) |
| `screen:stopped {clientId}` | that client's consumers with `screen`/`screenAudio` |
| `webcam:stopped {clientId}` | that client's consumers with `webcam` |
| `channel:voice-revoked {clientId}` / channel becoming moderated | that client's mic consumer (server closed the producer) |
| You change/leave channel or get force-joined | everything (server already closed all your transports) |

A peer restarting its mic (e.g. toggling noise suppression) produces a fresh `voice:consume` for a new
producer; the old consumer just goes silent — de-duplicate by keeping one voice consumer per `clientId`
(replace on new).

### 4.9 Mute / deafen state and talking

Muting is client-side only: pause the local mic producer (the server producer is **not** paused — there is
no pause/resume signaling). Then report the state:

```json
{ "type": "voice:mute-state", "data": { "muted": true, "deafened": false } }
```

Desktop sends `muted = manualMute || deafened` after mic start and on every mute/deafen/PTT change. No reply.
Forwarded only to peers **in the same channel**:

```json
{ "type": "voice:mute-state-changed", "data": { "clientId": "b2c3…", "muted": true, "deafened": false } }
```

The server keeps `muted`/`deafened` per connection across channel switches. The only snapshot of it is the
`clients` list in `server:welcome` (`ClientInfo.muted/deafened`); `channel:joined.clients` and
`server:client-joined` do not carry it. Since updates only go to channel peers, mute states of users in other
channels (and of members already present when you join) may be stale.

Talking indicators are **purely client-side** (no server event): the desktop runs an audio level analyser on
each received voice track and on the local mic (50 ms tick, threshold ~15/255 average, 300 ms hang time).

### 4.10 Screen / webcam signaling (only what affects consumers)

`webcam:start {}` / `screen:start {}` after producing → peers get `webcam:started` / `screen:started`
`{clientId, userId, nickname}`; reply `webcam:start-ok {}` / `screen:start-ok {}` (error `MODERATED`).
`webcam:stop {}` / `screen:stop {}` close the corresponding producers server-side → peers get
`webcam:stopped {clientId}` / `screen:stopped {clientId}`; reply `*-stop-ok {}`.
If you are in no channel, start/stop are silently ignored (no reply).
Late joiners receive `screen:started` / `webcam:started` for peers who are already sharing, right after the
`voice:consume` events for that peer.

### 4.11 Moderated channels (voice request / grant / revoke)

State: per channel, a set of granted clientIds and a set of requesting clientIds (in memory; cleared when the
member leaves the channel, and entirely when moderation is turned off).

`voice:request` (no data) → reply `voice:request-ok {}`; broadcast to **all** clients:
`channel:voice-requested {channelId, clientId, nickname}`.

`voice:cancel-request` → reply `voice:cancel-request-ok {}`; broadcast
`channel:voice-request-cancelled {channelId, clientId}`.

Both fail with `NOT_MODERATED` if your current channel is not moderated.

`admin:grant-voice {clientId}` (perm `voice.grant`) → reply `admin:grant-voice-ok {clientId}`; broadcast
`channel:voice-granted {channelId, clientId}` (also removes the request).
`admin:revoke-voice {clientId}` (perm `voice.revoke`) → server closes the target's mic producer(s)
(audio without `screen` flag); reply `admin:revoke-voice-ok {clientId}`; broadcast
`channel:voice-revoked {channelId, clientId}`.
The moderator must be **in the same channel** as the target. Errors: `FORBIDDEN`, `NOT_MODERATED`,
`CLIENT_NOT_FOUND` ("Client not found in this channel.").

Client reaction (desktop): on `channel:voice-granted` for yourself → start the mic (produce);
on `channel:voice-revoked` for yourself → close the local mic producer.
Initial sets come from `channel:joined.voiceGranted/voiceRequests` and the welcome's flat lists.

### 4.12 Channel switch / leaving voice

- On `channel:join` to another channel, `channel:leave`, forced join, or disconnect, the server closes all
  your producers, consumers and both transports. There is no explicit "close transport" message.
- The desktop client first tears down locally (`voiceService.cleanup()`: close producers, consumers,
  transports, drop the Device), then sends `channel:join`/`channel:leave`, and after a successful join runs
  the full 4.1 sequence again (new transports, new Device load).
- Mute/deafen state is kept by the desktop across switches (mic producer is paused right after re-creation
  and `voice:mute-state` re-sent).

---

## 5. Administration

### 5.1 Permission strings (`src/permissions.js`)

| Permission | Used by |
| --- | --- |
| `channel.create` | `channel:create` (type channel, not temporary) |
| `channel.group_create` | `channel:create` with `type:"group"` |
| `channel.placeholder_create` | `channel:create` with `type:"placeholder"` |
| `channel.create_temporary` | `channel:create` with `temporary:true` |
| `channel.update` | `channel:update` |
| `channel.delete` | `channel:delete` |
| `channel.bypass_password` | join/read password-protected channels without password; also skips server-side checks in subscribe/history |
| `channel.bypass_moderation` | produce audio/video in moderated channels |
| `channel.bypass_role_restriction` | ignore `allowedRoles` (join, subscribe, history) |
| `channel.bypass_write_restriction` | ignore `writeRoles` |
| `channel.bypass_read_restriction` | ignore `readRoles` |
| `channel.bypass_visibility_restriction` | see channels with `visibilityRoles` |
| `channel.bypass_user_limit` | join full channels |
| `user.kick` | `admin:kick` |
| `user.ban` | `admin:ban`, `admin:ban-user`, `admin:delete-user`, `admin:bulk-delete-users`, `admin:add-nickname`, `admin:delete-nickname` |
| `user.move` | `admin:move-user` |
| `user.poke` | `admin:poke` |
| `user.view_ip` | adds `ip` to `user:info` (if you outrank the target) |
| `user.assign_role` | `admin:get-user-roles*`, `admin:assign-role*`, `admin:remove-role*` |
| `ban.list` | `admin:list-bans` |
| `ban.remove` | `admin:remove-ban` |
| `voice.grant` | `admin:grant-voice` |
| `voice.revoke` | `admin:revoke-voice` |
| `token.create` | `token:create` |
| `token.list` | `token:list` |
| `token.delete` | `token:delete` |
| `chat.server` | `chat:server-send` |
| `chat.delete_any` | `chat:delete`, `chat:remove-preview` on others' messages |
| `chat.edit_any` | (defined, **not enforced anywhere**) |
| `chat.server_delete` | `chat:server-delete` on others' messages |
| `chat.slash.clear` | `chat:command` `clear` |
| `chat.slash.purge` | `chat:command` `purge` |
| `chat.slash.uptime` | `chat:command` `uptime` |
| `chat.pin` | `chat:pin-message`, `chat:unpin-message` |
| `role.manage` | all `role:*` |
| `server.admin_menu` | `admin:audit-log`, `admin:list-users`, `admin:get-analytics`; desktop shows the admin menu |
| `server.manage_settings` | `server:get-settings`, `server:set-settings`, HTTP `POST/DELETE /icon` |
| `server.bypass_password` | connect without the server password |
| `file.browse` | `file:list` |
| `file.delete` | `file:delete` |
| `meet.create_invite` | `meet:*-invite` (out of scope) |

UI groups (from `role:list-permissions`): channel, channel_bypass, chat, voice, user, ban, token, file,
role, meet.

Built-in roles: `admin` (position 0, badge "Admin", always granted **all** permissions, permissions cannot be
changed), `user` (default role for new identities), `guest` (used for meet guests). `admin` and `user`
cannot be renamed; none of the three can be deleted.

Rank rule ("outranks"): actor's best role position must be strictly lower than the target's
(`null`/no-role = lowest). Position 0 (admin) outranks everyone, including other admins. Kick, ban, move,
poke, delete-user, nickname management and role changes on others require outranking (`FORBIDDEN`
"…equal or higher rank."). Assigning a role requires the role's position to be below your own.

### 5.2 `admin:kick`

```json
{ "type": "admin:kick", "id": "30", "data": { "clientId": "b2c3…", "reason": "Spam" } }
```

Reply `admin:kick-ok {clientId}`. Target gets `server:kicked {reason}` (default `"Kicked by admin."`) and is
disconnected. Errors: `FORBIDDEN`, `CLIENT_NOT_FOUND`.

### 5.3 `admin:ban` / `admin:ban-user`

```json
{ "type": "admin:ban", "id": "31", "data": { "clientId": "b2c3…", "reason": "Abuse", "duration": 86400 } }
```

Bans the **IP** of an online client. `duration` in **seconds**; `0`/absent = permanent. Reply
`admin:ban-ok {clientId}`; target gets `server:banned {reason}` and is disconnected.
Errors: `FORBIDDEN`, `CLIENT_NOT_FOUND`.

```json
{ "type": "admin:ban-user", "id": "32", "data": { "userId": "9e8d…", "reason": "Abuse", "duration": 0 } }
```

Bans an **identity** (online or offline) plus the IP of every online session of it. Reply
`admin:ban-user-ok {userId}`. Errors: `FORBIDDEN`, `INVALID_REQUEST`, `USER_NOT_FOUND`.

### 5.4 `admin:poke`

```json
{ "type": "admin:poke", "id": "33", "data": { "clientId": "b2c3…", "message": "Check the chat" } }
```

Reply `admin:poke-ok {clientId}`; target gets `server:poked {fromNickname, message}` (trimmed, ≤200, or
`null`). Errors: `FORBIDDEN`, `CLIENT_NOT_FOUND`, `INVALID_TARGET` (yourself).

### 5.5 `admin:move-user`

```json
{ "type": "admin:move-user", "id": "34", "data": { "clientId": "b2c3…", "channelId": "5a4b…" } }
```

Moves the target as if it joined itself (password and role/visibility checks bypassed, **user limit still
enforced**). Reply `admin:move-user-ok {clientId, channelId}` (also when the target is already there).
The target receives a forced `channel:joined` with `"id": null`; everyone sees the normal join events.
If the move fails on the target side (e.g. `CHANNEL_FULL`), the *target* receives a `server:error` with
`id:null`, while the admin still gets `admin:move-user-ok`.
Errors: `FORBIDDEN`, `CLIENT_NOT_FOUND`, `UNKNOWN_CHANNEL`.

### 5.6 Bans list / remove

`admin:list-bans {}` → `admin:bans-list`. Raw **snake_case** rows, newest first, plus `isExpired`:

```json
{
  "type": "admin:bans-list",
  "id": "35",
  "data": {
    "bans": [
      { "id": "0b1c…", "ip": "192.0.2.44", "user_id": null, "nickname": "troll42", "reason": "Abuse",
        "created_at": 1764700000000, "expires_at": 1764786400000, "isExpired": false },
      { "id": "1c2d…", "ip": null, "user_id": "9e8d…", "nickname": "bob", "reason": "Banned by admin.",
        "created_at": 1764600000000, "expires_at": null, "isExpired": false }
    ]
  }
}
```

`admin:remove-ban {banId}` → `admin:ban-removed {banId}` (no existence check).

### 5.7 `admin:audit-log`

`{"limit": 100}` (default 100, max 500) → `admin:audit-log-result {logs}`; raw snake_case rows, newest first:

```json
{ "id": "2d3e…", "action": "kick", "actor_user_id": "8f7e…", "actor_nickname": "alice",
  "target_user_id": "9e8d…", "target_nickname": "bob", "details": "Spam", "created_at": 1764790400000 }
```

`action` values: `kick`, `ban`, `ban_user`, `unban`, `delete_user`, `bulk_delete_users`, `add_nickname`,
`delete_nickname`, `assign_role`, `remove_role`, `role_create`, `role_delete`, `role_reorder`,
`token_create`, `token_delete`, `channel_create`, `channel_update`, `channel_delete`, `channel_auto_delete`.

### 5.8 `admin:list-users`

All known identities (online or not), sorted by name. Perm `server.admin_menu`.

```json
{
  "type": "admin:users-list",
  "id": "36",
  "data": {
    "users": [
      {
        "userId": "9e8d…",
        "name": "bob",
        "createdAt": 1760000000000,
        "roles": [ { "id": "user", "name": "User", "badge": null, "color": null, "position": 1 } ],
        "online": true,
        "clientId": "b2c3…",
        "channelId": "lobby",
        "lastSeenAt": 1764700000000,
        "registeredNicknames": ["bob", "bobby"],
        "nickname": "bob"
      }
    ]
  }
}
```

Related (perm `user.ban`): `admin:delete-user {userId}` → `admin:delete-user-ok {userId}` (online sessions get
`server:kicked`); `admin:bulk-delete-users {userIds: []}` → `admin:bulk-delete-users-ok {deleted: n}`
(silently skips unknown/outranked); `admin:add-nickname {userId, nickname}` → `admin:add-nickname-ok
{userId, nickname}` (errors `INVALID_REQUEST`, `NICKNAME_TAKEN`); `admin:delete-nickname {userId, nickname}` →
`admin:delete-nickname-ok {userId, nickname}` (errors `LAST_NICKNAME`, `NOT_FOUND`).
`admin:get-analytics {}` (perm `server.admin_menu`) → `admin:analytics {live: {...}, db: {...}}` (statistics
only).

### 5.9 Role assignment (`admin:*role*`)

| Request | Data | Reply |
| --- | --- | --- |
| `admin:get-user-roles` | `{clientId}` | `admin:user-roles {clientId, userId, roles: Role[], allRoles: Role[]}` (`userId:null, roles:[]` for anonymous) |
| `admin:get-user-roles-by-userid` | `{userId}` | `admin:user-roles-by-userid {userId, roles, allRoles}` |
| `admin:assign-role` | `{clientId, roleId}` | `admin:assign-role-ok {clientId, roleId}` |
| `admin:remove-role` | `{clientId, roleId}` | `admin:remove-role-ok {clientId, roleId}` |
| `admin:assign-role-by-userid` | `{userId, roleId}` | `admin:assign-role-by-userid-ok {userId, roleId}` |
| `admin:remove-role-by-userid` | `{userId, roleId}` | `admin:remove-role-by-userid-ok {userId, roleId}` |

`Role` (raw row): `{id, name, badge, color, position}`. **Assign replaces all roles** of the user with the
single given role (single-role model). Removing the last role re-adds `user`. The target receives
`server:permissions-changed`; everyone receives `server:admin-changed`.
Errors: `FORBIDDEN`, `CLIENT_NOT_FOUND`, `NO_IDENTITY`, `INVALID_REQUEST`, `USER_NOT_FOUND`.

### 5.10 `role:*` (perm `role.manage`)

| Request | Data | Reply |
| --- | --- | --- |
| `role:list` | `{}` | `role:list-result {roles: [{id, name, badge, color, position, permissions: string[]}]}` (sorted by position) |
| `role:list-permissions` | `{}` | `role:permissions-list {permissions: [{key, label}], groups: [{id, label, permissions: [{key, label}]}]}` |
| `role:create` | `{name, badge?, color?}` | `role:created {id, name, badge, color, position, permissions: []}` (appended at the lowest rank) |
| `role:update` | `{roleId, name?, badge?, color?}` | `role:updated {roleId, name, badge, color}` (echo of request values) |
| `role:delete` | `{roleId}` | `role:deleted {roleId}` |
| `role:set-permissions` | `{roleId, permissions: string[]}` | `role:permissions-set {roleId, permissions}` (full replacement) |
| `role:get-members` | `{roleId}` | `role:members {roleId, members: [{user_id, name, fingerprint}]}` (snake_case) |
| `role:remove-member` | `{userId, roleId}` | `role:member-removed {userId, roleId}` |
| `role:reorder` | `{order: [roleId…]}` | `role:reorder-ok {order}` — index = new position; `order[0]` must be `"admin"` |

`color`: `"#rrggbb"` string or `null`. Errors: `FORBIDDEN`, `INVALID_NAME`, `DUPLICATE_NAME`, `INVALID_ROLE`
(missing id, renaming/deleting built-ins, changing admin permissions), `UPDATE_FAILED`,
`INVALID_PERMISSIONS`, `INVALID_DATA`.
Side events: `server:admin-changed`, `server:permissions-changed`, `role:color-changed` (on color change).

### 5.11 Tokens

Tokens grant a role when redeemed (used to bootstrap the first admin; see `hasAdmin`).

`token:redeem {token}` (identity required, no permission) →

```json
{ "type": "token:redeemed", "id": "40",
  "data": { "role": "admin", "permissions": ["channel.create", "…"], "badge": "Admin" } }
```

Replaces all your roles with the token's role; broadcasts `server:admin-changed {clientId, badge}`. Note:
you do **not** get `server:permissions-changed` — take `permissions` from the reply.
Errors: `INVALID_TOKEN`, `IDENTITY_REQUIRED`, `TOKEN_REDEEMED`, `TOKEN_EXPIRED`, `INVALID_ROLE`.

`token:create {role?, expiresIn?}` (perm `token.create`) — `role` defaults to `"admin"`, `expiresIn` in
**milliseconds** (default 24 h) → `token:created {token, role, expiresAt}`. Error `INVALID_ROLE`.

`token:list {}` (perm `token.list`) → `token:list-result {tokens: [{token, role, created_at, redeemed_at,
expires_at}]}` (snake_case; only unredeemed, unexpired).

`token:delete {token}` (perm `token.delete`) → `token:deleted {token}`. Error `INVALID_TOKEN`.

### 5.12 Server settings

`server:get-settings {}` → `server:settings`:

```json
{
  "type": "server:settings",
  "id": "41",
  "data": {
    "settings": {
      "name": "Example Gimodi",
      "port": 6833,
      "password": null,
      "maxClients": 100,
      "maxConnectionsPerIp": 5,
      "media": { "listenIp": "0.0.0.0", "announcedIp": "192.0.2.10", "rtcPort": 40000, "workers": 0, "logLevel": "warn" },
      "chat": { "persistMessages": true, "tempChannelDeleteDelay": 180 },
      "files": { "maxFileSize": 10737418240, "storagePath": "./data/uploads", "publicUrl": null },
      "defaultChannelId": null,
      "generateAdminToken": false,
      "ssl": {},
      "icon": { "hash": null, "filename": null },
      "metrics": { "enabled": false },
      "webPath": null,
      "meetPath": null,
      "meetUrl": null
    },
    "envLockedKeys": ["port", "media.announcedIp"]
  }
}
```

- Hidden keys (`ssl.certPath`, `ssl.keyPath`, `metrics.allowedNetwork`) are stripped. The server
  **password is returned in plain text**.
- `envLockedKeys`: dot-paths set via environment variables (UI should show them read-only).

`server:set-settings {settings: {...partial nested object...}}` → `server:settings-saved {}`.
Nested objects are flattened and each leaf is persisted. Many settings (port, media.*, ssl) only take effect
after a restart. Env-locked keys are **not** rejected server-side. Changing `defaultChannelId` emits
`channel:updated` in the `{channelId, updates:{isDefault}}` shape (2.7). Changing `name` does not notify
connected clients. Errors: `FORBIDDEN`, `INVALID`.

---

## 6. User info and icons

### 6.1 `user:get-info`

```json
{ "type": "user:get-info", "id": "50", "data": { "clientId": "b2c3…" } }
```

```json
{
  "type": "user:info",
  "id": "50",
  "data": {
    "nickname": "bob",
    "userId": "9e8d…",
    "clientVersion": "1.13.2",
    "connectedAt": 1764789000000,
    "ip": "192.0.2.44"
  }
}
```

`ip` only if you hold `user.view_ip` and outrank the target (or are position 0). `clientVersion` may be
`null`. Error: `CLIENT_NOT_FOUND`.

### 6.2 `user:get-nicknames`

Resolve user ids to display names (used for history authors and mentions).

```json
{ "type": "user:get-nicknames", "id": "51", "data": { "userIds": ["9e8d…", "8f7e…", "0000…"] } }
```

```json
{ "type": "user:nicknames", "id": "51", "data": { "nicknames": { "9e8d…": "bob", "8f7e…": "alice" } } }
```

Online users map to their current nickname, offline ones to the identity's first name; unknown ids are
**omitted**. Error: `INVALID_REQUEST` (not an array). Cache results; the desktop seeds the cache from the
client list and every `chat:receive`.

`user:get-public-key {clientId}` → `user:public-key {clientId, userId, publicKey}` (`publicKey:null`, no
`userId`, for anonymous clients).

### 6.3 Server icon

- `iconHash` (welcome, `/health`) and `server:icon-changed {hash}` carry the SHA-256 hex of the icon bytes;
  `null` = no icon (show a default).
- Fetch: `GET https://<host>:<port>/icon` — no auth. 200 with the image (`Content-Type` from the extension:
  png/jpg/gif/webp/svg), `ETag: "<hash>"`, `Cache-Control: public, max-age=31536000, immutable`;
  `304` if `If-None-Match` matches; `404 {"error":"No icon set"}` otherwise. Cache by `(server, hash)` — the
  URL is constant, so key the cache on the hash.
- Upload (perm `server.manage_settings`): `POST /icon` with headers `X-Client-Id: <clientId>` and
  `Content-Type: image/png|jpeg|gif|webp|svg+xml`, raw bytes as body → `200 {"hash": "…"}`, broadcasts
  `server:icon-changed`. `403 {"error":"Forbidden"}`, `400 {"error":"Empty body"}`.
- Delete: `DELETE /icon` with `X-Client-Id` → `200 {"hash": null}`, broadcasts `server:icon-changed {hash:null}`.

---

## Appendix A — Error code index

| Code | Where |
| --- | --- |
| `INVALID_JSON`, `INVALID_TYPE`, `NOT_CONNECTED`, `UNKNOWN_TYPE`, `INTERNAL_ERROR`, `TOO_MANY_CONNECTIONS` | envelope / router |
| `INVALID_NICKNAME`, `BANNED`, `NICKNAME_TAKEN`, `SERVER_FULL`, `NICKNAME_REGISTERED`, `BAD_PASSWORD` | `server:connect` |
| `ALREADY_FULL` | `server:upgrade` |
| `UNKNOWN_CHANNEL`, `CANNOT_JOIN_GROUP`, `CANNOT_JOIN_PLACEHOLDER`, `BAD_PASSWORD`, `CHANNEL_FULL`, `CHANNEL_HIDDEN`, `ROLE_RESTRICTED`, `ALREADY_IN_CHANNEL` | `channel:join` |
| `INVALID_TYPE`, `INVALID_NAME`, `INVALID_PARENT`, `INVALID_GROUP`, `INVALID_PLACEHOLDER`, `UNKNOWN_PARENT`, `CIRCULAR_PARENT`, `CANNOT_DELETE_DEFAULT` | channel management |
| `EMPTY_MESSAGE`, `MESSAGE_TOO_LONG`, `NOT_IN_CHANNEL`, `WRITE_RESTRICTED`, `READ_RESTRICTED`, `INVALID_MESSAGE`, `IDENTITY_REQUIRED`, `MESSAGE_NOT_FOUND`, `INVALID_EMOJI`, `DUPLICATE_REACTION`, `PIN_FAILED`, `QUERY_TOO_SHORT`, `INVALID_COMMAND`, `UNKNOWN_COMMAND`, `USER_NOT_FOUND` | chat |
| `INVALID_FILE`, `FILE_NOT_FOUND` | files |
| `NOT_IN_CHANNEL`, `NO_ROUTER`, `UNKNOWN_TRANSPORT`, `UNKNOWN_CONSUMER`, `MODERATED`, `NOT_MODERATED`, `CLIENT_NOT_FOUND` | voice |
| `FORBIDDEN`, `CLIENT_NOT_FOUND`, `INVALID_TARGET`, `INVALID_REQUEST`, `USER_NOT_FOUND`, `NO_IDENTITY`, `LAST_NICKNAME`, `NOT_FOUND`, `NICKNAME_TAKEN`, `INVALID_ROLE`, `INVALID_DATA`, `INVALID_PERMISSIONS`, `DUPLICATE_NAME`, `UPDATE_FAILED`, `INVALID_TOKEN`, `TOKEN_REDEEMED`, `TOKEN_EXPIRED`, `INVALID` | administration |

## Appendix B — Pushed events checklist (in scope)

`server:ping`, `server:client-joined`, `server:client-left`, `server:client-moved`, `server:kicked`,
`server:banned`, `server:shutdown`, `server:poked`, `server:admin-changed`, `server:permissions-changed`,
`server:icon-changed`, `role:color-changed`, `notify:mention` (observe only),
`channel:joined` (forced), `channel:user-joined`, `channel:user-left`, `channel:created`, `channel:updated`,
`channel:deleted`, `channel:voice-requested`, `channel:voice-request-cancelled`, `channel:voice-granted`,
`channel:voice-revoked`,
`chat:receive`, `chat:link-preview`, `chat:preview-removed`, `chat:message-edited`, `chat:deleted`,
`chat:reaction-update`, `chat:message-pinned`, `chat:message-unpinned`, `chat:typing`, `chat:cleared`,
`chat:purged`, `chat:server-receive`, `chat:server-deleted`,
`voice:consume`, `voice:mute-state-changed`, `screen:started`, `screen:stopped`, `webcam:started`,
`webcam:stopped`.

## Appendix C — Known server quirks to code defensively against

1. `channel:update` and `channel:delete` never reply on success — don't `await` them.
2. `channel:created` is delivered twice to the creator (broadcast + reply).
3. `channel:updated` has two shapes (`{channel}` and `{channelId, updates}`).
4. Some frames carry `"id": null`.
5. `rolePosition` is `null` for "no rank" (JSON serialization of `Infinity`).
6. No producer/consumer close events (4.8); no server-side talking events; mute is advisory.
7. `channel:leave` and channel deletion do not broadcast `server:client-moved`; clients outside the channel
   only learn about it later (or never, until the next welcome / `channel:list` for counts).
8. File uploads are announced only to joined members, without badge/color; subscribers miss them until they
   reload history.
9. History items have no `nickname`; `chat:context` items have no `reactions`; `chat:reaction-update` has no
   `channelId`.
10. Ban `duration` is in seconds, token `expiresIn` in milliseconds.
11. HTTP endpoints authenticate only via `X-Client-Id`, which every client can see in the client list.
