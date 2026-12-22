# Local JVM attachment

The target is a cooperating Minecraft 1.21.11 / Fabric client with the bootstrap
mod installed. Start that test profile with Java 21 and:

```text
-Dfoundation.loadMode=attach -XX:+EnableDynamicAgentLoading
```

The bootstrap writes `<configuration-directory>/instances/<pid>.properties`.
Discovery reads these bounded records, filters out exited processes and different
owners, and compares OS process start times. It never reads launcher command lines
or attaches merely to discover an instance. Records contain no shared secret.
Shutdown removes the registration; leftover records after a crash are ignored.

After explicit selection, the helper rechecks the registration, calls
`VirtualMachine.attach`, verifies the target's bootstrap properties, and calls
`VirtualMachine.loadAgent` with the fixed companion JAR. `AttachAgent.agentmain`
invokes the preinstalled bootstrap through a platform MBean. This preserves
Fabric's original class loader and avoids duplicate runtime classes across Knot
and the system loader. No transformers, native libraries, remote JMX listeners,
or game-thread operations are installed. Game inspection stays in `GameAdapter`.

The helper detaches in `finally` on normal completion and all attach/load errors.
It then authenticates the listener, verifies the protocol/runtime mode, and checks
the PID and per-run UUID. An agent on another JVM cannot satisfy readiness just
because it shares the secret. After helper exit, the frontend establishes its
own authenticated, identity-checked session and heartbeat before showing **Ready**.

The native parent limits helper lifetime to 20 seconds and output to 64 KiB.
Cancellation signals a private stdin pipe; the helper explicitly detaches and
exits. If the helper is unresponsive, the parent closes it after its deadline or
a 3-second cancellation grace period, releases process/pipe handles, and reports
the timeout. The target JVM is never terminated. Initialization already running
inside the target may still finish; refresh/retry to inspect the resulting state.

Disconnect closes the frontend session. JDK instrumentation provides no Java-agent
unload operation, so the initialized agent stays available until the game exits.
Duplicate attachment reuses the runtime and repeats the authenticated readiness
check without creating another listener.

## Diagnostics

| Code / symptom | Action |
| --- | --- |
| No instances | Start the bootstrap-enabled test profile with the same configuration directory, then Refresh. |
| `JAVA_VERSION` | Use a full JDK 21 for helper and target. |
| `GAME_VERSION` | Use Minecraft 1.21.11 with Fabric. |
| `STALE_SELECTION`, `TARGET_MISMATCH` | Refresh and explicitly select the current test PID and correct configuration. |
| `ATTACH_UNSUPPORTED`, `PERMISSION`, `IO` | Check liveness, matching Windows account, and JVM attachment policy. The helper never changes permissions or JVM policy. |
| `AGENT_LOAD` | Check companion JARs and the test profile's dynamic-loading option. |
| `INITIALIZATION` | Read the target's foundation log; check configuration and port conflicts. Correct the cause and retry. |
| `AUTH`, `PROTOCOL` | Use the same secret and matching builds. Restart the target after configuration changes. |
| `IDENTITY` | The listener belongs to another JVM. Correct ports/configuration and restart. |
| `HANDSHAKE_TIMEOUT`, helper timeout | Check responsiveness and logs; refresh before retrying. Initialization may have completed. |
| `CANCELLED`, disconnect | The helper/session stopped; the target remains running. Refresh or reconnect. |

## Helper contract

The native parent invokes `java --add-modules jdk.attach -jar foundation-attach-helper.jar`.
Commands: `list <config>` and
`attach <pid> <start-millis> <instance-UUID> <config> <distribution-directory>`.
Arguments use Windows CRT quoting directly; no shell is launched. Helper and agent
JARs must be together in that distribution directory.

Output uses tab-separated ASCII: `JVM` discovery records, `STATUS` transitions,
`ERROR <code> <next-step-message>`, and `READY <pid> <UUID> <load-result>`.
The parent checks the helper's exit code and matching readiness record. Each helper
exits after one command. A successful `loadAgent` return alone never means ready.

`scripts/test.ps1` uses real cooperative JVM fixtures and an isolated application
class loader. These establish JDK attachment and transport behavior; an actual
Fabric profile launch is still a manual acceptance check.
