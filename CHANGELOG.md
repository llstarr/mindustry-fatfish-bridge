# Changelog

## v1.0.0 — 2026-12-22

First stable release: everything validated in 0.1.3, versioned 1.0.0 across mod and
extension, with the gameplay guide in `ENV_PROMPT.md` rewritten from real play sessions.

### Changed (AI gameplay guide from real play)

- `ENV_PROMPT.md`'s gameplay section is now written from actual play in 160.8 (Triad, the
  sandbox test map and a custom survival map), replacing the earlier opening-only guide.
  It covers: tile axis and rotation conventions (0 right / 1 up(+ty) / 2 left / 3 down;
  ty grows north; a 2×2 block's tx,ty is its lower-left tile; drills output to any
  adjacent accepting block regardless of facing); item-flow rules (a conveyor pointing
  into a machine refuses that machine's output, while a router beside a crafter swallows
  its output and jams the line; the core accepts but never outputs; a crafter must not
  output straight into a core; raw materials such as coal, sand and water do not belong
  in the core); throughput numbers (kiln 2/s of each input at 36 power/s; mechanical
  drill 0.1/s, pneumatic 0.15/s, laser 0.214/s at 66/s; combustion generator 60/s burning
  0.5 coal/s; mender 18/s; battery-large 50000); how to size drill ratios and power
  margin (10%–50% plus batteries) and to count steady-state generators instead of rated
  output; overflow/underflow gates and sorters instead of routers, and the limit of at
  most two in a row; build/plan management (place does not walk to the site and the unit
  does not walk to a plan by itself; pause_build / resume_build / cancel_build;
  break instant:true; build1/build2 are placement placeholders and are rejected);
  starting order, per-game ore regeneration, battle notes, and water/power routing notes.
- `README.md` version mentions updated to 1.0.0.

### Versions

- `mod/mod.hjson` and the bridge `VERSION` / `/health` report `1.0.0`; `extension/package.json`
  and the `md_diag` build string report `1.0.0`.
- Includes all 0.1.3 changes (build-plan pause/resume/cancel and missing-material
  reporting, block details `/block` + `md_block`, detailed building state, per-second
  power fields, map thumbnails `md_map`, campaign `research`, camera follow, shoot and
  place fixes, port fallback 8095–8104).

## v0.1.3 — 2026-12-19

Build-plan pause/resume and waiting-state release. This also rolls in the pending place,
validation, plan-display, and shoot fixes from the previous local commit.

### Fixed (power available units and overflow-gate rotation)

- `powerGrids[].availablePerSecond`/`batteryUsedPerSecond` were derived from
  `PowerGraph.getLastPowerProduced()`, a raw per-frame value that cannot safely be converted
  with the *current* `Time.delta` (the query may run on a different frame). They are now
  derived from last-tick `producedPerSecond`/`neededPerSecond` and `satisfaction`: when demand
  exceeds generation, available is `min(needed, satisfaction * needed)` clamped to at least
  production, and `batteryUsed = max(0, available - produced)`. Therefore
  `batteryUsedPerSecond` can never exceed `neededPerSecond`; with producer 180/s and demand
  108/s it is 0 and available is 180/s.
- Added `rotationRole` (`player`/`fixed`/`internal-routing`). `overflow-gate` and
  `underflow-gate` remain `rotatable:false, lockRotation:true` in 160.8 (their class never
  sets `rotate`); their building `rotation` field is actually an internal side-routing
  bitmask that flips during operation. `rotationRole:"internal-routing"` explains why the
  value changes even though the block is not a player-rotatable facing. Existing gates in a
  load can therefore have nonzero `rotation` without `rotatable:true`.

### Fixed (startup port fallback)

- The bridge now tries **8095–8104** (previously 8095–8099). Five old Mindustry processes
  still running on 8095–8099 caused a `BindException: Address already in use` and the new
  process could not start its bridge. The failure message now names the occupied range and
  suggests closing other instances / setting `MINDUSTRY_BRIDGE_PORT`. The extension also
  scans 8095–8104; endpoint files from any port are still discovered. This is a port
  exhaustion issue, not an exception in the new building/power code.

### Added (block details interface)

- `GET /block?name=<id>` (or `tx=&ty=`) returns a block/building definition similar to the
  in-game details panel: localized `name`, `description`/`details`, `category`, `size`,
  `health`/`armor`, `requirements` cost, `power` (`use`/`usePerSecond` and
  `production`/`productionPerSecond`; battery `capacity`/`buffered`), `recipe`
  (`craftTime`, optional `inputs`, `outputs`), `fuels`, `turret.ammo`, `range`/`rangeTiles`,
  `drill` and `repair`. Examples: `mender` 18 power/s, `combustion-generator` 60/s,
  `laser-drill` 66/s.
- Extension tool `md_block(name? | tx,ty)` exposes that endpoint. It does not require a
  placed building; `md_view detailed:true` remains for the live state of placed buildings.

### Added (detailed building state) and fixed (break / 2x2 rotation)

- `GET /state?detailed=1` (extension `md_view detailed:true`) adds per-building items,
  liquids, power, runtime status and missing inputs to the existing compact snapshot. Fields
  are emitted only when relevant: `items`/`itemTotal`/`itemCapacity`,
  `liquids`/`liquidTotal`/`liquidCapacity`, `enabled`/`status`/`working`/`efficiency`/
  `progress`/`warmup`, turret `shooting`/`ammo`/`ammoTotal`/`maxAmmo`, `missing`, and
  `power` (`status`, `grid`, `use`/`usePerSecond`, `production`/`productionPerSecond`,
  `maxProduction`/`maxProductionPerSecond`, battery `storage`). Top-level `powerGrids[]`
  reports per-second `producedPerSecond` (generators only), `neededPerSecond`,
  `availablePerSecond` (including battery discharge), `batteryUsedPerSecond`,
  `balancePerSecond` (60-sample window mean), `satisfaction`, absolute `stored`/`capacity`
  and counts. The old produced/needed fields were actually per tick; they are replaced by
  explicit per-second names. `satisfaction` uses available power, so it can be 1 while
  generator production is below demand. Default `/state` remains compact and includes a
  top-level `detailed` boolean.
- Fixed `md_view detailed=true` returning `buildings: []` for large bases: the extension's
  output-size fallback used to delete the entire building list. Detailed responses now get a
  48k-character budget, preserve building details when dropping other lists, and only
  progressively truncate `buildings` (with `buildingsTruncated`/`note`) as a last resort;
  non-detailed responses keep the compact 24-item limit.
- `working` for power generators is based on actual `getPowerProduction()` (so a sandbox
  `power-source` counts as working even if its HUD `status` reads `noInput`); combustion
  generators report missing `fuel` when idle.
- Fixed non-instant `break`: it now queues a real breaking `BuildPlan` on the player unit
  (with a `buildRange` check) instead of calling `Call.beginBreak` directly with no plan, so
  the unit actually performs deconstruction. `instant:true` still finishes immediately.
- Documented/queried 2×2 rotation: the reported rotary field is the game value. Blocks such
  as `pneumatic-drill`, `graphite-press`, and `combustion-generator` are not rotatable in
  160.8 (`rotate=false`, plan rotation locked to 0), while rotatable 2×2 blocks (e.g.
  `lancer`) keep their rotation. Added `rotatable` to buildings, build plans and `/tiles`;
  `instant` placement now also uses `block.planRotation(rotation)` so it cannot report a
  fake orientation for a non-rotatable block.

### Added (map thumbnail and research)

- Bridge `GET /map.png` renders the loaded map as a PNG: terrain/walls/buildings/ores are
  colored per tile, cores/player unit/enemy units are enlarged and color-coded; the image
  has tile coordinate ticks, a title, and a legend. Optional `r`/`cx`/`cy` crop and
  `scale` 1–8 px/tile (default full map at 4 px/tile; maximum map pixel dimension 1600).
- Extension tool `md_map(cx?,cy?,r?,scale?)` returns that PNG as an image blob for the model,
  with a text/fallback description.
- Bridge `research` action researches a TechTree node by id in campaign
  (`name` or `block`): checks parent nodes/objectives, compares `requirements` with
  `finishedRequirements` and the primary core, spends the remaining cost atomically, unlocks
  the content, unlocks parent nodes, saves node progress, and fires `ResearchEvent`.
  Insufficient materials do not spend anything and return `missing`.
- `/state.research` lists the current planet tech tree's `unlocked` and `researchable`
  nodes (names, type, remaining cost, missing, ready) plus counts; non-campaign maps report
  `allUnlocked:true`.

### Added (tile diagnostics and movement notes)

- `/tiles` now returns an explicit `ore` item id for floor/overlay deposits (the type is a
  floor/overlay, so `block` is usually still `air`) and `rotation` for tiles with buildings.
- Documented and verified `place` rotation mapping: 0=right, 1=up, 2=left, 3=down
  (`ty` increases north/up). Also documented that cores accept items but do not push them
  into conveyors; use an unloader or a drill/factory feed. Triad's ore layout is regenerated
  by default ore filters on load, so use live `state.oreSummary`, not hardcoded coordinates.
- Confirmed Triad ore positions vary between `new_game` loads; `md_tiles` now reports an
  explicit `ore` field plus `rotation`, and the old fixed-coordinate ore scan was identified
  as load-specific (not a scan error).

### Added (ore readability)

- `/map.png` now uses distinct per-ore colors (copper orange, lead violet, coal light gray,
  sand pale yellow, titanium cyan, scrap lime, thorium pink) with a per-ore legend instead of
  a single "Ore / mineral" swatch.
- `/state.oreSummary` scans floor/overlay item drops, groups 8-connected same-item patches and
  reports each ore's nearest patch: center/source, nearest tile, distance, bounding box,
  tile count and total patch count. Built tiles are skipped. This gives the AI numeric ore
  locations instead of making it guess from the thumbnail.

### Added (gameplay guide)

- Extension `ENV_PROMPT.md` (injected by World `envPrompt`) now includes a compact
  Mindustry 160.8 opening guide: Triad's 500 copper / 400 lead / 200 graphite start,
  gamma's 220 HP, first wave ~360s and 180s wave spacing; copper/lead/coal/sand/titanium
  sources; graphite/silicon production and power; early block costs and turret ammo;
  campaign tech-tree research limits; a defend-core → mine → turret+ammo → expand plan;
  and how to use `md_view`/`md_tiles`/`md_act`/`md_wait` in that loop.
- Verified the guide's Triad values from the running 160.8 game and block/unit data from
  the v160.8 sources.

### Added

- `pause_build`:
  - Optional `id` (`build-<tx>-<ty>`) or `tx,ty` to pause one plan.
  - With no target, pauses all active build plans.
  - Removes plans from `unit.plans` and stores them bridge-side; the world's ConstructBuild
    half-built object and progress remain intact.
- `resume_build`:
  - Accepts `id` or `tx,ty`.
  - Validates the block, tile, build range, and re-adds the plan at the front of `unit.plans`.
  - Can recover an orphaned ConstructBuild after a bridge/game restart.
- `cancel_build`:
  - Accepts `id` or `tx,ty`.
  - Removes the active or paused plan; if the tile has a ConstructBuild half-built structure,
    it is removed too (already-spent materials are not refunded).
- `/state` now includes `buildPlans` / `buildPlanCount`:
  - `id`, `block`, `tx`/`ty`, `rotation`, `state` (`queued`/`building`/`paused`/`orphaned`),
    `paused`, `inQueue`, `resumable`, `progress`, `inRange`, `waiting`, `missing`, and
    `health`/`maxHealth` when a ConstructBuild exists.
  - `missing` is a list of `{item, need, have}` core-resource deficits estimated from the
    remaining build cost; `waiting:true` reports missing materials (or no core). Plans remain
    queued/waiting instead of being removed.
- Extension 0.1.3 exposes `pause_build`/`resume_build`, the `id` argument, and
  `state.buildPlans` documentation.

### Fixed

- Included and documented the previous pending fixes: non-instant `place` queues a
  BuildPlan, rejects internal/locked blocks, shows plans as planned blocks, and `shoot`
  turns `faceTarget` units toward the target.
- `stop` does not clear or pause build plans; `move`/`shoot`/`mine` do not clear them either
  (they may still leave the unit outside build range).
- `shoot` now rejects units without weapons immediately instead of returning `ok` with
  `unit.shooting=true`; weaponed core units such as gamma still use the normal aim/fire path.
- Camera follow during AI commands: `DesktopInput` updates the camera in the same `!locked`
  branch as player movement, so the bridge's input lock stopped the camera from following.
  `onUpdate` now lerps `Core.camera.position` to the player unit while `botControl` is active
  (same `smoothcamera` speed), covering `move`, `shoot`, and `mine`.

## v0.1.2 — 2026-12-19

Extension npm/market metadata plus a Mindustry bridge non-instant place fix.

### Changed

- `extension/package.json`:
  - `author` changed from `Coopanion contributors` to `llstarr`.
  - Added `repository`, `homepage`, and `bugs` links.
  - Added `cortico.locales` (Chinese and English display names/descriptions).
  - Version bumped to `0.1.2`; `CHANGELOG.md` added to `files`.
- Added `extension/CHANGELOG.md` with per-version sections for the npm package.
- Extension `md_diag` build string now reports `0.1.2`.
- Extension README now points npm/market users at the published package and uses
  repo-absolute links.
- `mod/mod.hjson` and bridge `/health` version bumped to `0.1.2` for the place fix.
- The mod README documents the queued place/range behavior.
- No other tool, event, or API behavior changed.

### Fixed

- Non-instant `place` now creates a `BuildPlan` and adds it to the player unit's build
  queue instead of calling `Call.beginPlace` directly. The unit now constructs the block
  itself; `unit.plans` shows the queued plan.
- `place` now refuses targets outside the unit's build range, and stops current
  movement/mining/shooting before queuing. It also re-enables building
  (`unit.updateBuilding(true)` and build mode).
- `place` now accepts only blocks available in the player's build menu: internal/placeholder
  blocks such as `build1`/`air` and non-player-placeable blocks are rejected. In campaign
  mode the block must be unlocked in the tech tree (`unlockedNowHost()`); sandbox/custom
  games follow the game's build-menu unlock rules.
- `/state` building entries and `/tiles` now show a construction plan as the target block
  with `planned: true` (plus `constructing`/`deconstructing` and `progress`) instead of
  exposing internal `build1`/`build2` names as if they were real buildings.
- `shoot` now also turns `faceTarget` units toward the target via `unit.lookAt()`. The input
  lock skips `DesktopInput.updateMovement`, which normally turns the unit while shooting; without
  this, forward-firing core units such as alpha/gamma held `unit.shooting=true` but could not
  fire unless already facing the target. Targets must still be inside the weapon's actual range.

## v0.1.1 — 2026-12-19

Patch release for Mindustry Mod Browser metadata; no gameplay/API changes.

### Changed

- `mod/mod.hjson`:
  - Added `repo: "llstarr/mindustry-fatfish-bridge"`.
  - Bumped `version` to `0.1.1`.
  - Clarified that the bridge is for Windows desktop, local single-player, and requires the
    `cortico-world-mindustry` extension.
- `extension/package.json` version bumped to `0.1.1` (code unchanged).
- README and mod README now document the Mindustry Mod Browser rules: inclusion is automatic
  through the `mindustry-mod` GitHub topic and a Release with a `.jar`; do **not** open a PR
  against `Anuken/MindustryMods`. Recommend a Release title ending in `[v160]`.
- Extension install script and API behavior unchanged.
- Bridge `/health` and extension `md_diag` build strings now report `0.1.1`.
- Added an explicit "Known limitations" section (Windows desktop only, no Android/iOS build,
  local single-player/host only, event/memory limits).

### Verified

- `mod/build.ps1` rebuilds `mod/dist/mindustry-bridge.jar` from the new source.
- Repository has no local paths or private contact details.

## v0.1.0 — 2026-12-19

First public release.

### Added

- **Mindustry Bridge** Java mod (`mod/`):
  - Loopback-only HTTP JSON server, default port 8095 (8096–8099 fallback).
  - Endpoint discovery file at `%LOCALAPPDATA%\MindustryBridge\endpoints\mindustry-<pid>.json`.
  - State snapshot: game state, wave, rules, player unit, core health/resources, team units,
    enemies, nearby buildings.
  - Actions: `move`, `stop`, `shoot`, `mine`, `place`, `break`, `pause`, `resume`, `wave`,
    `new_game`.
  - Events: `wave`, `game_over`, `world_load`, menu `state`, `core_low`, `player_dead`,
    `move_arrived`, `target_lost`, `mine_done`; bounded 400-event ring buffer.
  - All game-state access is marshalled to the game main thread with `Core.app.post`.
  - Input lock while driving the player unit (`move`/`shoot`/`mine`), released by `stop` or
    completion; no global keyboard/mouse lock.
- **Coopanion World extension** (`extension/`):
  - World id `mindustry`, package `cortico-world-mindustry`, World API 6.
  - Tools: `md_view`, `md_act`, `md_wait`, `md_tiles`, `md_maps`, `md_diag`.
  - Events: `mindustry.wave`, `mindustry.game_over`, `mindustry.world`,
    `mindustry.state`, `mindustry.attention`.
  - Automatic discovery of ports 8095–8099 plus endpoint files; configurable `baseUrl`.
  - WebUI status panel and configuration group `world:mindustry`.
- Reproducible `mod/build.ps1` (javac + jar, no Gradle), extension install script, README,
  architecture notes, security notes, CHANGELOG, AGPL-3.0-or-later license, third-party notices.

### Tested

- Mindustry Desktop 8 build 160.8 (Windows 10/11 x64, Java 25).
- Coopanion 0.2.28 (World API 6).
- Isolated Mindustry test instance: mod load, `/health`, `/state`, `/maps`, `/tiles`,
  `new_game`, `move`/`stop`, `shoot`, `mine`, `place`, `break`, `pause`/`resume`, `wave`,
  and event delivery.
- Extension exercised against a mock bridge and against the real mod instance.

### Fixed during testing

- Removed background-focus pause/resume event spam (only menu transitions are evented now).
- Suppressed the false `player_dead` event before the player's first spawn.
- Brake the player unit on move arrival/stop instead of letting it coast.

### Known limitations

- Windows only; local single-player/host only.
- Direct control of the local player's unit only; no batch RTS squad commands.
- `new_game` overwrites the current game.
- State/event APIs follow Mindustry 160.8; other game versions are untested.
