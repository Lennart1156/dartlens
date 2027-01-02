# DartLens user guide

## 1. Install

1. Copy `dist/DartLens-1.0.3.apk` to the phone or run `adb install -r dist/DartLens-1.0.3.apk`.
2. Open **DartLens**. The phone must run Android 8.0 (API 26) or newer.
3. Allow **Camera** and **Notifications** when asked. Without Camera the scanner cannot work, but manual scoring and the LAN website still work.

## 2. Phone app tour

The app has four tabs:

- **Scan**: LAN server button, camera button, LAN URL and QR code, live preview with the red/green camera position ring and dart overlay, calibration wizard status, calibration buttons, darts on the board, "Needs review" list, event log, game summary.
- **Game**: new game form, scoreboard, manual keypad (S/D/T for 1-20, 25, BULL, MISS), throw list, undo, correct last throw, end game.
- **History**: stored games with mode, players, date and state; tap a game to see its scoreboard and throws.
- **Settings**: look and scanner options (accent colour, camera position ring, keep screen on, processing width, auto-accept confidence, boundary guard, camera move check), host name, LAN port, guest permission, admin PIN, scanner status, reset background, evaluation counters, About.

### Start the scanner

1. Mount the phone in front of the board so the whole board is in the picture. A tripod or a shelf works better than a hand.
2. Press **Start camera**. A foreground notification "DartLens scanner" keeps the camera and scanner alive when you switch to another app. The ring around the preview is red and tells you how to move the camera (left, right, up, down, closer, back, or turn to face the board). When the camera position is right, the ring and the dot turn green.
3. Press **Start LAN server** to host the website on port 8080. The app shows `http://<phone-ip>:8080` and a QR code for other devices.

If the camera closes or disconnects, the service keeps running and tries to bind the camera again after about 1.5 seconds. If the phone has no back camera, it uses the front camera. USB cameras can appear as a camera on some Android devices; this build uses the standard CameraX back/front selector and does not add a USB permission flow.

## 3. Calibration

The scanner needs a calibration to turn image points into board millimetres.

### Automatic calibration wizard (no model training)

You do not train any model. Setup has five steps, and the Scan tab shows them as a checklist:

1. **Mount the phone and start the camera.** The board can be empty or not; keep it empty for the best view.
2. **Point the camera at the board.** Watch the ring around the preview and the message on it. The ring is **red** in the wrong position and **green** in the right position. If it is red, the app tells you what to do: move the camera left, right, up or down to centre the board, move closer if the board is too small, move back if the board is cut off, or turn the camera to face the board.
3. **Run automatic calibration.** Press **Auto-calibrate**. The detector finds the double ring, locks the centre to the inner bull, finds the 20 colour boundaries on the double ring and fits a homography that models perspective. It reports a quality score, a geometry report and notes.
4. **Confirm the detected board.** The preview shows the detected board: a white outer board edge, a green outline on the double ring, the centre and a line to the 20 at the top. Check that the outline sits on the real board. Press **Confirm board** to use it, or **Scan again** to repeat.
5. **Start playing.** Open the Game tab, start a game and throw. The ring stays green while the camera position is right.

**If confidence is too low:** the candidate card turns amber and says **Confidence too low**. The app does not guess and does not apply the calibration. It asks you to adjust the camera and try again, or to press **Manual correction**. A low-quality automatic result (under 55 %) cannot be confirmed.

Auto-calibration is best on a clear, full view of the board. It can place the centre about 2 mm from the true ring in synthetic tests; a dart right on a boundary (for example D20/S20) can then fall into the neighbour bed. The app flags darts near boundaries for review, but check the first throws after auto-calibration.

### Manual correction

Use this when auto-calibration is not confident, or to correct an auto result.

1. On the phone press **Manual correction** and tap the preview. On the web UI open Calibration and click the live snapshot in the **Manual correction** panel.
2. Tap five points in this order: **bull (centre)**, **double 20 (top)**, **double 6 (right)**, **double 3 (bottom)**, **double 11 (left)**. Tap the middle of the double/triple wire at the outer edge of each number, or the bull's eye for point 1.
3. On the web UI press **Save profile**. On the phone the calibration is saved when the fifth point is placed.
4. Each profile gets a quality score from 0 to 100 %. The app does not save points that are in the wrong order or too imprecise (under 25 %); place them again. Below about 55 % the app shows a warning. Delete bad profiles or redo them.

The camera needs to be on for both calibration modes because the calibration belongs to the camera view. On the LAN website the same wizard works: the preview has the same red/green ring, and the detected board is confirmed with **Confirm board**.

### Profiles and camera movement

- Every calibration is stored as a profile with name, quality, size and notes. Open Calibration on the web UI to activate or delete a profile.
- The app stores a small fingerprint of the calibrated view. While scanning it compares the view with the fingerprint. If the camera moved, the ring around the preview turns **red**, the scanner shows **Camera moved**, pauses detections and does not score anything. The event log says "Camera moved" and later "Camera back". Put the camera back until the ring is green again; scanning continues. If the board itself was moved, recalibrate. The ring also turns red when part of the board leaves the camera view or when the active calibration is weak.

## 4. Scanning and the review flow

- A dart is accepted automatically only when it is stable for several frames, its confidence is at least the auto-accept confidence (default 0.70) and it is farther from a segment boundary than the boundary guard (default 2.5 mm). Both limits can be changed in Settings. Accepted darts go to the game as scanner throws and appear green on the preview.
- If confidence is lower, the dart goes to **Needs review** (yellow on the preview, marked "low confidence"). It is not scored. Choose:
  - **Accept**: score the detected segment.
  - **Correct...**: pick the right segment; the throw is scored as corrected and the original detection is logged for evaluation.
  - **Reject**: remove the candidate; the rejection is logged.
- Darts removed from the board leave the active list. If a dart appears where a hidden dart was underneath, the new dart is marked **recovered** and always goes to review; it is never auto-accepted.
- Overlay colors: green = auto-accepted, blue = recovered, yellow = low confidence. The line runs from the flight side to the tip; the circle marks the tip.
- **Reset background**: use it when the scene changed a lot (board moved, big light change, clutter). Keep the board empty for a moment after pressing it.

The scanner covers:
- background model that forgets slow lighting changes and is not fooled by cast shadows;
- noise-only frames do not create darts;
- a dart hidden under another dart is reported when the front dart is removed;
- a dart visible in two frames is not counted twice.

## 5. Games

Modes:

- **501 / 301**: double out (can be switched off). Bust rules apply: going below zero, reaching zero without a double, or reaching 1 resets the turn score.
- **Cricket**: targets 20, 19, 18, 17, 16, 15, 25. Marks 1/2/3, points only after a number is closed by the player.
- **Count Up**: fixed number of rounds (default 8), highest score wins.
- **Around the Clock**: hit 1 to 20 in order, optionally including bulls.

Controls:

- Start a game in the Game tab: pick a mode, type 1-4 player names separated by commas, choose double out for 501/301.
- Score manually with the keypad, live on the phone or on any connected browser. Manual scoring works with the camera off and without calibration.
- **Undo last throw** removes the last throw and replays the game.
- **Correct last throw** changes the segment of the last throw. The change is saved in the game and an evaluation record is added.
- **End game** closes the game and stores it in History.
- For 501/301 the UI shows a checkout suggestion when one exists.

## 6. LAN website

Open the URL shown on the phone from any device in the same Wi-Fi. The page is served from the phone; it does not load anything from the internet.

Tabs:

- **Live**: snapshot with overlay, active darts, Needs review with Accept / Correct / Reject, scanner status, mini scoreboard, event log.
- **Game**: new game, scoreboard, checkout, manual keypad, throw list, undo, correct, end.
- **History**: stored games, details, statistics, recent scanner decisions.
- **Calibration**: profiles (activate / delete), auto-calibration wizard with live red/green camera position ring and Confirm board, manual correction with five points on the snapshot (click the image).
- **Network**: host address, LAN URLs, QR code, connected devices, permission summary.
- **Benchmark**: dashboard with the measured numbers from `benchmarks/latest.json` and the synthetic-data warning.
- **Settings**: look and scanner options (accent colour, camera position ring, processing width 480/640/800 px, auto-accept confidence 55-95 %, boundary guard 1-6 mm, camera move check 85-98 %), host name, guest permission, admin PIN, About, API overview.

The web page reconnects by itself if the connection drops. A toast at the bottom shows results of actions and errors.

## 7. Admin and guests

- **No admin PIN**: every device on the Wi-Fi has host rights (score, calibrate, change settings).
- **Admin PIN set** (Settings, 4-8 digits): scoring stays open to guests if the host allows it; calibration, background reset and changing settings need the PIN. Press **Admin** in the top bar of the web UI and enter the PIN (or "Admin" on the phone), then save settings.
- **Guest permission**: "Guests can score and correct" or "View only". View-only devices can watch the live view and history but cannot throw, accept, reject, undo or correct. Change it in Settings.
- Admin rights on a browser are stored in that browser until you press **Leave admin**.
- Devices that connect are listed in Network -> Connected devices and stored with their last seen time.

## 8. Troubleshooting

- **"No calibration. Calibrate the board before scanning."** Run auto or manual calibration. Manual scoring is still available.
- **"Board not found"** during auto-calibration: the board is cut off, dark, too small in the picture or seen at a very shallow angle. Move the camera, add light, or use Manual correction.
- **"Confidence too low"** after Auto-calibrate: the detector found the board but the result is below 55 % quality. The calibration is not applied. Follow the ring message to improve the view (move closer, centre the board, add light, avoid a steep angle) and press Scan again, or use Manual correction.
- **The ring around the preview stays red**: read the message on the preview. "Point the camera at the dartboard" means no board is in view. "Move the camera closer" / "back" / "left" / "right" / "up" / "down" tells you how to fix the framing. "Turn the camera to face the board" means the angle is too steep. "Camera moved" means the phone or board moved; put the camera back. "Calibration confidence is low" means you should calibrate again or correct manually.
- **"Camera moved"** stays on: the camera or the board moved. Put the camera back to the position used at calibration. If the board moved, recalibrate. Reset background after a large change.
- **Darts are not detected**: check that the board is calibrated, that the background is learned (empty board for a second), that the camera is not marked as moved, and that darts differ clearly from the board in the image. Use Reset background after changing the scene.
- **Wrong score on a boundary throw**: open Needs review or use Correct last throw. The boundary distance is shown in millimetres with every dart.
- **The phone screen is off and scanning stops**: turn on **Keep screen on** in Settings -> Appearance. Some vendors also stop camera access when the app is force-stopped; reopen the app and start the camera again.
- **No LAN URL**: connect the phone to Wi-Fi. `127.0.0.1` means only the phone itself can open the page.

## 9. Privacy

No data leaves your network. Calibration, games, throws, devices and evaluation records are in a local Room database on the phone. The web server uses plain HTTP on the local network; do not expose port 8080 to the internet.
