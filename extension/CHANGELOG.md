# Changelog

## 0.1.3 — 2026-12-19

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
