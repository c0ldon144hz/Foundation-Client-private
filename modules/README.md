The desktop module extension point is `ClientModule`. The separate
[field tools](../game-adapter/fabric/README.md) use the in-game interface.
`ModuleRegistry` owns two session-scoped diagnostic modules used by the Dear ImGui
frontend. All settings are authoritative on the agent and require a revisioned ACK.

| Module | Real behavior | Controls |
| --- | --- | --- |
| Connection monitor | Counts heartbeats while enabled; the frontend samples latency at the confirmed interval. Keepalive continues when disabled. | Enabled, 250–2000 ms interval, compact/detailed view, shortcut. |
| Activity log | Keeps a bounded ring of connection and setting events. Verbose detail records heartbeat events; disabled logging adds no entries. | Enabled, 10–100 event capacity, normal/verbose detail, shortcut. |

Settings and shortcuts last for the agent session; the UI resynchronizes after
reconnection. Keybinds affect these diagnostic modules only while the frontend
has focus. The companion registers its own shortcuts in Minecraft Controls.

Future game operations must be exposed by `GameAdapter` and scheduled on the game
thread by its implementation. The socket worker must never access world state.
