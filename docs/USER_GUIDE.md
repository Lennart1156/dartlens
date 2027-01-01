# DartLens user guide

## 1. Install

1. Copy `dist/DartLens-1.0.1.apk` to the phone or run `adb install -r dist/DartLens-1.0.1.apk`.
2. Open **DartLens**. The phone must run Android 8.0 (API 26) or newer.
3. Allow **Camera** and **Notifications** when asked. Without Camera the scanner cannot work, but manual scoring and the LAN website still work.

## 2. Phone app tour

The app has four tabs:

- **Scan**: LAN server button, camera button, LAN URL and QR code, calibration status, live preview with dart overlay, darts on the board, "Needs review" list, event log, game summary.
- **Game**: new game form, scoreboard, manual keypad (S/D/T for 1-20, 25, BULL, MISS), throw list, undo, correct last throw, end game.
- **History**: stored games with mode, players, date and state; tap a game to see its scoreboard and throws.
- **Settings**: host name, LAN port, guest permission, admin PIN, scanner info, reset background, evaluation counters.

### Start the scanner

1. Put the phone in front of the board so the whole board is in the picture. A tripod or a shelf works better than a hand.
2. Press **Start camera**. A foreground notification "DartLens scanner" keeps the camera and scanner alive when you switch to another app.
3. Press **Start LAN server** to host the website on port 8080. The app shows `http://<phone-ip>:8080` and a QR code for other devices.

If the camera closes or disconnects, the service keeps running and tries to bind the camera again after about 1.5 seconds. If the phone has no back camera, it uses the front camera. USB cameras can appear as a camera on some Android devices; this build uses the standard CameraX back/front selector and does not add a USB permission flow.

## 3. Calibration

The scanner needs a calibration to turn image points into board millimetres.

### Automatic calibration

1. Keep the board empty and make sure the whole board is visible, with reasonable light.
2. On the Scan tab press **Auto-calibrate**, or on the web UI open Calibration and press **Auto-calibrate from live frame**.
3. The detector finds the double ring, locks the centre to the inner bull, finds the 20 colour boundaries on the double ring and fits a homography. It reports a quality score, a geometry report and notes.

Auto-calibration is best on a clear, full view of the board. It can place the centre about 2 mm from the true ring in synthetic tests; a dart right on a boundary (for example D20/S20) can then fall into the neighbour bed. The app flags darts near boundaries for review, but check the first throws after auto-calibration.

### Manual calibration

1. On the phone press **Manual calibrate** and tap the preview. On the web UI open Calibration and click the live snapshot.
2. Tap five points in this order: **bull (centre)**, **double 20 (top)**, **double 6 (right)**, **double 3 (bottom)**, **double 11 (left)**. Tap the middle of the double/triple wire at the outer edge of each number, or the bull's eye for point 1.
3. On the web UI press **Save profile**. On the phone the calibration is saved when the fifth point is placed.
4. Each profile gets a quality score from 0 to 100 %. Below about 55 % the app shows a warning. Delete bad profiles or redo them.

The camera needs to be on for both calibration modes because the calibration belongs to the camera view.

### Profiles and camera movement

- Every calibration is stored as a profile with name, quality, size and notes. Open Calibration on the web UI to activate or delete a profile.
- The app stores a small fingerprint of the calibrated view. While scanning it compares the view with the fingerprint. If the camera moved, the scanner shows **Camera moved**, pauses detections and does not score anything. A notification in the event log says "Camera moved" and later "Camera back". Put the camera back and scanning continues. If the board itself was moved, recalibrate.

## 4. Scanning and the review flow

- A dart is accepted automatically only when it is stable for several frames and its confidence is at least 0.70 and it is far enough from a segment boundary. Accepted darts go to the game as scanner throws and appear green on the preview.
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
- **Calibration**: profiles (activate / delete), auto-calibration, manual five-point calibration on the snapshot (click the image).
- **Network**: host address, LAN URLs, QR code, connected devices, permission summary.
- **Benchmark**: dashboard with the measured numbers from `benchmarks/latest.json` and the synthetic-data warning.
- **Settings**: host name, guest permission, admin PIN, API overview.

The web page reconnects by itself if the connection drops. A toast at the bottom shows results of actions and errors.

## 7. Admin and guests

- **No admin PIN**: every device on the Wi-Fi has host rights (score, calibrate, change settings).
- **Admin PIN set** (Settings, 4-8 digits): scoring stays open to guests if the host allows it; calibration, background reset and changing settings need the PIN. Press **Admin** in the top bar of the web UI and enter the PIN (or "Admin" on the phone), then save settings.
- **Guest permission**: "Guests can score and correct" or "View only". View-only devices can watch the live view and history but cannot throw, accept, reject, undo or correct. Change it in Settings.
- Admin rights on a browser are stored in that browser until you press **Leave admin**.
- Devices that connect are listed in Network -> Connected devices and stored with their last seen time.

## 8. Troubleshooting

- **"No calibration. Calibrate the board before scanning."** Run auto or manual calibration. Manual scoring is still available.
- **"Board not found in the image"** during auto-calibration: the board is cut off, dark, too small in the picture or seen at a very shallow angle. Move the camera, add light, or calibrate manually.
- **"Camera moved"** stays on: the camera or the board moved. Put the camera back to the position used at calibration. If the board moved, recalibrate. Reset background after a large change.
- **Darts are not detected**: check that the board is calibrated, that the background is learned (empty board for a second), that the camera is not marked as moved, and that darts differ clearly from the board in the image. Use Reset background after changing the scene.
- **Wrong score on a boundary throw**: open Needs review or use Correct last throw. The boundary distance is shown in millimetres with every dart.
- **The phone screen is off and scanning stops**: keep the notification alive; some vendors stop camera access when the app is force-stopped. Reopen the app and start the camera again.
- **No LAN URL**: connect the phone to Wi-Fi. `127.0.0.1` means only the phone itself can open the page.

## 9. Privacy

No data leaves your network. Calibration, games, throws, devices and evaluation records are in a local Room database on the phone. The web server uses plain HTTP on the local network; do not expose port 8080 to the internet.
