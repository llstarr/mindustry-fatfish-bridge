# Changelog

## v0.1.2 — 2026-12-19

Extension npm/market metadata release. The Mindustry mod stays at 0.1.1.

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
- No tool, event, or API behavior changed.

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
