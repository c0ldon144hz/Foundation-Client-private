# Local protocol, version 1

TCP, IPv4 `127.0.0.1` only. Default port: 43127. Each frame is printable ASCII
followed by LF, at most 512 bytes excluding LF. Exactly one space separates fields.
No trailing spaces, CR, binary bytes, or unbounded reads. Socket I/O has a timeout.
One frontend session is served at a time. Other sessions wait in the listen backlog.

The shared secret is 32 random bytes represented as 64 lowercase hex characters
in the configuration file. It is never transmitted. Nonces are fresh 32-byte random
values represented as 64 lowercase hex characters. HMAC-SHA256 uses the decoded
secret bytes; proofs are 64 lowercase hex characters. Compare proofs in constant time.

1. Frontend → agent: `HELLO 1 <clientNonce>`
2. Agent → frontend: `CHALLENGE 1 <serverNonce> <serverProof>`
3. Frontend verifies server proof, then sends: `AUTH 1 <clientProof>`
4. Agent verifies client proof, then sends: `READY 1 1.21.11 FABRIC`

`serverProof = HMAC(secret, "server|1|<clientNonce>|<serverNonce>")`

`clientProof = HMAC(secret, "client|1|<clientNonce>|<serverNonce>")`

The standalone test runner uses `STANDALONE` in place of `FABRIC`, clearly shown
by the frontend. It does not imply that Minecraft is running.

After authentication: frontend sends `PING 1`, agent replies `PONG 1`.
Attachment additionally sends `IDENTITY 1`; the response is
`IDENTITY 1 <JVM-pid> <instance-UUID>`. Both helper and frontend require that this
authenticated identity match the explicitly selected JVM before reporting ready.
Older version-1 agents without this extension must be replaced for attachment.
Frontend sends `BYE 1` to end a session; the agent replies `BYE 1` and closes it.
`RELEASE 1` also gets `BYE 1`, then stops the listener so another game can use the port.
Injecting again starts it. Older agents answer `ERROR COMMAND`.
There are no game commands in milestone 1. Idle sessions expire after 5 seconds.
Each handshake frame has a 3-second absolute read deadline, including partial frames.

Errors are `ERROR <CODE>` followed by connection closure. Codes: `VERSION`,
`AUTH`, `MALFORMED`, `COMMAND`, `TIMEOUT`. EOF or shutdown may simply close the
socket. Unauthenticated peers receive no game metadata. Protocol versions must
match exactly; an unsupported HELLO version receives `ERROR VERSION`.

## Authenticated module controls (UI milestone)

`MODULES 1` returns `MODULES 1 2`, then two frames:
`MODULE 1 <id> <revision> <enabled-0-or-1> <number> <choice> <keybind>`.
Supported IDs: `monitor` and `activity-log`. Numbers and choices are defined in
`modules/README.md`. Initial revisions are zero. Settings last for the agent session.

A mutation is `SET 1 <request-id> <module-id> <expected-revision> <field> <value>`.
Request IDs are 1–12 decimal digits. Fields: `enabled`, `value`, `choice`, `keybind`.
Values are single ASCII tokens. Keys use canonical modifiers in Ctrl/Shift/Alt
order, then A–Z or F1–F12; `None` clears a shortcut. Duplicate shortcuts are rejected.

Success: `ACK 1 <request-id> <module-id> <new-revision> <enabled> <number> <choice> <keybind>`.
The revision increases once and the complete canonical state is returned.
The UI replaces confirmed values only after matching the request, module, revision,
and valid state. Pending drafts are labeled; pending controls are disabled.

Failure: `REJECT 1 <request-id> <reason>`; no state is changed. Reasons include
`CONFLICT`, `OUT_OF_RANGE`, `INVALID_VALUE`, `KEY_CONFLICT`, `UNKNOWN_MODULE`,
`UNKNOWN_FIELD`, `MALFORMED`. Rejection keeps the authenticated session open. The
frontend fetches a fresh snapshot, reports the error, and allows a retry. Disconnect
or timeout before ACK leaves the change unconfirmed; reconnect to inspect actual state.

`STATS 1` returns `STATS 1 <recorded-heartbeats> <uptime-ms> <event-count>`.
`LOGS 1` returns `LOGS 1 <count>`, then that many
`EVENT 1 <sequence> <epoch-seconds> <event-code>` frames (at most 100).
Events contain fixed codes, never configuration secrets or launcher arguments.

All extensions require authentication. Existing handshakes and helper readiness
remain version 1; older agent builds lacking these commands must be replaced when
using the new UI. Only the session worker owns the socket; UI edits enter a bounded
single-request queue, so heartbeat and settings replies cannot interleave.
