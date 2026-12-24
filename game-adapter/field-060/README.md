# Foundation Client 1.0 (game mod 0.19.0)

Replace the previous Foundation **game** JAR with `foundation-game-0.19.0.jar` in a Fabric 1.21.11 profile with Java 21 and Fabric API. Keep only one copy of the game mod. The desktop diagnostic agent is independent. Press **Right Shift** in a world. Click a panel header to collapse it, drag it to move it.

## Visuals and module upgrades 0.19.0

Open Right Shift → **Visuals**. The full list is in [CHANGELOG.md](../../CHANGELOG.md).

- New modules: **Elytra FX**, **Hit FX**, **Crystal FX**, **Ambience**, **Block Highlight**, **Crosshair**, **Zoom** and **Low Health**. **Flair** gained wings, shards and footprints; the wings show in third person.
- Zoom is on **C** once the module is on. Change it under Settings → Keybinds. The wheel zooms further while the key is held.
- **World Effects → Quality** sets how many particles and lines there are. **FPS guard** thins them out while the frame rate is below its value and brings them back slowly; 0 turns it off. **Frame cost** shows what all world effects take per frame.
- When Foundation is injected into a game that is already open, Crystal FX can't change the size of crystals. Everything else works.
- **Stop when hurt** is shared by AutoBuild and Auto Dig: after a hit they pause only at that health or less. Set it to 20 to pause on any hit, as before.
- Task Queue steps are kept in `config/foundation-game/queues`, one file per world, on this computer only.

`scripts/test-tour.ps1 -Visuals` runs every effect, the module upgrades and a frame time comparison in a throwaway world. `-Only "look|modules|cost"` picks a part.

## Path Finder by elytra 0.18.1

Trips of at least **Fly from** blocks (300 by default) are flown when you wear an elytra, or carry one with **Swap chestplate** on, and carry firework rockets without stars. The Path Finder takes off with a jump and a rocket, climbs to **Cruise height** (32 blocks) above the highest ground it can see ahead and steers toward the destination. About 50 blocks before it, it sets down and walks the rest. A carried elytra is put on for the flight and the chestplate goes back on after landing.

- Coming down, it brakes with the nose up, then sinks slowly and steadily, never faster than the game's fall-damage limit, aimed at the touchdown point. Slow like that it can correct its aim on the spot, so it never circles. Landings don't hurt.
- It only starts coming down over ground it has seen to be clear. Anything high ahead (hills, walls, trees) makes it climb over first, and the ground scan checks every block along a strip as wide as the player, so thin things aren't missed.
- Rockets are used sparingly: to take off, climb and keep cruising speed, and less while the land ahead is still loading. Out of rockets, it glides as far as it can and walks the rest.
- **Nether roof:** on top of the Nether roof it flies too, never going below the roof, and lands on it. A destination under the roof (ordinary Nether coordinates) takes it to the spot right above on the roof.
- It walks instead, with a notification saying why, when the trip is shorter, under the Nether roof, with no rockets, no room overhead to take off, or an elytra too worn for the trip. It lands early if the elytra is about to break.
- Auto Eat waits until it has landed. Pressing a movement key hands control back to you, in the air too.
- The view turns slowly and softly while travelling, walking or flying, and only snaps precisely when aiming at a block.
- Turn it off with **Path Finder → Elytra**.

## Interface 0.18.0

The whole interface was redrawn for Foundation Client 1.0. See [CHANGELOG.md](../../CHANGELOG.md) for the full list.

- **Modules:** left-click turns a module on or off (modules without a switch open instead). Right-click, or the chevron on the left, opens its settings. The star marks a favorite, and a module's keybind shows beside it when *Keybind labels* is on.
- **Settings:** sliders take a click on their value to type a number, colors open a picker (saturation/value square, hue, alpha, hex), dropdowns open a list, and the small reset icon puts one setting back to its default. Each switchable module has a **Keybind** row: click it, press a key (Escape cancels, Backspace clears).
- **Search and filters:** type anywhere to search names, descriptions and settings. **Tab** cycles All, Enabled, Favorites and Recent. Arrow keys move through results, Enter toggles, Left/Right closes or opens settings.
- **Appearance panel:** Theme (8 built-in themes, every color, blur, shadow, radius, opacity, font size, animation speed, save/import/export/delete), Interface (menu width and opacity, keybind labels, descriptions, reduced motion, performance mode), Notifications (position, duration, count, opacity, sound, module toasts) and HUD (opens the HUD Editor and sets watermark and module-list options).
- **HUD Editor:** drag elements, pull the corner to resize, arrows nudge (Shift for 10), scroll scales, right-click or Delete hides, R resets. Guides snap to the screen center and edges, other elements and the optional 8 px grid. The inspector sets visibility, scale, opacity, radius, accent, shadow and border. Layouts save and load by name.
- Themes are files in `config/foundation-game/themes/theme-<name>.json`, HUD layouts in `config/foundation-game/hud-layouts/layout-<name>.json`. Settings from older versions load unchanged; an old menu accent becomes a Custom theme.

## Combat additions in 0.17.1

Open Right Shift → PvP. All four start off. Their options persist between launches.

- **Shield Breaker** uses a hotbar axe for a frontal attack on a raised shield. Restore slot switches back on the next tick unless you changed slots yourself. Without an axe the original weapon is used.
- **Hit Select** checks target hurt ticks and your attack charge for manual attacks and TriggerBot. A delayed manual click stays valid for up to 12 ticks while you keep the same target in sight and reach. Looking away cancels it.
- **Target HUD** shows health, armor, distance and effects known to the client. Adjust the accent, effects and duration after looking away.
- **Auto Refill** watches stackable hotbar items. After a stack empties it swaps in the largest matching inventory stack with identical components. It leaves other hotbar slots alone. Opening an inventory clears tracking so moving stacks by hand does not trigger a refill.

The shared controller gives active offhand recovery and right-click modules priority over melee actions and refills. Whether an axe strike disables a shield depends on game rules and server behavior.

## Melee controls

Open Right Shift → PvP. Each module starts disabled. Drag the numeric sliders to adjust timing, sensitivity, range and movement. Enable Hostiles to include hostile mobs. Use only where permitted.

- TriggerBot requires a reachable, visible target and a ready attack. Classic checks the crosshair. Reactive waits for damage recovery too. Silent selects inside the sensitivity cone and can use AimAssist's local ray. Bind Hold TriggerBot in Minecraft Controls to require a held key. Unbound means automatic while enabled.
- AimAssist Classic limits rotation per tick. Smooth eases into the target. Silent tracks an internal direction for Silent TriggerBot without changing camera or sending artificial rotation packets. Both modules prefer the nearest eligible target unless Low health is enabled.
- WTap interrupts forward movement after a local attack attempt. Random samples the configured delay interval. Auto walk advances toward a nearby visible target. Backward input and sneaking take priority. WTap uses Minecraft's ordinary movement synchronization.

## Fast EXP

Open **Right Shift → Fast EXP**, enable the module, select a stack of Bottles o’ Enchanting and hold RMB. The first throw is immediate. Set **Throw rate** from 1 to 20 bottles per second at normal tick speed. The server may accept fewer throws. Set **Bottle limit** to cap throws per press, or leave it at zero to use the selected stack. Release RMB to stop. Switching slots or running out of bottles ends the burst. Fast EXP keeps the same press from triggering Auto Crystal or Anchor Macro.

## Anchor Macro

Hold a respawn anchor and right-click the desired face. The macro stays on that block without moving your view. Keep glowstone blocks in your hotbar. Explode slot 0 uses the starting slot. Pick 1–9 for a different detonation slot. Avoid glowstone there. The macro restores your starting slot after server confirmation. Changing slots cancels the cycle. Reach and self-damage limits apply. Disable Single click for continuous crosshair placement.

## Auto Crystal

Hold an end crystal in your main hand to enable placement and breaking.

Enable **Auto Crystal**, **Auto Place** and **Auto Hit**. **Hold RMB** defaults on. Hold the right mouse button to place and break crystals near a valid target. Release it to stop. In Classic and Silent, you can also aim directly at obsidian, bedrock or an existing crystal even when a target is nearby. ANBS+ requires a target to calculate separation. Switch Hold RMB off for continuous targeting.

End crystals can damage your player, nearby entities and terrain. Enable only where permitted. The module starts off. Its player filter excludes teammates, spectators and Creative players. Hostile mobs are optional. Both filters off means no target. Search range does not extend normal interaction reach.

- **Classic** uses a reachable crystal or a visible obsidian or bedrock support. 
- **ANBS+** prioritizes separation and requires the crystal to be closer to the target than to you. This does not guarantee a safe blast.
- **Silent** returns to the previous slot immediately after use. Silent head bob is an optional local camera movement. Normal game interactions remain visible to the server.
- Place and hit delays use ticks plus a random amount from zero to **Random delay**. Hit delay starts when each crystal becomes reachable. Double Tap speeds up the next placement within a pair. Damage sync still waits for the target's hurt timer. Pause on kill waits after the tracked target dies regardless of who dealt the final blow.
- Stats count observed crystal spawns at attempted placements, attack actions, pairs, and tracked deaths. An attack action does not guarantee damage.

## Auto Totem

Equip a totem into an empty offhand when health is at or below the chosen HP threshold. A server pop event temporarily overrides the threshold. The delay counts game ticks. Hotbar first searches slots 1–9 before the main inventory. Other offhand items stay in place.

**Classic** with Hover Totem temporarily selects an available hotbar totem during the delay, then restores the previous slot. **Silent** swaps directly without selecting the source. Alerts use the action bar. The HUD counts pop events, refills and available totems.

Both combat modules pause during builds, FreeCam, item use and menus. Auto Totem takes priority during a refill. Settings persist under `config/foundation-game`, but both enable switches reset on disconnect, respawn or world change.

## Build and test

Run `scripts/build-game.ps1` with JDK 21 and Gradle 9.2.1. Use `-Offline` with a primed cache. Add `-WithSmokeTest` to run a separate offline 1.21.11 Fabric world under the build folder. The test requires a focused game window and intentionally triggers a totem and crystal explosions inside that world. Never install the smoke JAR in a normal profile.

## AutoBuild 0.9.0

- Starting a build marks blocks that are already right, so a restarted build carries on where it left off.
- Under vanilla rules it picks the next click by least camera movement and turns during the use cooldown.
- **Restock hotbar** (on by default) refills materials from the inventory under vanilla rules too. Turn it off to use only the hotbar. Restocking never replaces tools while an empty or material slot exists.
- A block in reach that can't be clicked is tried from up to four other spots. Blocks with no route are set aside.
- Before finishing, up to three passes retry skipped blocks and replace placed blocks that have since changed.
- In Creative it can build while flying. On foot it sprints along straight, level stretches.

## Config Center 0.9.1

Every launch starts with all modules and on-screen effects off, the menu closed and its cards folded. Module settings are kept. The **Configs** tab saves named presets of what is on and how it is set up, under `config/foundation-game/presets`. Presets leave out the menu layout, world seed and schematic folder. They store PvP settings but never switch a PvP module on.

## Path Finder 0.10.0

Walks to a destination set by aiming at a block, pasting coordinates (`x y z` or `x z`) or using the current spot. **F7** starts and stops it, and any movement key takes over.

- Routes use true collision heights: slabs, stairs, snow, low ceilings, ladders, water, drops of up to three blocks, hand-opened doors and gates.
- **Place blocks** bridges gaps and pillars up walls with soft, plain, full blocks from the inventory, when no other route is cheaper. They are left in place.
- **Jump gaps** (off by default) leaps one missing block.
- A move that fails is ruled out before replanning. After repeated failures, or with no route, it stops and says so.
- **Mine through** digs through blocks, up, down or level, when going round is much longer. It needs a pickaxe in the inventory, uses the best tool for each block and spares nearly broken ones. It never breaks containers or workstations, or anything next to water or lava or under sand or gravel.
- It does not fight or avoid mobs.

`scripts/test-tour.ps1 -Paths` runs the obstacle course in a throwaway world; `-Only "<regex>"` picks lanes.

## AutoBuild 0.11.0

AutoBuild now walks, climbs and (in Creative) flies with the Path Finder. It only goes to spots from which the real click has been checked to place the block exactly as planned.

- Survival: carries on upward by pillaring and bridging with spare blocks, the quickest to remove first. It never mines the build or the world around it, only its own pillars, and takes those away at the end.
- Without spare blocks it waits and says so. Dirt is ideal; stone and cobblestone count only with a pickaxe at hand.
- Blocks that need a neighbour first, such as sideways logs, wait until that stands.
- Doors it walked through are closed again at the end. Any movement key pauses the build.

`scripts/test-tour.ps1 -BuildsOnly -Only "<regex>"` runs the build scenarios.

## Shulker boxes, Auto Dig and the menu 0.12.0

**Use shulker boxes** (AutoBuild, Survival, on by default): when a material runs out and a carried shulker box holds some, AutoBuild puts the box down beside the build, takes what the build still needs, breaks the box and picks it up before going on. It needs one free inventory slot. Only boxes in the inventory are looked at. A box with something in it is never used up as a building block. Pausing with a box standing is fine: it is collected first on resume. Cancelling leaves it and says where it is. This is off while **Restock hotbar** is off.

**Auto Dig** digs out everything between two corner blocks, both included, from the top down. **F10** sets the corners at the block looked at, first one, then the other; **F9** starts and pauses. The card also takes the block stood on or pasted coordinates. Up to 256 blocks a side and 1,000,000 in all.

- Uses the best tool carried and stops when a block needs one that is missing. Mining speed is the player's own.
- Never digs outside the area. Leaves unbreakable blocks, anything that holds back water or lava, and (unless switched off) containers, doors and workstations.
- It may put down carried blocks inside the area to climb, and digs them out again.


The Path Finder can also build its way down from something tall: it puts blocks against the wall below and drops from one to the next.

## Waypoints 0.13.0

Saved places, kept apart for every world and server, with a light beam, a name and distance label, and a marker on the compass strip. **N** saves the block stood on. The card also takes the block looked at or copied coordinates, and lists every place with **Go** (the Path Finder walks there), **Edit** (name, color, visible, move) and delete, which asks for a second click.

- Only places in the current dimension are drawn. Go is off for places in another dimension.
- **Range** hides places further away than that many blocks; 0 shows all. Up to 200 places per world.
- Stored in `config/foundation-game/waypoints` on this computer only, one file per world. A damaged file is renamed, not overwritten. Presets and Reset don't touch them.
- Like every module it starts switched off; saving a place switches it on.

## Menu 0.14.0

One screen with a panel per category: PvP, Finders, Automation, Visuals, Configs and Settings. Every game starts with all of them closed.

- Click a title to drop the category open, click a module for its settings. Opening a module closes the others of its category. The small switch, or a right-click, turns a module on or off.
- Drag a title to put the category anywhere. It lines up with the others when close to them. **Reset layout** puts all of them back. Places are remembered.
- Start typing to search every module and setting. Escape clears the search, and closes the menu when there is none.
- **Configs** shows its list right away: type a name and press Enter to save, Load to use one. The one in use is named in the title.
- The little square on a module pins it to a panel of its own.

## Upkeep and Task Queue 0.15.0

**Auto Eat** eats at the normal speed once hunger drops to **Eat at** (14 of 20 by default), or below 70% health when **When hurt** is on. It takes the food that wastes least from anywhere in the inventory and puts the rest back. It never touches food with bad effects or enchanted golden apples, and golden apples only when allowed and nothing else is left. Building, digging and walking stand still while eating.

**Auto Tool** takes the quickest tool when a block is mined by hand, and goes back to the item held before. **Tool Saver** swaps in another suitable tool at **Uses left**, or stops mining when there is none. Sneaking mines anyway. AutoBuild, Auto Dig and the Path Finder pick their own tools and keep to the same limit (8 at least).

**Task Queue** runs steps in order: walk to a waypoint, dig the area set in Auto Dig, build the imported schematic, wait. When a step can't go on, the queue pauses and says why; **Go** tries again and **Skip** moves on. **Repeat** starts over after the last step. Each world keeps its own steps, also after the game closes. A key to start and pause it can be set in the controls.
