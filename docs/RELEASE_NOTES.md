# DartLens 3.1.0 release notes

Release date: 2027-01-02

Version 3.1.0 (versionCode 6) adds features that players know from other dart scoring apps, built into DartLens:

- a referee **voice caller**
- **smart checkout** with up to three routes, a favourite double and a checkout table (2 to 170)
- a **DartBot** opponent for X01
- the party mode **Shanghai**
- **best and worst doubles** statistics

It also includes the automatic board detection, auto-fit guide ring and tracking changes that were finished after 3.0.0 and were not published before. The GitHub release `v3.1.0` contains the new APK `DartLens-3.1.0.apk`.

## Download

- APK asset: `DartLens-3.1.0.apk` on the GitHub release page (`v3.1.0`).
- Site copy: `https://lennart1156.github.io/dartlens/` (Download button) and `https://github.com/Lennart1156/dartlens/releases/download/v3.1.0/DartLens-3.1.0.apk`.
- SHA-256: `33fd84102f9bbc862ea575eb4b208d98a47007dabb949fdb4119db20f8741546`.
- Size: 15,264,562 bytes (15.3 MB).
- Signed with APK Signature Scheme v2, same local test key as 3.0.0 (certificate SHA-256 `3b50a6c280cd660718c9378568f6656a55c1e0d3cd72fdc9dcd3ea803542e9de`). It installs over 3.0.0 and keeps matches, throws, settings and calibration profiles (Room migration 2 to 3 adds the bot columns to games).

## What is new

### Voice caller

- Switch **Voice caller** on in Settings (phone or LAN website). It uses the Android text-to-speech engine on the phone and the browser speech voice on the web app.
- After each completed turn it speaks the result: the three-dart score total, 180, 140, 100, no score, bust, checkout, and game shot for a leg, set or match.
- The phrase rules are in `DartCaller` (Kotlin) and `callerLine` (`web-core.js`), covered by tests.
- Off by default. The setting is stored, sent in `/api/settings` and snapshot, and kept in backups.

### Smart checkout

- The checkout hint shows up to three valid routes for the finish rule (double-out, master-out, straight-out), for example `T20 S20 D16`, with alternatives.
- Set a **Favourite checkout double** in Settings (none, D1 to D20, or bull). Routes that can finish on that double are shown first.
- **Checkout table (2-170)** opens in the phone Game tab and on the web Game screen. It lists the best route for every score; scores that cannot be finished in three darts (bogeys and 1) show no route.
- The `/api/game` response adds `checkoutRoutes` and `checkoutTable`; `/api/checkout` uses the favourite double.

### DartBot opponent

- In Quick Start (phone) or the new-game form (web), pick an X01 mode and turn on **Play against a bot**. Choose a level from 40 to 100 (3-dart average).
- DartBot is added as the last player and throws its whole visit at once after the human turn. It uses real checkout routes when a finish exists, aims at triple 20 otherwise, and follows double-in, double-out and master-out.
- Its darts are deterministic from the game state, so undo, redo, correction and match replay rebuild the same turns. Bot throws are not stored as rows.
- Calibration in the test suite (9 legs, human always misses): level 50 averages 57.8 and level 100 averages 103.3. The model aims above the label to make up for busts and missed doubles, so the levels are approximate. These are synthetic model numbers.

### Shanghai

- Rounds 1 to 20, three darts at the round number. Singles, doubles and triples score.
- Hit a single, double and triple of the round number in one visit to win at once (Shanghai!).
- If nobody wins early, the highest total after round 20 wins.
- Available in the phone mode list and on the web. The stats filter and history store it as `SHANGHAI`.

### Best and worst doubles

- The career statistics now count double attempts and hits for each target: D1 to D20 and bull.
- The phone Stats tab and the web Stats screen list your best and worst three doubles (targets with at least two attempts are preferred, otherwise the available targets are shown).
- `/api/stats` adds `doubleTargets` with target, label, attempts, hits and percent.

### Included from the unpublished 3.0.0 rebuild

- Automatic board detection: the board is found anywhere in the view and applied after two matching frames; re-acquired after a camera move.
- Auto-fit guide ring that moves and scales with the detected board and turns green when the board is usable.
- Tracking improvements: adaptive tip smoothing, short-loss track keeping, close darts tracked separately, pull-out from a cluster removes only that dart.

## Verification

Checks run for this release:

- `:core:test`: 84 tests, 0 failures, 0 skipped. New class `FeatureV31Test` (12 tests).
- `node scripts/web-test.mjs`: 16 tests, all pass.
- `:app:compileDebugKotlin`: passes.
- `:app:assembleRelease`: signed release APK built. `apksigner verify` reports APK Signature Scheme v2 with certificate SHA-256 `3b50a6c280cd660718c9378568f6656a55c1e0d3cd72fdc9dcd3ea803542e9de`. `aapt2 dump badging` reports `versionCode='6'`, `versionName='3.1.0'`, package `dev.dartlens`. The APK contains the updated web assets.
- Scanner benchmark: not rerun. No scanner code changed in 3.1.0. The numbers in `benchmarks/latest.json` and `docs/BENCHMARK.md` remain the measured values from the 3.0 rebuild (all synthetic frames).

## Limits and what is not verified

- **No real phone, camera or browser was available.** The new settings, checkout routes and table, bot controls, Shanghai screen parts and doubles lines were not viewed. Their layout and touch behaviour are untested.
- **The voice caller was not heard.** Android TextToSpeech (engine, language, voice availability, callbacks) and browser speech synthesis were not run on a device or browser. A phone without a speech engine says nothing; the switch then has no effect.
- **DartBot was not played on a device.** Its averages come from the JVM engine test on synthetic turns. It is not a model of a real player and it does not use camera input; the human still throws and scans their own darts.
- **The Room migration 2 to 3 was not run on a phone.** It was compiled and checked by code review only.
- **All scanner accuracy numbers are synthetic** and come from the software renderer, not from real boards or cameras. Real-world camera behaviour under glare, motion blur and room light is still unknown.
- Version 1.0.0 was installed and run on a phone by the user. Versions 1.0.1 to 1.0.3, 3.0.0 and 3.1.0 have not been run on a device.

## Upgrade notes

- Install `DartLens-3.1.0.apk` over an older build with the same signing key. Your matches, throws, calibrations and settings are kept; the database is migrated from version 2 to 3.
- Backups made by 3.1.0 have version `3.1.0` and include the new settings and bot game fields. Older 3.1.0 backups can be restored by 3.1.0.
- Voice caller is off after the update. Turn it on in Settings.
