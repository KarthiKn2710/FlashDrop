# FlashDrop 1.1.0 — testing checklist

Use two real phones: **A** sends, **B** receives. Install `FlashDrop-1.1.0.apk` on both. It installs over 1.0.x as an update.
Mark each line `[x]` when it passes, and note anything odd next to it.

Legend: ✅ already verified on the emulator · 📱 needs real phones · ❌ failed on real phones

**Real-phone run, 8 Dec 2026:** A = Pixel 8a (Android 17), B = POCO F1 (Android 13), both on the same Wi-Fi router,
driven over USB with adb. Results are recorded on each line below; the bugs found are listed at the end.

## 0. Update and setup
- [x] 📱 The update installs over 1.0.3 on both phones. History and trusted devices are kept. *(both on 1.1.0 / versionCode 5; earlier history and both trusted devices still listed)*
- [ ] 📱 First launch on Android 13 or newer asks for Nearby devices and Notifications, and both can be allowed. *(not checked: app was already set up)*

## 1. Many small files (new: background saving and read-ahead)
- [x] ✅ Emulator: 300 files of 2–13 KB arrived in 3 s, all identical to the originals.
- [x] 📱 Send a folder of 500 or more files (A → B). Time: **35 s** for 600 files of 5–254 KB (75.7 MB), 2.1 MB/s. All 600 identical (md5).
- [x] 📱 Reverse (B → A, by typed address): **22 s**, 3.4 MB/s, twice. All 600 identical (md5).
- [ ] 📱 Compare with 1.0.3 on the same folder: ______ s *(1.0.3 not installed)*
- [x] 📱 Every file arrives. The count in `Download/FlashDrop/small600` matches A (600).
- [ ] 📱 Mixed folder (photos, a few videos over 50 MB, documents).
- [ ] 📱 Turn off Wi-Fi on B halfway through a big folder, turn it back on, and resume.
- [ ] 📱 Same with a custom save folder.
- ⚠️ Small files are slow on real phones: 17–27 files/s, while one big file reaches 12–14 MB/s over the same link (≈ 40–60 ms of overhead per file).

## 2. QR code connect (new)
- [x] ✅ Emulator: Receive shows a QR code. Sending with its link skipped the pairing code on both sides.
- [x] ✅ Emulator: Scan QR code opens Google's scanner (debug and release builds).
- [x] 📱 Receive shows the QR code on both phones, readable in light (Pixel) and dark (POCO) theme.
- [ ] 📱 Scan B's QR code with A's camera. *(needs a person: one phone's camera pointed at the other)*
  - [ ] No pairing code is shown on either phone. *(both phones already trust each other, so test with a fresh pair or after removing the trusted device)*
  - [ ] B still asks to **Accept** the files.
  - [ ] The transfer finishes.
- [ ] 📱 Scan a QR code that isn't from FlashDrop: "That is not a FlashDrop QR code".
- [ ] 📱 Leave Receive and reopen it, then scan the **old** QR code: it must not connect without a pairing code.
- [ ] 📱 Phones **not** on the same Wi-Fi: no QR code on Receive.
- ⚠️ The Pixel's Receive screen and QR code also list its mobile-network address (100.84.x.x), which other phones can never reach.

## 3. Direct Share (new)
- [x] ✅ Emulator: after a send, "Send to <device>" appears in the share sheet and sends.
- [x] 📱 After sends, the share shortcuts exist on A (`send-to:POCO F1` and two older devices).
- [ ] ❌ 📱 On A (Pixel, Files → Share), **POCO F1 does not appear** in the share sheet's direct row: it is filled by other apps' contacts, and FlashDrop only shows as an app.
- [ ] 📱 Tap it while B is on Receive / not receiving. *(blocked by the line above)*
- [ ] 📱 Long-press the FlashDrop icon on A's home screen: recent devices appear.

## 4. Light theme (new)
- [x] ✅ Emulator: Settings → Appearance switches between Same as phone, Dark and Light instantly.
- [x] 📱 "Same as phone" follows the system: Light on the Pixel (system light), Dark on the POCO (system dark).
- [x] 📱 Light, walked on the Pixel: Home, Send (empty and 600 items), Choose a device, Receive with QR code, Summary, Settings, History, Transfer details. All text readable, no invisible icons.
- [ ] 📱 Incoming request and transfer screens in Light. *(not seen: the Pixel auto-accepts from trusted devices)*
- [ ] 📱 Switch the phone's dark mode on and off with the app open.
- [ ] 📱 Launch cold in Light: no dark flash.

## 5. Regression checks (from 1.0.x)
- [x] 📱 Large single file, 2 GB, A → B over the router: **12.3 MB/s**, 2 min 46 s, verified. (B on 2.4 GHz, 144 Mbps link)
- [x] 📱 Same file with B's screen off the whole time: **12.7 MB/s**, 2 min 41 s, verified. (1.0.3 fix confirmed)
- [x] 📱 Same file over **Wi-Fi Direct**: **58.4 MB/s**, 35 s, verified (after the system dialog was accepted, see bug 2).
- [x] 📱 Notification **Pause**, then **Resume**, during a send: B shows "Paused by the other device" and stops; Resume continues.
- [x] 📱 Notification **Accept** on an incoming request (B).
- [ ] 📱 Notification **Decline**.
- [ ] ❌ 📱 Kill FlashDrop on A mid-send. History → **Resume**: kept "Looking for POCO F1" and failed after 109 s (bug 1). It also showed "0 B of 2.0 GB" although 828 MB had arrived.
- [ ] 📱 Share from Gallery (several photos at once)
- [ ] 📱 Photo picker multi-select (Send → Photos)
- [ ] 📱 Open and share a received file from the summary and from History
- [ ] ❌ 📱 Wi-Fi Direct: works only if the receiver taps an Android system dialog nobody asks them to tap (bug 2). Different-network test still to do.
- [ ] 📱 Haptic feedback switch on and off

## Bugs found on real phones
1. **A receiver running its Wi-Fi Direct group is not found over Wi-Fi.** POCO → Pixel never found the Pixel over the router while the Pixel had a Wi-Fi Direct group up; later, Pixel → POCO had the same problem once the POCO had a group up. Only the Wi-Fi Direct entry is listed, so sends go through bug 2, and History → Resume cannot find the receiver at all. Workaround: Enter address manually.
2. **Wi-Fi Direct join waits on a hidden system dialog.** Joining the receiver's group makes Android show "Device connection – <name> wants to connect – Cancel / Connect" on the **receiver**. FlashDrop does not tell the user to tap Connect, and the sender gives up after ~18 s with "Could not connect".
3. **Small files are slow on real phones** (17–27 files/s; see section 1).
4. **Direct Share target is ranked out** of the share sheet on a phone with many messaging contacts (see section 3).
5. Minor: Resume shows "0 B of 2.0 GB" instead of the bytes already received; the interrupted Transfer details list the file as "Waiting" with speed "—"; the receiver's mobile-network address is listed on Receive and in the QR code.
6. Minor: on the Pixel (Android 17), FlashDrop's progress and incoming-request notifications sit collapsed in the Silent section, so they are easy to miss.

## Fixed in 1.1.1 (re-tested on both phones, 8 Dec 2026)
1. The receiver's Wi-Fi Direct advertisement now also carries its Wi-Fi address. A sender on the same Wi-Fi connects through the router (Wi-Fi Direct search finds it in ~10 s even when local discovery does not). Checked both directions. A FlashDrop group left behind by a killed Receive screen is now removed before searching; such a leftover group was why the POCO's search found nothing.
2. The receiver creates its group with a known name and a random passphrase (on the Wi-Fi channel it already uses) and advertises them; the sender joins with them, so no "Device connection" dialog appears. Checked both directions: pairing starts ~6 s after tapping. An older FlashDrop without credentials still gets the PBC join, now with "If <name> asks to connect, tap Connect there."
3. Not a FlashDrop bottleneck with a fresh destination folder (Pixel → POCO 75 files/s; POCO → Pixel is limited by the POCO's ~3 MB/s upload). Receiving into a folder that already has the same names is slower because Android picks unique names one by one. No change.
4. Every Direct Share target is now reported as used when published and when picked. The ranking itself depends on use over time and was not checked in the share sheet.
5. Resume starts from the bytes already sent (620 MB of 2.0 GB, not 0 B); History shows "Done 620 MB" and the file at 30 %; the receiver's speed no longer spikes on resume; Receive and the QR code list only Wi-Fi/Ethernet addresses.
6. Progress uses a new default-importance channel without sound ("Transfer status"), so it is listed with alerting notifications, not in Silent (checked on the Pixel). Incoming requests were already high importance.

## Real files and 1.1.2 (8 Dec 2026)
- 618 photos, 1.9 GB, Pixel → POCO on 1.1.1: over Wi-Fi 2m 36s at 12.3 MB/s; forced over Wi-Fi Direct 42 s at 45.7 MB/s. All files verified both times.
- 1.1.2 sends of 100 MB or more to a receiver on the same Wi-Fi switch to Wi-Fi Direct when the receiver advertises its group (it falls back to Wi-Fi otherwise). Checked: 500 MB listed as "Wi-Fi", link set up in ~10 s, sent over Wi-Fi Direct in 8 s at 60.7 MB/s; a 100 KB file stayed on Wi-Fi. Not checked on phones: the fallback when the Wi-Fi Direct join fails.

## 1.2.0: connection setting, sounds, haptics (8 Dec 2026)
- Settings › Sending › Connection: Automatic (default: Wi-Fi Direct for 100 MB or more, Wi-Fi below), Wi-Fi Direct (always), Wi-Fi (never Wi-Fi Direct when both phones share a network). Checked: with "Wi-Fi" on the POCO, a 200 MB send to the Pixel stayed on "Encrypted · Wi-Fi" with no direct-link setup (2.4 MB/s, the POCO's upload limit noted above).
- Sounds toggle (Settings, next to Haptic feedback). Original sounds made by `tools/make_sounds.py`, no third-party audio: a soft radar ping while looking for devices (at most 12 pings), a rising chime on success, two falling notes on failure or decline. They use the system/notification volume, at half level, and are silent when the phone is on vibrate or silent. Checked: the radar plays on the POCO; the success sound plays on the Pixel.
- Haptics rebuilt on the vibrator's tuned primitives where the phone has them (Pixel 8a: all), with a light tick on press, a double tap on confirm, a rising roll and pop on success, two soft thuds on failure, and a tick at each quarter of progress. Phones without primitives (POCO F1) use the platform's haptic constants. Respects the phone's own touch-feedback switch. Checked on the Pixel: CLICK/TICK primitives with touch usage.

## 1.3.0: Wi-Fi Aware and Nearby Connections (8 Dec 2026)
- **Nearby Connections** (Google Play services): found over Bluetooth, then Nearby moves the link to Wi-Fi Direct, a hotspot or the shared Wi-Fi by itself. TLS 1.3 and pairing run end to end through a loopback bridge, carried as numbered 32 KB byte payloads (Nearby's stream payloads hold small writes back and stalled the TLS handshake). Checked with only Nearby allowed: POCO → Pixel 50 MB in 4 s (10.8 MB/s, Nearby chose Wi-Fi Direct); Pixel → POCO 300 MB in 33 s (9.1 MB/s, over the router). Turning the sender's Wi-Fi off mid-transfer did not drop the link: Nearby fell back to Bluetooth and the 150 MB send finished and verified, the last 10 MB at Bluetooth speed (~0.1 MB/s). With Wi-Fi off from the start, a send runs over Bluetooth only (~180 KB/s).
- **Wi-Fi Aware**: the receiver publishes, a sender asks for a data path and connects TLS over it. Only the Pixel 8a has Aware (the POCO F1 does not), so a full Aware transfer was **not tested**. The Pixel cannot run Aware next to a Wi-Fi Direct group (group creation failed "busy" while Aware published), so Aware starts 8 s after the other transports and only if the radio is still free. Checked: Aware publishes on the Pixel; with the delay, its Wi-Fi Direct group forms as before.
- **Fallbacks**: when a phone is found by several transports, the others are kept and tried in order if the first cannot connect (a Wi-Fi Direct join without credentials is never tried silently). Not forced on phones.
- Regression checks with all transports on: Pixel → POCO 300 MB moved to Wi-Fi Direct automatically, 5 s at 59.7 MB/s; POCO → Pixel 150 MB over Wi-Fi Direct at 23.8 MB/s (2.4 MB/s through the router).
- New permission prompt: "Nearby devices" now also covers Bluetooth (one prompt on Android 12+).
- Testing aids: `adb shell setprop log.tag.FdOnlyNearby DEBUG` (or `FdOnlyAware`) limits a sender's search to that transport; `log.tag.NearbyTransport DEBUG` logs every bridge frame.
- Note: a receiver that has an unfinished transfer from a sender skips its own code prompt for that sender (existing behaviour); only the sender confirms the code.

Testing aid: `adb shell setprop log.tag.FdForceWifiDirect DEBUG` makes a sender ignore the Wi-Fi shortcut, to test the Wi-Fi Direct join while both phones are on the same Wi-Fi.

## Notes
Phone models / Android versions: A Pixel 8a, Android 17 · B POCO F1, Android 13

Leftover after the failed resume: `Download/FlashDrop/.pending-…-big2g.bin` (868 MB) on B.
