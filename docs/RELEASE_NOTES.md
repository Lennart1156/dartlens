# DartLens 3.2.0 release notes

Release date: 2027-01-02

Version 3.2.0 (versionCode 7) makes matches easier to finish and your statistics deeper:

- **Match summary**: when an X01 match ends, see each player's average, checkout ratio, highest checkout, 180s and shortest leg at a glance.
- **Rematch**: one button starts the same match again with the same players, rules, legs, sets and bot.
- **Hit map**: a shaded grid shows how often you hit every triple, double and single on 1 to 20, plus bull, 25 and miss.
- **Shortest leg**: the fewest darts you needed to win an X01 leg.

It also includes everything from 3.1.0 (voice caller, smart checkout, DartBot, Shanghai, best and worst doubles) and the automatic board detection, auto-fit guide ring and tracking changes from the 3.0 rebuild. The GitHub release `v3.2.0` contains the new APK `DartLens-3.2.0.apk`.

## Download

- APK asset: `DartLens-3.2.0.apk` on the GitHub release page (`v3.2.0`).
- Release URL: `https://github.com/Lennart1156/dartlens/releases/download/v3.2.0/DartLens-3.2.0.apk`.
- Site: `https://lennart1156.github.io/dartlens/` (Download button).
- SHA-256: `1d3b46459d52bb08042e455e66a0289fa07343970c7a5b4aeba26feb0ff9e785`.
- Size: 15,282,154 bytes (15.3 MB).
- Signed with APK Signature Scheme v2, same local test key as 3.0.0 and 3.1.0 (certificate SHA-256 `3b50a6c280cd660718c9378568f6656a55c1e0d3cd72fdc9dcd3ea803542e9de`). It installs over 3.0.0 or 3.1.0 and keeps matches, throws, settings and calibration profiles. The database version stays 3; no migration is needed.

## What is new

### Match summary

- When an X01 game is finished, the phone Game tab and the web Game screen show a **Match summary** table.
- For each player it lists: 3-dart average, checkout hits / attempts with percent, highest checkout, 180s and shortest leg in darts. The winner is marked.
- The numbers come from `MatchStats.compute` and `MatchStats.bestLegDarts` in the core engine, replaying the recorded throws of the finished game.
- `/api/game`, `/api/games/{id}` and the live state add `matchSummary` for finished X01 games.

### Rematch

- The finished match card has a **Rematch** button (phone and web). It starts a new game with the same `GameConfig`: players, mode, rules, double-in, legs, sets and bot level.
- The API has `POST /api/game/rematch`; the WebSocket has the `rematch` command. Guest control rules and the admin PIN apply as for other game commands.
- If the current match was not finished, it is closed before the rematch starts, so old unfinished games do not collect.
- Rematch is not limited to finished matches: the API can also restart an active match with the same setup.

### Hit map

- Each player card in the phone Stats tab and on the web Stats screen now shows a **Hit map**.
- Darts are counted from recorded turns by segment label: triple, double and single for numbers 1 to 20 in board order, plus inner bull (BULL), outer bull (25) and MISS. A live, unfinished visit counts too.
- Cells are shaded from light to dark by hit count; the numbers in the cells are the hit counts. The total equals the player's darts thrown.
- `/api/stats` adds `segments` per player: a list of `label` and `hits`.

### Shortest leg

- `MatchStats.bestLegDarts` counts the darts each player threw in every leg they won and keeps the smallest number. Bust visits count as three darts.
- `StatsEngine.career` reports `bestLegDarts` (minimum over the filtered matches, 0 when no leg was won) and `bestLegDarts` is shown on player cards and in the match summary.
- Only X01 legs count. Other modes report 0.

## Verification

Checks run for this release:

- `:core:test`: 87 tests, 0 failures, 0 skipped (13 classes). New class `FeatureV32Test` (3 tests): shortest won leg, segment hit counts including a live unfinished visit, and finished-game X01 summary numbers with a fresh rematch state.
- `node scripts/web-test.mjs`: 17 tests, all pass. The new test checks `segmentMatrix`, hit map rendering, the summary hook, the rematch action and the 3.2.0 version string.
- `:app:compileDebugKotlin`: passes.
- `:app:assembleRelease`: signed release APK built. `apksigner verify` reports APK Signature Scheme v2 with certificate SHA-256 `3b50a6c280cd660718c9378568f6656a55c1e0d3cd72fdc9dcd3ea803542e9de`. `aapt2 dump badging` reports `versionCode='7'`, `versionName='3.2.0'`, package `dev.dartlens`. The APK contains the updated web assets and the new classes.
- Scanner benchmark: not rerun. No scanner code changed in 3.2.0. The numbers in `benchmarks/latest.json` and `docs/BENCHMARK.md` remain the measured values from the 3.0 rebuild (all synthetic frames).

## Limits and what is not verified

- **No real phone, camera or browser was available.** The match summary table, Rematch buttons, hit map grid and shortest-leg lines on the phone and web were not viewed. Their layout and touch behaviour are untested.
- **Rematch was not run on a device or in a real browser session.** It is covered by code review, the core fresh-state test and the web tests only.
- **The new statistics were not checked against hand-played real matches.** The JVM tests use short synthetic X01 games with known throws.
- **Installation over 3.1.0 was not run on a phone.** The database version is unchanged, so no migration is expected to run.
- **All scanner accuracy numbers are synthetic** and come from the software renderer, not from real boards or cameras.
- Version 1.0.0 was installed and run on a phone by the user. Versions 1.0.1 to 1.0.3, 3.0.0, 3.1.0 and 3.2.0 have not been run on a device.

## Upgrade notes

- Install `DartLens-3.2.0.apk` over 3.0.0 or 3.1.0 with the same signing key. Your matches, throws, calibrations and settings are kept; the database stays at version 3.
- Backups made by 3.2.0 have version `3.2.0`. Matches recorded before 3.2.0 also get the hit map, shortest leg, match summary and rematch because those numbers are computed from the stored throws when read.
- Voice caller stays off until you turn it on in Settings.
