# Foundation field tools

Install `dist/foundation-game-0.2.0.jar` in the Fabric 1.21.11 profile's mods folder with Fabric API for 1.21.11. Use Java 21. The Windows diagnostic client and its agent can stay installed. Controls and world state live in this companion mod. A restart loads the Fabric rendering and input hooks. Use these tools in worlds where you have permission.

| Default shortcut | Action |
| --- | --- |
| Right Shift | Open field tools |
| F6 | Start or return from FreeCam |
| F8 | Pause a build |

Change shortcuts in Minecraft's Controls menu under Foundation. Settings are stored under `config/foundation-game`.

## Base Finder and Amethyst

Both use the loaded client world. Scans visit nearby 16 × 16 × 16 sections first, grouping clues into 4 × 4 × 4 cells. Sections rescan when a block in them changes, and full sweeps repeat after a short wait (**Rescan secs**), so idle CPU use stays low. Nearby results merge into one card within the **Merge radius**. Cards show the nearest results, a representative block icon, counts, coordinates and evidence. Cards can show distance and compass direction, and the **Display** page sets the card count, scan load (Light, Balanced or Fast), sensitivity presets and a reset to defaults. Colors cycle through a palette. Left and Right arrow keys switch pages, and hovering a setting shows a tooltip. Outlines and card appearance are shared, with separate accent colors and ranges.

These are original heuristics. Results can include generated buildings, crops or naturally occurring geodes. Lower the minimum score or required variety to increase sensitivity. Turn off individual categories to ignore them.

| Mode | Evidence |
| --- | --- |
| Classic | Weighted counts of containers, machinery, workstations, wiring, lights, geodes and growth |
| Sus Chunk Finder | Clue diversity, coverage and concentrations of equipment |
| ANBS+ Scan | Multiple occupied cells and additional weight for geodes with growth |
| Activity Clues | Powered, lit or growing blocks, with surrounding clues adding weight |

Amethyst's **Bypass** skips ordinary geode shell blocks and counts budding or crystal growth cells. **Light** requires block light at those clues. **ANBS+ Scan** combines geode and crystal evidence in the same section. The minimum is a count of distinct cells. Tracers connect the view center to visible projected markers. All methods use data already supplied to the client.

## AutoBuild

1. Choose **Import** for a gzip-compressed Litematica, Sponge v1–3 or vanilla structure (`.nbt`) file. The file dialog reopens in the last folder used. A new plan defaults to Survival and an anchor three blocks ahead. To restore a saved plan, select one of eight slots and press **Restore**. Both operations stop any prior run. A separate **Start** is always required.
2. Drag the model to orbit and scroll to zoom. **Items** lists material totals. **Boxes** groups stacks into 27-slot shulker loads. In Survival, **Items** shows how many you carry against how many are needed, in orange when short. Saved slots show a star. Scroll these lists for more rows. The HUD shows percent complete and an ETA, and a sound plays when a build finishes. This is a packing list. It does not move inventory into boxes.
3. Set X, Y and Z with − and +. Hold Left Shift for steps of 16. **Here** moves the origin to your feet. Flip across X or Z, then rotate around the origin in quarter turns. The model and world ghost follow the same transform. **Ghost** toggles the nearby block outlines. Editing geometry or changing engines clears progress.
4. **Save** writes the current plan to the selected slot. Keep the source file in place. The slot stores its path, anchor, transform and engine. Restoring reads the file again, so review the preview before starting.
5. Select the engine and press **Start**. **F8** pauses. Opening the menu suspends placement while it is open. Press **Pause** to keep the build paused, **Resume** to continue, or **Cancel** to stop and clear progress. Cancel leaves placed blocks in the world.

**Creative solo** requires an unshared integrated Creative world. Stand on clear, level ground and leave an empty hotbar slot. The builder walks directly toward distant targets, uses normal interactions and waits for a matching world update or an integrated server check. It can use water and lava buckets and waterlog supported blocks in a second step. Review the surrounding terrain before placing fluids.

**Survival / multiplayer** uses items in the hotbar. Walk within reach and resume when prompted. The builder waits for matching server updates after placement. A refused interaction, blocked route, inaccessible support, unsupported orientation or missing confirmation can pause progress. It won't excavate or teleport. Complex mechanisms, blocks requiring several interactions, inventories, entity data, commands and block entity contents are outside this implementation. Counts are estimates for multi-part blocks and fluid use. Model previews sample large designs. Imports are capped at 32 MiB compressed, 4 million cells and 300,000 non-air blocks.

## FreeCam

Stand on safe ground. Move with your normal movement keys (movement eases in and out), aim with the mouse, use Jump and Sneak vertically and hold Sprint for triple speed. The view passes through walls within 256 blocks of your body. Loaded terrain still depends on player position. Camera input does not steer, rotate or teleport the player. Gravity, existing momentum, hazards and knockback still apply. Damage, riding, leaving the world or changing player ends the camera. FreeCam pauses AutoBuild and suppresses mining, attacks, pick-block and use while detached.

## Verification

From the repository root run `./scripts/build-game.ps1 -JdkPath 'C:\Program Files\Java\jdk-21.0.11'`. Use `-GradlePath` for a specific Gradle 9.2.1 executable and `-Offline` for a populated dependency cache.

Add `-WithSmokeTest` for a disposable local Fabric session. The Windows test uses the standard installed 1.21.11 client, Fabric Loader 0.19.3 and Fabric API 0.141.3. It writes a new world under `build/field-test-*` and requires the game window to stay focused during placement. Its test mod is separate from the release JAR. The local test identity has no online account, so a failed online profile lookup can appear in the log. The success marker is `FIELD DONE`.

For additional import checks run `gradle -p game-adapter/fabric gameChecks -Psamples="C:\path\to\schematics"`. This reads .litematic files in that directory. [Sponge's format specification](https://github.com/SpongePowered/Schematic-Specification) documents the .schem palette and data layout.
