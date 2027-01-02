# DartLens user guide

Version 3.0.0. DartLens scans darts with the phone camera, scores them and hosts a live scoreboard on your Wi-Fi.

## 1. Install

1. Copy `DartLens-3.0.0.apk` to an Android phone (Android 8.0 or newer) or run `adb install -r DartLens-3.0.0.apk`.
2. Open DartLens and allow **Camera** and **Notifications**.
3. Keep the phone plugged in and mounted so that it sees the whole board.

## 2. Phone app tour

Five tabs at the bottom: **Home**, **Scan**, **Game**, **Stats**, **Settings**. Diagnostics and Network open from Home or Settings and have a Back button.

### Home (dashboard)

- **Quick Start**: start 501, 301, 701, 1001, custom X01, Cricket, Count Up, Around the Clock, Bob's 27, Practice mode or Checkout Practice.
- **Resume previous match** when a match is unfinished.
- **Scanner health**: a clear OK / Check / Off indicator with the reason (calibration quality, camera moved, self-test, background ready).
- Widgets: camera preview, calibration status, server status and connected devices, recent matches, player statistics, average score, highest checkout, recent performance.
- **Customise widgets** (edit mode): hide or show each widget and move it up or down. The layout is saved.

### Scan

- Camera preview with an overlay for detected darts, candidate darts, manual points and the framing guide. The framing ring is red until the camera position is good, then green.
- **Auto-calibrate**: finds the board outline, centre, rings, segments and orientation, shows the detected geometry on the live feed and reports a quality score. Confirm or discard. Low confidence asks for manual correction instead of applying a bad calibration.
- **Manual 5-point calibration**: tap bull, D20, D6, D3 and D11 on the preview.
- **Lens distortion**: sliders for Brown k1 and k2. Distortion is manual only; there is no automatic estimate.
- **Needs review**: darts with low confidence are listed with score, confidence and boundary distance. Choose **Accept**, **Correct** (enter the real score) or **Reject**.
- **Remove a dart**: darts leaving the board are tracked and removed automatically; a dart hidden behind another dart is reported when it becomes visible and marked as recovered.
- **Profiles**: save several calibration profiles and switch between them. A camera movement check warns when the phone moved and needs recalibration.

### Game

- Start a match with 1 to 4 players, custom names, custom starting score for Custom X01, double-in, double-out, master-out, and legs / sets to win.
- Scoreboard for every mode, Cricket marks, checkout suggestions, active player highlight, animated score changes and optional sounds.
- Controls: **Undo**, **Redo**, **Correct** last throw, **End match**, and a manual keypad (single, double, triple, bull, miss) that works with the camera off.
- Practice mode: Around the Clock, target doubles, target triples, bullseye, random target; Checkout Practice; Bob's 27. Progress and accuracy are recorded per drill.

### Stats

- Filters: date range, game mode, player, match. A second player can be selected for **Compare**.
- Career cards: matches, darts, three-dart average, first-nine average, checkout percentage, highest checkout, 180s, 140+, 100+, win rate, double accuracy.
- Charts: scoring distribution bars and performance history line charts, built from recorded throws only.
- **History**: all matches with mode, players, result and date; open a match to see its throws.

### Diagnostics

Camera FPS, processing FPS, detection latency, resolution, CPU and memory use, thermal status, detection confidence, calibration status and dropped frames, a live performance graph, **Scanner self-test**, and **Export / Share log**.

### Network

Start or stop the LAN server, show the join URL and QR code, see connected devices, set guest permission (score or view only), remove a device, and use host controls with an optional admin PIN.

### Settings

- Appearance: theme (System, Light, Dark), accent colour (six choices, red default), interface density (Compact, Comfortable), animations on/off, sounds on/off.
- Camera and scanner: camera (back / front), processing width (480 / 640 / 800 px), scanner sensitivity, auto-accept confidence threshold, boundary guard, camera movement check, keep screen on, framing guide.
- Network: port and admin PIN.
- Privacy: data retained on the phone only, nothing sent to any server.
- **Backup and restore**: export a full backup file (calibrations, matches, throws, devices, settings where applicable) or copy the backup JSON to the clipboard; restore from a file or pasted JSON.
- Tools: scanner self-test and diagnostics.

## 3. Calibration

1. Mount the phone so it sees the whole board.
2. On **Scan**, press **Start camera**. Move the phone until the framing ring is green.
3. Press **Auto-calibrate**. The detected outline, rings and spokes are drawn over the camera feed. Check the quality score: above 0.55 is OK, below that use manual correction.
4. Press **Confirm**. If the board is detected badly, press **Discard** and calibrate by tapping bull, D20, D6, D3, D11.
5. If you use a wide-angle or macro lens and darts near the board edge look shifted, adjust k1 (and k2) in the distortion sliders until test darts land right.
6. If the phone moves, the app pauses scoring, shows a warning and asks to recalibrate or restore the view.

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

Legs and sets: set how many legs win a set and how many sets win the match. Turn order, bust detection, undo, redo, correction and resume are handled for all modes.

## 6. Statistics

Only recorded matches and throws are counted. Filters (date, mode, player, match) apply to every card and chart. First-nine average uses the first three visits of each leg. Checkout percentage counts successful checkout visits against visits that started on a finishable score. Double accuracy counts double hits against double attempts. Player comparison shows two players side by side for the chosen filter.

## 7. LAN website

1. On the phone, start the server (Home, Network, or Settings).
2. On another phone, tablet or PC in the same Wi-Fi, scan the QR code on the phone or open the shown URL (for example `http://192.168.1.20:8080`). No app is needed.
3. Enter a player name to join. Guests can be allowed to score or only to view; the host can change this per device, or remove a device.
4. The scoreboard updates in real time over WebSocket. If the connection drops, the page reconnects automatically and shows a connection quality indicator.
5. The web app offers Live (camera snapshot with overlay, game and keypad), Scoreboard, History, Stats, Calibration, Devices, Diagnostics, Benchmark and Settings.

Host controls need the admin PIN if one is set. Clear error messages tell you when the server is off, the PIN is wrong, the device was removed or the connection is lost.

## 8. Troubleshooting

- **No camera picture**: close other camera apps, check the Camera permission, restart the Scan tab.
- **Framing ring stays red**: the board is cut off or too small. Move the phone back or tilt it.
- **Calibration quality low**: avoid reflections, make sure the whole board is visible, use manual 5-point calibration.
- **Darts land in the wrong bed**: recalibrate, check the distortion sliders with darts on known numbers, or correct the throw by hand (Correction is remembered in history).
- **Scores missing**: look in **Needs review**; the dart may be waiting because of low confidence.
- **Other device cannot connect**: both devices must be in the same Wi-Fi; a guest network may block device-to-device traffic.
- **App gets warm**: lower processing width to 480 px or 640 px; the app uses adaptive processing and never lowers accuracy settings silently.

## 9. Privacy

Everything stays on the phone: camera frames are processed in memory and never uploaded; the database is a local Room database; the web server only runs on your local network while you start it. No cloud, no ads, no analytics, no CDN. Backup files are written only where you choose to save them.
