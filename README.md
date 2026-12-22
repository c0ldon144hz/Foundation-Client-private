# Foundation Client

Foundation Client 1.0 for Minecraft 1.21.11 includes the Fabric client, a separate Windows diagnostic app and the local Java agent. Use gameplay features only in worlds and on servers where you have permission.

## Build the current Fabric client

Install JDK 21 and Gradle 9.2.1. Set `JAVA_HOME` to the JDK directory and put Gradle on your path. From the repository root, run the following in PowerShell.

```powershell
.\scripts\build-game.ps1
```

The game build produces `dist/foundation-game-0.18.1.jar`. See the [game guide](game-adapter/field-060/README.md) for Fabric requirements, keybinds and settings. The older adapter in `game-adapter/fabric` is separate.

## Project guide

- [Game source](game-adapter/field-060/src/main) and [tests](game-adapter/field-060/src/test)
- [Release history](CHANGELOG.md)
- [Dear ImGui notices](third_party/README.md) and [font licenses](game-adapter/field-060/src/main/resources/licenses)

## Windows diagnostics


Milestones 1–3 for **Minecraft 1.21.11 / Fabric**, with a **C++17 Windows x64
frontend** and a **Java 21 agent**. The frontend authenticates a local agent,
negotiates protocol version 1, displays connection status, and monitors a heartbeat.

The frontend now uses **Dear ImGui v1.91.9b with Win32 / DirectX 11**. It includes
searchable diagnostic modules, category navigation, an authoritative settings
panel, keyboard shortcuts, connection diagnostics, and saved interface preferences.

The attachment workflow uses explicit local test-instance selection, a short-lived
Java helper using the JDK Attach API, and authenticated readiness bound to that
JVM's PID and per-run ID. The Fabric bootstrap must be installed in the test
profile. Startup loading remains available.

## Field tools for Fabric 1.21.11

The [gameplay companion](game-adapter/field-060/README.md) includes Chunk Finder,
Amethyst, AutoBuild, FreeCam, Auto Crystal, Anchor Macro, Fast EXP, Auto Totem, TriggerBot, AimAssist and WTap. Install `dist/foundation-game-0.18.1.jar` with
Fabric API. Press **Right Shift** in a world. **F6** toggles FreeCam and
**F8** pauses AutoBuild. The gameplay controls live in Minecraft and work
independently of the desktop diagnostic connection.

Build the companion with JDK 21 and Gradle 9.2.1 using
`./scripts/build-game.ps1 -JdkPath 'C:\Program Files\Java\jdk-21.0.11'`.
The separate build keeps the basic agent and its standalone tests independent
of the Minecraft classpath.

## Layout

```text
frontend/             Dear ImGui workspace, DirectX renderer, asynchronous client state
agent/                Java agent entrypoints, server, lifecycle, JAR metadata
attachment/           JDK Attach helper and native helper-process lifecycle
protocol/             Wire specification; Java and native transport/authentication
game-adapter/         GameAdapter, Fabric 1.21.11 implementation, standalone fixture
game-adapter/field-060/ Current Fabric client, Midnight ClickGUI and tests
modules/              ClientModule extension point and diagnostic registry
settings/             Strict Java and native configuration readers
configuration/        Configuration format and usage
scripts/              Build, configuration initializer, test runner
tests/                Loopback integration and JVM startup-agent tests
third_party/imgui/    Pinned Dear ImGui core/backends with the upstream MIT license
dist/                 Generated frontend executable and agent JAR (gitignored)
```

Minecraft/Fabric runtime inspection lives in `Fabric12111Adapter`, behind
`GameAdapter`. The entrypoint implements Fabric's lifecycle API. The socket worker
never reads or changes Minecraft world state. The companion under
`game-adapter/field-060` handles gameplay on Fabric's client thread and schedules
integrated server checks on its server thread.

## Build

Requirements: Windows x64, PowerShell, **JDK 21**, and either Visual Studio 2022
C++ tools with the Windows SDK, or Zig **0.14.1**. Set `JAVA_HOME` to the actual
JDK directory; Oracle's `javapath` launcher directory is not a JDK directory.

From an **x64 Native Tools Command Prompt for VS 2022**, run PowerShell and:

```powershell
.\scripts\build.ps1 -JdkPath 'C:\Program Files\Java\jdk-21.0.11'
```

Or use Zig from a normal PowerShell session:

```powershell
.\scripts\build.ps1 -JdkPath 'C:\Program Files\Java\jdk-21.0.11' -ZigPath 'C:\tools\zig\zig.exe'
```

The script also discovers `zig.exe` on PATH or under `.tools/`. It downloads the
pinned Fabric Loader **0.18.4** compile dependency on first use, verifies its SHA-256,
and caches it in `.tools/`. No Minecraft JARs, Fabric API, Gradle, mappings, or
bundled third-party runtime dependencies are needed for this milestone: it only
uses Fabric Loader's public APIs. Network access is needed for the first build.

Build one component with `-AgentOnly` or `-FrontendOnly`. Both builds treat
compiler warnings as errors. Outputs:

```text
dist/injectable-client.exe
dist/foundation-agent.jar
dist/foundation-attach-helper.jar
```

The native build uses the vendored Dear ImGui sources. It requires DirectX 11
(hardware or the Windows software renderer) and the system shader compiler. The
Zig build links `d3dcompiler_47`; Visual Studio uses the Windows SDK import library.
It also builds `build/native-state-tests.exe` for the controller/preference checks.

An alternative native build with CMake 3.20+ and Visual Studio is:

```powershell
cmake -S . -B build/native -A x64
cmake --build build/native --config Release
# Output: build/native/Release/injectable-client.exe
```

For attachment with a CMake build, copy the executable into `dist/` alongside the
two JARs. The full test script expects the artifacts produced by `build.ps1`.

## The app

A small vertical window in the style of the in-game menu (Foundation Client 1.0, see [CHANGELOG.md](CHANGELOG.md)).
Its fonts and artwork come from the game mod: `scripts/embed-assets.ps1` writes them to
`frontend/foundation_assets.hpp`; run it again if they change. Its colors follow the theme picked in that game's
menu (Appearance → Theme) and fade over when it changes. The window has its own title bar with a live connection
chip, Home and Settings tabs, and can be resized from any edge; its size is kept with its position.

- **Finding games:** about once a second it looks for Minecraft run by this Windows account. Command lines
  are read for the game folder, version and loader, then dropped. Looking never attaches to anything.
  Each card says Ready, Starting or Not supported, with the reason.
- **Injecting an open game** needs no restart. The agent and the game mod are loaded into the running game:
  `LiveLoader` and `LiveSession` in the agent, `Live.java` in the mod, which adds the same small calls that
  `mixin/Hooks.java` adds at start. If a game's code doesn't fit, every call is taken out again and the app says so.
  The PvP tools are left out until the next start. The files are also added to that game's mods folder.
- **Copy into the game's mods folder** is a setting, off by default. Off, injecting an open game loads Foundation in
  memory only and writes no files, so you inject again each launch. On, it also copies Foundation in so it loads by itself next time.
- **Install Foundation** (shown while no game runs, or as Update) copies the newest `foundation-game-<version>.jar` and the agent into that game's own
  mods folder. Fabric API must be there. While the game runs the install waits, and finishes once it is closed.
  Replaced copies stay beside them as `.jar.disabled`.
- **Inject Foundation** attaches to the selected game and opens the menu once you are in a world with no other
  screen open. It only happens on a click. Choosing another game releases the first one.
- **Settings:** the Java 21 path, the mods folder to use while no game runs (or `--mods <folder>`), the
  connection monitor and activity log, and the log. The window position and that folder are kept in
  `ui.properties` next to the connection configuration, or at `--ui-preferences <path>`.

### Using it

1. Run `.\scripts\init-config.ps1` once, with the Windows account that plays.
2. Keep `injectable-client.exe`, both agent JARs and the game JAR in one folder and open the app.
3. Start a Fabric 1.21.11 game, or leave it open if it already is.
4. Click **Inject Foundation**.

No JVM arguments are needed. The agent waits to be injected unless the game runs with
`-Dfoundation.loadMode=startup`. Use `-Dclient.config=<path>` with the app's `--config <path>` for a different
configuration. The helper loads only the companion `foundation-agent.jar`, after checking the game's marker,
versions, configuration path, PID, start time and per-run ID. See [attachment/README.md](attachment/README.md).
## Startup loading (previous milestone)

1. Create the shared secret once:

   ```powershell
   .\scripts\init-config.ps1
   ```

   This creates `%LOCALAPPDATA%\InjectableClient\client.properties`, accessible to
   the current Windows account. Existing settings are preserved. The token is
   generated securely and is never printed. Run both components as that account.

2. Install Fabric Loader **0.18.4 or later** for a Minecraft **1.21.11** client
   using Java 21. Copy `dist/foundation-agent.jar` into that profile's `mods/`
   folder. Start Minecraft normally. The mod starts its listener at client
   initialization when -Dfoundation.loadMode=startup is set. No Fabric API mod is required.

3. Optional: to also load the explicit Java instrumentation startup entrypoint,
   add this JVM argument in the launcher (keep the JAR in `mods/` too):

   ```text
   "-javaagent:C:\absolute\path\to\foundation-agent.jar"
   ```

   `premain` confirms agent loading; the Fabric entrypoint starts the server after
   validating the runtime. It changes no classes at startup. Do not add it twice.

4. Launch the frontend:

   ```powershell
   .\dist\injectable-client.exe
   ```

   Press **Connect**. Successful status is **Connected**, with protocol 1 and
   Fabric / Minecraft 1.21.11. **Disconnect** closes only the frontend session;
   the agent stays available for reconnection. Closing Minecraft closes the
   listener and active session. Closing the frontend stops its worker and socket.

For custom configuration, pass `--config 'C:\private\client.properties'` to the
frontend and `"-Dclient.config=C:\private\client.properties"` to the JVM. See
[configuration/README.md](configuration/README.md).

## Test without Minecraft

```powershell
.\scripts\test.ps1 -JdkPath 'C:\Program Files\Java\jdk-21.0.11'
```

The test runner starts real loopback servers with temporary settings and checks
successful mutual authentication, native/Java interoperability, heartbeats,
version rejection, malformed and oversized input, wrong secrets, replay attempts,
timeouts, reconnects, shutdown, duplicate ports, invalid configuration, and actual
`-javaagent` loading. It also launches cooperating JVM fixtures, uses the real JDK
Attach API, verifies initialization through a separate class loader, and tests
duplicates, stale selections, rejected loading, initialization retry, authentication,
identity, cancellation, cleanup, and native attachment. It removes temporary secret
files. Use `-JavaOnly` when only
the Java component has been built. The native executable also supports `--probe`
for a single handshake, heartbeat and clean disconnect; exit code 0 means success.

The module suite additionally checks canonical acknowledgements, revision conflicts,
rejected values, shortcut collisions, real monitoring/logging behavior, native
pending/confirmed controller state, offline edits, and preference round-trips.
`--module-probe` checks these protocol controls without opening the renderer.

For an interactive transport demo, first create configuration, then in one terminal:

```powershell
& "$env:JAVA_HOME\bin\java.exe" -jar .\dist\foundation-agent.jar
```

Open the frontend and connect. It explicitly shows **STANDALONE test (Minecraft
is not loaded)**. Ctrl+C stops the standalone listener.

Native attachment probe (explicit registered test PID required):

```powershell
.\dist\injectable-client.exe --attach-probe --pid 12345 --jdk "$env:JAVA_HOME"
```

The standalone checks do not establish in-game compatibility. To finish the
Minecraft acceptance check, launch the Fabric profile above, confirm the agent's
`Listening on 127.0.0.1:43127 (FABRIC)` log, connect and disconnect twice, then
close the game and confirm the frontend reports the lost connection.

## Errors and connection details

- **Configuration missing:** run `init-config.ps1`; confirm both processes use
  the same account or explicit configuration path. A missing agent configuration
  logs an error and leaves Minecraft running.
- **Agent unavailable:** start the Fabric client or standalone runner and check
  the port. The endpoint is always IPv4 `127.0.0.1`.
- **Authentication failed:** both components must read the same secret. Check
  custom paths and restart the agent after configuration changes.
- **Protocol version mismatch:** rebuild and replace both components together.
- **Cannot bind:** close the other agent instance, or change `port` in the shared
  configuration and restart both components.
- **Disconnected/timed out:** check the agent's log and reconnect. Handshakes
  expire after three seconds per frame; authenticated idle peers expire after five.

Authentication uses fresh random nonces and mutual HMAC-SHA256 proofs. The shared
secret never crosses the socket; proof comparisons are constant time. Traffic
is unencrypted and this is a local connection boundary, not an isolation boundary
against programs running as the same Windows user. See
[protocol/PROTOCOL.md](protocol/PROTOCOL.md) for the complete wire contract.

Version references: [JDK Attach API](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.attach/com/sun/tools/attach/VirtualMachine.html),
[Java agent lifecycle](https://docs.oracle.com/en/java/javase/21/docs/api/java.instrument/java/lang/instrument/package-summary.html),
[Fabric's 1.21.11 Java requirement](https://github.com/FabricMC/fabric-docs/blob/main/versions/1.21.11/develop/getting-started/setting-up.md),
[Fabric Loader API](https://maven.fabricmc.net/docs/fabric-loader-0.18.4/net/fabricmc/loader/api/FabricLoader.html).

## License

Foundation is available under the [MIT License](LICENSE). Dear ImGui and the bundled fonts retain their original licenses, including when embedded in the desktop app.
