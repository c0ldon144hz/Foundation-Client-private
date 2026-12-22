# Real Minecraft workflow validation

## Field tools 0.2.0

The companion was built from scratch for Fabric 1.21.11. The release JAR and
the JAR tested in the disposable world both have SHA-256
`138204fb6646125bc3310253577eddb5a1c8a3b2760f43715f688a7aaf4a7dec`.

- 34 automated checks passed for scanner evidence, filters, settings, packed
  Litematica data, Sponge v1–3, transforms, plan storage, packing and malformed input.
- Nine additional imports passed on local Litematica files ranging from 93 to
  47,566 non-air blocks. The tests found an older chain ID and verified its conversion.
- 17 checks passed in a new offline flat world with Loader 0.19.3, Fabric API
  0.141.3 and Java 21. FreeCam crossed stone while the player stayed still.
  A restored plan remained idle, including during a previous run. Start, pause,
  resume, cancel, Creative walking, three confirmed stone placements, waterlogging,
  a water bucket, Survival hotbar consumption and both discovery types passed.
  The game shut down and saved all dimensions.
- Review the [test log](build/field-test-125566db/game-output.log),
  [scanner settings](build/field-test-125566db/screenshots/panel.png),
  [AutoBuild manager](build/field-test-125566db/screenshots/manager.png)
  and [discovery cards](build/field-test-125566db/screenshots/discoveries.png).
  The test launcher uses an offline identity and cannot fetch online profile details.
- The live test exercised the importer directly. The native file picker, lava,
  large builds end to end and remote multiplayer were not tested.

## Desktop connection and attachment

Validated on 2026-12-17 against the installed Minecraft **1.21.11** client,
**Fabric Loader 0.19.3**, and **Oracle JDK 21.0.11**, using the normal Minecraft
Launcher and the existing `fabric-loader-1.21.11` profile. Testing ran in the real
Fabric client at its main menu. The diagnostic modules do not access world state.

## Results

- Explicitly selected the registered Minecraft PID and attached through the JDK
  Attach API. The game reported a `FABRIC` listener on `127.0.0.1:43127`.
- Verified authenticated readiness and matching PID/per-run instance identity.
- Exercised the frontend toggle, slider, dropdown, shortcut assignment, and shortcut
  activation against the real agent.
- Passed **34 real Minecraft protocol checks** covering both modules, canonical
  acknowledgements, rejected values and shortcut conflicts, actual monitoring and
  bounded verbose logging, clean disconnects, duplicate attachment, and retained
  settings across reconnection. The runner restored its starting module values.
- Passed **119 regression checks**, including the new JDK/runtime detection cases.
- Quit Minecraft with its normal Quit Game button while the frontend was connected.
  Confirmed the game process exited, its listener closed, and its registration was
  removed. The frontend displayed the lost connection and was then closed normally.

## Issue fixed

The frontend was pointed at Modrinth's bundled Java 21 runtime, which lacks the
JDK Attach API. Runtime discovery now requires a full Java 21 JDK with `javac`,
`jdk.attach`, and matching release metadata. It skips unsuitable `JAVA_HOME`
values, checks installed Oracle/Adoptium/Microsoft JDKs, gives a specific error
for a bundled JRE, and normalizes `javaw.exe` to console `java.exe` for helper
output. The corrected frontend automatically selected the installed Oracle JDK.

## Local setup retained

The profile now uses Java 21 with `-Dfoundation.loadMode=attach` and
`-XX:+EnableDynamicAgentLoading`. The bootstrap is installed as
`%APPDATA%\.minecraft\mods\foundation-agent.jar`; the private connection settings
are under `%LOCALAPPDATA%\InjectableClient`.

The original launcher profile file is backed up at
`build/minecraft-acceptance/launcher_profiles.before.json`. Detailed check output
is in `build/minecraft-acceptance/live-protocol.log` and `regression.log`.

The repeatable real-instance checker is
`tests/java/dev/foundation/tests/MinecraftAcceptance.java`; it requires an explicit
registered Fabric PID and restores the diagnostic setting values it changes.
