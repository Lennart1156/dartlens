# DartLens user guide

Version 3.2.0. DartLens scans darts with the phone camera, scores them and hosts a live scoreboard on your Wi-Fi.

## 1. Install

1. Copy `DartLens-3.2.0.apk` to an Android phone (Android 8.0 or newer) or run `adb install -r DartLens-3.2.0.apk`. It installs over an older DartLens build with the same signing key and keeps your matches, calibrations and settings.
2. Open DartLens and allow **Camera** and **Notifications**.
3. Keep the phone plugged in and mounted so that it sees the whole board.

## 2. Phone app tour

Five tabs at the bottom: **Home**, **Scan**, **Game**, **Stats**, **Settings**. Diagnostics and Network open from Home or Settings and have a Back button.

### New in 3.2.0

- **Match summary**: when an X01 match ends, the Game tab shows each player's 3-dart average, checkout ratio, highest checkout, 180s and shortest leg in darts. The web Game screen shows the same table, and `/api/games/{id}` adds `matchSummary` for finished X01 games.
- **Rematch**: the finished match card has a **Rematch** button. It starts a new match with the same players, mode, rules, legs, sets and bot. The web app has the same button, the API has `POST /api/game/rematch`, and the WebSocket has the `rematch` command. An unfinished match is closed before the rematch starts.
- **Hit map**: player cards in Stats add a grid of darts by target: triples, doubles and singles for every number 1 to 20, plus bull, 25 and miss. Darker cells mean more hits. `/api/stats` adds `segments` per player.
- **Shortest leg**: the fewest darts you needed to win an X01 leg. Player cards show it, `/api/stats` adds `bestLegDarts`, and the match summary shows it per player.

### New in 3.1.0

- **Voice caller**: Settings, **Voice caller**. The phone speaks each completed turn (score, 180, no score, bust, checkout and game shot for leg, set and match) with its text-to-speech voice. The LAN website has the same switch under Settings and uses the browser speech voice. If the phone has no speech engine or the voice is off, nothing is said.
- **DartBot opponent**: in Quick Start (phone) or the new game form (web) pick an X01 mode and switch on **Play against a bot**. Choose a level from 40 to 100 (3-dart average). DartBot is added as the last player, throws its visit at once and plays double-in and double-out like a human. Undo, redo and correction replay the bot turns the same way every time.
- **Smart checkout**: the checkout hint shows up to three routes. In Settings choose a **Favourite checkout double** (for example D16); the hints use it first when it is reachable. **Checkout table (2-170)** opens the full table in the Game tab and on the web Game screen.
- **Shanghai**: new party mode on the phone and web. Rounds 1 to 20, three darts at the round number; singles, doubles and triples score. A single, double and triple of the round number in one visit wins at once; after round 20 the highest score wins.
- **Best and worst doubles**: the Stats tab and web player cards list doubles by target (D1 to D20 and bull) with hit rates, and show your best and worst three. Double attempts with at least two tries are preferred.

### Home (dashboard)

- **Quick Start**: start 501, 301, 701, 1001, custom X01, Cricket, Count Up, Around the Clock, Bob's 27, Practice mode or Checkout Practice.
- **Resume previous match** when a match is unfinished.
- **Scanner health**: a clear OK / Check / Off indicator with the reason (calibration quality, camera moved, self-test, background ready).
- Widgets: camera preview, calibration status, server status and connected devices, recent matches, player statistics, average score, highest checkout, recent performance.
- **Customise widgets** (edit mode): hide or show each widget and move it up or down. The layout is saved.

### Scan

- Camera preview with an overlay for detected darts, candidate darts, manual points and the auto-fit guide ring. The ring follows the detected board (moves and scales with it) and is red only while the board is too small, cut off or outside the view; it turns green as soon as the board is usable.
- **Automatic board detect**: on by default (Settings, **Automatic board detect and auto-fit**). Point the camera at the board; it does not need to be centred. The board is found, the ring fits it and the calibration is applied after two matching frames (quality 0.65 or higher). A weaker but usable detection (0.55 to 0.65) is shown as a card that you can confirm; one frame never applies. A manual Auto-calibrate candidate is never overwritten by auto-detect.
- **Auto-calibrate**: runs one explicit scan of the board outline, centre, rings, segments and orientation, shows the detected geometry on the live feed and reports a quality score. Confirm or discard. Low confidence asks for manual correction instead of applying a bad calibration.
- **Manual 5-point calibration**: tap bull, D20, D6, D3 and D11 on the preview.
- **Lens distortion**: sliders for Brown k1 and k2. Distortion is manual only; there is no automatic estimate.
- **Needs review**: darts with low confidence are listed with score, confidence and boundary distance. Choose **Accept**, **Correct** (enter the real score) or **Reject**.
- **Tracking**: a resting dart settles quickly, then stays still (low jitter). A dart that disappears for a few frames keeps its track. Two darts in neighbouring beds (for example S20 and S1) are tracked separately. A dart hidden behind another dart is reported when it becomes visible and marked as recovered.
- **Remove a dart**: darts leaving the board are tracked and removed automatically. When one dart is pulled out of an overlapping cluster, only that dart is removed; the remaining darts stay tracked and scored.
- **Profiles**: save several calibration profiles and switch between them. A camera movement check pauses scoring when the phone moved; the guide ring turns red and the app looks for the board again in the background. When the board is found again (after about 1 s of steady view), the new calibration is applied automatically. A manual Auto-calibrate candidate is left alone.

### Game

- Start a match with 1 to 4 players, custom names, custom starting score for Custom X01, double-in, double-out, master-out, and legs / sets to win.
- **DartBot**: in Quick Start pick an X01 mode, switch on **Play against a bot** and choose a level (40 to 100 average). DartBot is added as the last player and throws its whole visit after yours. Undo, redo and correction replay the same bot turns.
- Scoreboard for every mode, Cricket marks, up to three checkout routes (favourite double first), an expandable **Checkout table (2-170)**, active player highlight, animated score changes and optional sounds.
- When an X01 match ends, a **Match summary** lists average, checkout ratio, highest checkout, 180s and shortest leg for each player, with a **Rematch** button next to **Close and start new**.
- Controls: **Undo**, **Redo**, **Correct** last throw, **End match**, and a manual keypad (single, double, triple, bull, miss) that works with the camera off.
- Practice mode: Around the Clock, target doubles, target triples, bullseye, random target; Checkout Practice; Bob's 27. Progress and accuracy are recorded per drill.

### Stats

- Filters: date range, game mode, player, match. A second player can be selected for **Compare**.
- Career cards: matches, darts, three-dart average, first-nine average, checkout percentage, highest checkout, 180s, 140+, 100+, win rate, double accuracy, **best / worst doubles** by target (D1 to D20 and bull), **shortest leg** in darts and a **hit map** (darts by triple, double and single for each number).
- Charts: scoring distribution bars and performance history line charts, built from recorded throws only.
- **History**: all matches with mode, players, result and date; open a match to see its throws.

### Diagnostics

Camera FPS, processing FPS, detection latency, resolution, CPU and memory use, thermal status, detection confidence, calibration status and dropped frames, a live performance graph, **Scanner self-test**, and **Export / Share log**.

### Network

Start or stop the LAN server, show the join URL and QR code, see connected devices, set guest permission (score or view only), remove a device, and use host controls with an optional admin PIN.

### Settings

- Appearance and feedback: theme (System, Light, Dark), accent colour (six choices, red default), interface density (Compact, Comfortable), animations on/off, sounds on/off, **Voice caller** on/off (off by default).
- Game: **Favourite checkout double** (None, D1 to D20, Bull). Checkout routes that finish on it are shown first.
- Camera and scanner: camera (back / front), processing width (480 / 640 / 800 px), scanner sensitivity, auto-accept confidence threshold, boundary guard, camera movement check, keep screen on, camera guide ring (auto-fit), automatic board detect and auto-fit.
- Network: port and admin PIN.
- Privacy: data retained on the phone only, nothing sent to any server.
- **Backup and restore**: export a full backup file (calibrations, matches, throws, devices, settings where applicable) or copy the backup JSON to the clipboard; restore from a file or pasted JSON.
- Tools: scanner self-test and diagnostics.

## 3. Calibration

1. Mount the phone so it sees the whole board. It does not have to be centred in the picture.
2. On **Scan**, press **Start camera**. The guide ring fits itself to the detected board and turns green when the board is usable. Move the phone back if the ring stays red (`Move the camera back` / `Move the camera closer`).
3. With **Automatic board detect** on (default), the board is calibrated automatically after two matching frames. No centring and no button press are needed. When the camera is moved later, the app pauses scoring and looks for the board again automatically.
4. To check the fit yourself, press **Auto-calibrate**: the detected outline, rings and spokes are drawn over the camera feed. Check the quality score: above 0.55 is OK, below that use manual correction. Press **Confirm**, or **Discard** and calibrate by tapping bull, D20, D6, D3, D11.
5. If you use a wide-angle or macro lens and darts near the board edge look shifted, adjust k1 (and k2) in the distortion sliders until test darts land right.
6. If the phone moves, the app pauses scoring, shows a warning and looks for the board again. Restore the view or wait for the automatic calibration; a manual calibration is still available.

## 4. Scanning and the review flow

- A dart is confirmed only after it holds still for several frames. Shadows, flicker, noise and moving hands are rejected.
- Each detection has a confidence value built from four parts: detection confidence, tip confidence, calibration confidence and score confidence.
- If confidence is below your threshold, or the dart is near a wire, or calibration is weak or moved, the dart goes to **Needs review**. It is never scored silently.
- Overlapping darts that form one silhouette are separated into tips where possible; they are marked occluded and get a lower confidence. If two tips are very close the cluster may be reported as one dart: correct it by hand.
- A dart that was hidden behind another dart is reported as recovered when the front dart is removed and is never auto-accepted.

## 5. Games and rules

| Mode | Rules |
| --- | --- |
| 501 / 301 / 701 / 1001 / Custom | Count down from the start score. Default double out; double-in and master-out optional. Going below 2 (or below 0 with master-out) or reaching 0 without the right finishing ring is a bust and the visit score is restored. |
| Cricket | Close 20, 19, 18, 17, 16, 15 and bull. Marks: single one, double two, triple three. After closing, further hits score points until all opponents close it. |
| Count Up | Fixed number of rounds; highest total wins. |
| Around the Clock | Hit 1 to 20 in order, bull last (optional). |
| Bob's 27 | Start on 27. Each visit goes for D1, D2 ... D20; hits add their value, a miss loses 27. |
| Practice | Around the Clock, target doubles, target triples, bullseye, random target. Hits and accuracy per drill are saved. |
| Checkout Practice | Random or chosen 3-dart finishes; checks against the checkout table with double-out rules. |
| Shanghai | Rounds 1 to 20, three darts at the round number; singles, doubles and triples score. A single, double and triple of the round number in one visit wins at once. Otherwise the highest total after round 20 wins. |

Legs and sets: set how many legs win a set and how many sets win the match. Turn order, bust detection, undo, redo, correction and resume are handled for all modes.

## 6. Statistics

Only recorded matches and throws are counted. Filters (date, mode, player, match) apply to every card and chart. First-nine average uses the first three visits of each leg. Checkout percentage counts successful checkout visits against visits that started on a finishable score. Double accuracy counts double hits against double attempts. Best and worst doubles list the three strongest and three weakest double targets (at least two attempts preferred). Player comparison shows two players side by side for the chosen filter.

## 7. LAN website

1. On the phone, start the server (Home, Network, or Settings).
2. On another phone, tablet or PC in the same Wi-Fi, scan the QR code on the phone or open the shown URL (for example `http://192.168.1.20:8080`). No app is needed.
3. Enter a player name to join. Guests can be allowed to score or only to view; the host can change this per device, or remove a device.
4. The scoreboard updates in real time over WebSocket. If the connection drops, the page reconnects automatically and shows a connection quality indicator.
5. The web app offers Live (camera snapshot with overlay, game and keypad), Scoreboard, History, Stats, Calibration, Devices, Diagnostics, Benchmark and Settings. The Game tab has the three checkout routes, the checkout table, the bot option for new X01 games, Shanghai and (when an X01 match ends) the match summary with **Rematch**; Stats shows best and worst doubles, the shortest leg and the hit map. Settings has **Voice caller** (uses the browser speech voice) and **Favourite checkout double**.

Host controls need the admin PIN if one is set. Clear error messages tell you when the server is off, the PIN is wrong, the device was removed or the connection is lost.

## 8. Troubleshooting

- **No camera picture**: close other camera apps, check the Camera permission, restart the Scan tab.
- **Guide ring stays red**: the board is cut off, too small or outside the view. The message under the ring tells you which way to move the phone.
- **Board not found automatically**: check that the whole outer double ring is visible and not washed out by light; the ring must be red and green in the picture. Use **Auto-calibrate** once, or place the five markers by hand.
- **Dart pulled out of a cluster is not removed**: keep the camera steady and make sure nothing covers the spot; correction by hand is always possible. Pull-out removal is tested with three overlapping darts.
- **Calibration quality low**: avoid reflections, make sure the whole board is visible, use manual 5-point calibration.
- **Darts land in the wrong bed**: recalibrate, check the distortion sliders with darts on known numbers, or correct the throw by hand (Correction is remembered in history).
- **Scores missing**: look in **Needs review**; the dart may be waiting because of low confidence.
- **Voice caller is silent**: check that **Voice caller** is on, the phone has a text-to-speech engine and the media volume is up. On the web, the browser must support speech synthesis and the host must enable the setting.
- **Other device cannot connect**: both devices must be in the same Wi-Fi; a guest network may block device-to-device traffic.
- **App gets warm**: lower processing width to 480 px or 640 px; the app uses adaptive processing and never lowers accuracy settings silently.

## 9. Privacy

Everything stays on the phone: camera frames are processed in memory and never uploaded; the database is a local Room database; the web server only runs on your local network while you start it. No cloud, no ads, no analytics, no CDN. Backup files are written only where you choose to save them.
