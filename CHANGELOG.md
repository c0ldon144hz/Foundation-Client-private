# Changelog

## Foundation Client 1.0 — Path Finder flies (game mod 0.18.1)

- **Path Finder by elytra.** Trips of 300 blocks or more (setting *Fly from*) are flown when an elytra is worn or
  carried and plain firework rockets are in the inventory or off hand. It puts a carried elytra on, takes off with a
  jump and a rocket, cruises 32 blocks (*Cruise height*) above the highest ground it can see ahead, climbs over anything
  in the way, sets down about 50 blocks before the destination and walks the rest. The chestplate goes back on after
  landing.
- Landings are safe: it brakes with the nose up, then sinks slowly, under the game's fall-damage threshold, aimed at
  the touchdown point, so it can correct its aim without circling. It only comes down over ground it has seen to be
  clear, aborts the landing to climb if something high turns up, and scans every block on a strip as wide as the player.
- **Nether roof:** flies on top of the Nether roof, never below it, and lands on it. A destination under the roof goes
  to the spot right above it on the roof.
- Falls back to walking, with a notification saying why, for short trips, under the Nether roof, without rockets,
  without room to take off, or with an elytra too worn for the trip; lands early if the elytra is about to break.
- Auto Eat waits until landing. New Path Finder settings: *Elytra*, *Fly from*, *Cruise height*, *Swap chestplate*.
- **Smoother camera while travelling.** Walking and flying turn the view with a soft spring (up to 200°/s) that eases in
  and out, looking a few blocks along the route, and the flight changes pitch and heading a few degrees a tick, so the view
  sweeps in curves instead of snapping while still tracking where it is going. Aiming at blocks (building, mining, doors) and walking beside drops or lava stay precise.
- Unit checks for the flight controller, and in-game tests: a 400-block open trip, and 320-block trips over a 40-block
  wall at render distances 4 and 12, each checked for arrival on the exact block, full health, landing before the goal,
  the chestplate back on and a smooth view. Short trips and trips without rockets walk.

## Foundation 2.9 — visual overhaul (game mod 0.18.0)

A new design language for the whole client: dark frosted glass, rounded translucent surfaces with soft
shadows and hairline borders, vector line icons, and one theme system shared by the in-game menu, the HUD,
notifications and the desktop app. Every module, setting and saved config from 2.8 is kept.

### Design system

- **Theme.java** — one palette (primary and secondary accent, background, panel, elevated, enabled, text,
  secondary text, border, error) plus shadow, blur, corner radius, UI opacity, font size and animation speed.
  Every color in the interface is derived from it, and a theme change fades over in 350 ms.
- Default theme **Midnight**: `#0C0C10` / `#131318` / `#1A1A22` backgrounds, `#A78BFA` / `#7C5CFC` accents,
  `#8B5CF6` enabled, `#F5F5F7` / `#93939F` text, `#FFFFFF14` borders, `#FF607D` errors.
- **Motion.java** — one time-based animation system (never frame-counted): menu open 250 ms, close 180,
  hover 120, toggle 180, settings expansion 220, dropdown 160, notification in 250 / out 200, theme 350;
  ease-out cubic and ease-in-out quintic curves, a global speed and a reduced-motion mode.
- **Ui.java** — shared components: glass surfaces, cards, toggle switches, checkboxes, sliders with handles,
  pills, chevrons, scrollbars, tooltips, spinners, gradients and a search-match highlighter. Text widths,
  icons and item stacks are cached; nothing allocates per frame in the hot paths.
- 31 new 64 px line icons (`scripts/make-icons.ps1`), plus nine-slice shadow and corner-mask textures.

### ClickGUI

- New header: logo and version chip, animated search bar with clear button, filter chips
  (**All / Enabled / Favorites / Recent**) with a sliding highlight, and buttons for the HUD Editor,
  closing all panels and resetting the layout.
- Category panels: frosted glass, icon tile, enabled-count badge, rotating chevron, animated
  expand/collapse, staggered entrance, smooth scrolling with a slim draggable scrollbar, kept on screen
  at every resolution and GUI scale, positions saved. Panel width and opacity are settings.
- Module rows: hover and press feedback, accent bar when enabled, toggle switch at the right, keybind
  label, favorite star, pin, and the module's description as a tooltip. **Left-click toggles, right-click
  (or the chevron) opens settings.**
- Setting components: animated toggles, sliders with a value box you can click to type a number,
  ±steppers for long ranges, dropdowns, multi-select dropdowns (Base Finder clues, watermark parts),
  a color picker (saturation/value square, hue, alpha, quick swatches, hex input), keybind buttons with
  conflict checks, and a reset-to-default icon on every changed setting. Conditional settings hide
  until they apply (Anchor hit delay, Crystal head bob, Kill pause, Totem slot, WTap max delay, Flair color).
- Search matches module names, descriptions and settings in real time and highlights the match.
  Keyboard: arrows move, Enter toggles, Left/Right closes/opens settings, Tab cycles the filters.
- Per-module keybinds (new **Keybind** row on every switchable module).
- Opening and closing scale and fade in; the world behind is blurred (Minecraft's own blur, so its
  strength follows *Menu Background Blurriness*) with a frost tint whose strength is a theme setting.

### Appearance category

- **Theme:** Midnight, Obsidian, Glacier, Sakura, Emerald, Crimson, Ocean and Monochrome. Edit any color,
  shadow intensity, blur, corner radius, opacity, font size and animation speed; an edited built-in
  becomes *Custom*. Save, delete, export to the clipboard and import from it (JSON).
- **Interface:** menu width and opacity, keybind labels, hover descriptions, reduced motion, performance
  mode (no blur, shadows, glows or highlights).
- **Notifications:** on/off, module on/off toasts, sound, duration, maximum visible, opacity, corner.
- **HUD:** opens the HUD Editor; watermark parts, module-list alignment, spacing, background, side bars,
  mode labels and gradient text.

### HUD

- Every element is its own frosted card with per-element position, scale, opacity, radius, accent,
  shadow, border and visibility: Watermark, Module list, Compass, Target HUD, Combat, Discoveries,
  Inventory, Status, Info strip and Notifications.
- **Watermark:** logo, name, FPS, ping, clock and optional username with separators; numbers ease to new values.
- **Module list:** sorted by width, animated enter and exit, left/right/auto alignment, accent side bars,
  mode labels, gradient text.
- **Target HUD:** rounded player head, name, health bar with an easing damage trail, absorption bar,
  armor and held items, distance, damage flash and a scale-in when a target appears.

### HUD Editor

- Opens from the ClickGUI header or Appearance → HUD. Live previews with sample data, drag and drop,
  corner resize, snapping to the screen center and edges, to other elements and to an optional 8 px grid,
  with alignment guides. Arrows nudge, scroll scales, Delete or right-click hides, R resets.
- Inspector for the selected element; **Reset element**, **Reset all**; layouts saved and loaded by name.
- The toolbar moves beside the inspector and drops to icons when the screen is small.

### Notifications

- Bottom-right by default: icon, title, description, duration bar and accent stripe on frosted glass.
  Types: module enabled/disabled, config loaded/saved, success, warning, error, info. They slide and fade,
  stack and move up smoothly. Status messages that used to go to the action bar now use them.

### Desktop app

- Matches the in-game look and follows the theme chosen in the game (with a 350 ms fade): custom title bar
  with an animated connection chip (breathing, spinning, rippling), sliding Home/Settings tabs, rounded
  instance cards with an icon tile, hover lift and selected glow, a gradient **Activate** button with press
  feedback and a spinner, connection steps, a status card, and toasts for connect, disconnect and errors.
- The window is resizable from every edge (minimum 340 × 560) and remembers its size.
- The activation and connection code is unchanged.

### Compatibility and persistence

- Old settings files load unchanged; an old menu accent becomes a Custom theme with that accent.
- All visual preferences are stored in the settings file and copied with presets; themes in
  `config/foundation-game/themes/`, HUD layouts in `config/foundation-game/hud-layouts/`.
- Rendering stays inside Minecraft's GUI pipeline (no shaders of its own), so Sodium and Iris are unaffected.

### Verified

- `gameChecks`: 756 field checks pass. `scripts/test.ps1`: 50 + 26 + 40 + 25 checks pass (agent,
  attachment, native state and preferences, module protocol).
- In Minecraft 1.21.11 (`scripts/test-tour.ps1 -Gallery`): all panels fit at GUI scales 1–3, every theme
  applies, theme/palette, HUD layout, interface preferences, favorites and module keys survive a restart,
  theme export/import and layout save/load work, Escape closes the menu. Screenshots are in
  `dist/Foundation-2.9-screenshots/`.
