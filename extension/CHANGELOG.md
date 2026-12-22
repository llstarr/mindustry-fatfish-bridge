# Changelog

## 1.0.0 — 2026-12-22

- First stable release; version aligned with the 1.0.0 Mindustry Bridge mod.
- `ENV_PROMPT.md` gameplay guide rewritten from real play sessions: coordinate/rotation
  conventions, item-flow rules (conveyor direction vs. machine output, a router beside a
  crafter jams the line, the core accepts but never outputs, raw materials do not go into
  the core), throughput numbers (kiln, drills, generators, mender), drill ratios and
  power margin, overflow-gate vs. router fork rules, build-plan management, battle and
  water/power notes.
- `md_diag` build string now reports `1.0.0`.
- Mod requires Mindustry Bridge 1.0.0.
- Rolls up all 0.1.3 changes (`pause_build`/`resume_build`/`cancel_build`, `buildPlans`,
  `md_block`, detailed `md_view`/per-second `powerGrids`, `md_map`, `research`, camera follow).

## 0.1.3 — 2026-12-19

- Fixed `powerGrids[].availablePerSecond`/`batteryUsedPerSecond`: they are derived from
  last-tick produced/needed and `satisfaction` instead of raw `getLastPowerProduced()` plus
  the current frame delta. Available is clamped to demand, and battery use can no longer
  exceed demand (previously a high-FPS query could report battery use > needed).
- Added `rotationRole` to block/building details: `player` for rotatable blocks, `fixed` for
  non-rotatable ones, and `internal-routing` for `overflow-gate`/`underflow-gate`. Their
  `rotation` field is an internal routing bitmask that can change during operation; it is
  not a player-facing orientation, so `rotatable:false, lockRotation:true` is correct.
- Automatic bridge discovery now scans ports 8095–8104 (was 8095–8099), so a new Mindustry
  instance can be found when old instances still hold the legacy five ports. Health checks
  of all endpoint candidates run in parallel so stale bridges no longer serialize timeouts.
- Added `md_block(name? | tx,ty)` tool for block/building definition details from
  `/block`: localized name/description, cost, power use/production per second, recipe,
  fuels, turret ammo/range, size, drill and repair fields (e.g. mender 18/s,
  combustion-generator 60/s, laser-drill 66/s).
- `md_view` gains `detailed:true`, requesting `/state?detailed=1`: per-building items/liquids/
  power/runtime status/missing inputs and turret shooting/ammo, plus top-level `powerGrids`.
  Detailed mode keeps up to 64 buildings (units/enemies remain capped at 24 unless `full:true`);
  default remains compact.
- Fixed detailed `md_view` returning an empty `buildings` array when the response exceeded
  the normal output budget; detailed now allows up to 48k chars, preserves buildings when
  dropping other lists, and only truncates buildings progressively (with a note) if still
  too large.
- Power units are now explicit per-second fields on `powerGrids`: `producedPerSecond`,
  `neededPerSecond`, `availablePerSecond`, `batteryUsedPerSecond`, `balancePerSecond`.
  They replace the old per-tick `produced`/`needed`/`balance`; `satisfaction` includes
  battery discharge and `balancePerSecond` is a window mean. Per-building `power` now also
  exposes `usePerSecond`/`productionPerSecond`/`maxProductionPerSecond`.
- Fixed bridge non-instant `break` by queueing a real breaking `BuildPlan` (range-checked), so
  the player unit actually demolishes; `instant:true` still works.
- Added `rotatable` to buildings/buildPlans/tiles. `pneumatic-drill`, `graphite-press`, and
  `combustion-generator` are non-rotatable in 160.8 (rotation 0 is correct); rotatable 2×2
  blocks such as `lancer` preserve the passed rotation. Instant placement now respects
  `planRotation` too.
- `md_map` now renders distinct colors for copper/lead/coal/sand/titanium/scrap/thorium
  with per-ore legend entries.
- `md_view` exposes `state.oreSummary`: nearest patch ranges/distances per ore, with
  center/source and patch counts.
- `md_tiles` exposes an explicit `ore` field and `rotation` for built blocks, making
  conveyor direction/ore checks unambiguous; environment prompt documents 0=right/1=up/2=left/3=down and that core output needs an unloader or drill feed.
- Environment prompt/state docs note that Triad ore positions regenerate on each new game;
  use live `state.oreSummary` rather than fixed coordinates.
- Added `md_map` tool: fetches `/map.png` as an image blob, with optional crop center/radius
  and scale; coordinates and legend are rendered in the image.
- Added `research` action for campaign TechTree research (`name`/`block`); `/state.research`
  lists researchable and unlocked nodes, costs and missing materials.
- `ENV_PROMPT.md` now includes a compact Mindustry 160.8 opening guide (Triad starting
  resources/wave timing, early recipes and costs, turret ammo, tech-tree research limits,
  and a defend-core/mine/turret/expand sequence). It is still injected as the World
  `envPrompt`.
- Added `pause_build`, `resume_build`, and `cancel_build` actions, plus the `id` argument
  (`build-<tx>-<ty>`); `pause_build` without id/tx/ty pauses all plans. `cancel_build` removes
  the plan and, if present, the ConstructBuild half-built structure.
- `md_view` exposes `state.buildPlans` with paused/orphaned plans, progress, range,
  `waiting`, and `missing` (`{item, need, have}`) resource deficits.
- Documented that `stop` does not pause/clear plans and that `pause`/`resume` affect game
  time, not the build queue.
- Documented that `shoot` on a unit without weapons now errors instead of returning `ok`.
- Bridge now keeps the camera following the player unit during AI `move`/`shoot`/`mine`
  commands even while the input lock is active.
- `md_diag` build string now reports `0.1.3`.
- Mod requires Mindustry Bridge 0.1.3 for the new actions and state fields.

## 0.1.2 — 2026-12-19

- Package metadata prepared for npm and the Coopanion extension market: author `llstarr`,
  repository/homepage/bugs links, `cortico.locales` for Chinese and English, and a
  package-level changelog.
- Added `CHANGELOG.md` to the published files.
- `md_diag` build string now reports `0.1.2`.
- No tool, event, or API behavior changed.

## 0.1.1 — 2026-12-19

- Bumped the extension package to `0.1.1` and the `md_diag` build string to `0.1.1`.
- Documentation updates for Mindustry Mod Browser and release metadata.
- No tool, event, or API behavior changed.

## 0.1.0 — 2026-12-19

- First release of the `cortico-world-mindustry` World extension (World API 6).
- Tools: `md_view`, `md_act`, `md_wait`, `md_tiles`, `md_maps`, `md_diag`.
- Events: `mindustry.wave`, `mindustry.game_over`, `mindustry.world`,
  `mindustry.state`, `mindustry.attention`.
- Status panel and configuration group `world:mindustry`.
- Local bridge to the `mindustry-bridge` Java mod (Mindustry 160.8).
