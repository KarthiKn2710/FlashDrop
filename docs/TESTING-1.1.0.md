# FlashDrop 1.1.0 — testing checklist

Use two real phones: **A** sends, **B** receives. Install `FlashDrop-1.1.0.apk` on both. It installs over 1.0.x as an update.
Mark each line `[x]` when it passes, and note anything odd next to it.

Legend: ✅ already verified on the emulator · 📱 needs real phones

## 0. Update and setup
- [ ] 📱 The update installs over 1.0.3 on both phones. History and trusted devices are kept.
- [ ] 📱 First launch on Android 13 or newer asks for Nearby devices and Notifications, and both can be allowed.

## 1. Many small files (new: background saving and read-ahead)
- [ ] ✅ Emulator: 300 files of 2–13 KB arrived in 3 s, all identical to the originals.
- [ ] 📱 Send a folder of 500 or more photos (A → B). Note the time: ______ s
- [ ] 📱 Compare with 1.0.3 on the same folder if you still have it: ______ s
- [ ] 📱 Every file opens on B. The count in `Download/FlashDrop/<folder>` matches A.
- [ ] 📱 Mixed folder (photos, a few videos over 50 MB, documents): all files arrive and are verified.
- [ ] 📱 Turn off Wi-Fi on B halfway through a big folder, turn it back on, and resume. The transfer finishes with no missing or duplicate files.
- [ ] 📱 Same with a custom save folder (Settings → Save location → pick a folder) instead of Download.

## 2. QR code connect (new)
- [ ] ✅ Emulator: Receive shows a QR code. Sending with its link skipped the pairing code on both sides.
- [ ] ✅ Emulator: Scan QR code opens Google's scanner (debug and release builds).
- [ ] 📱 Both phones on the same Wi-Fi: on B, Receive. On A, Send → pick files → **Scan QR code** → scan B's screen.
  - [ ] No pairing code is shown on either phone.
  - [ ] B still asks to **Accept** the files.
  - [ ] The transfer finishes.
- [ ] 📱 Scan a QR code that isn't from FlashDrop (any website QR code): "That is not a FlashDrop QR code".
- [ ] 📱 On B, leave Receive and open it again, then scan the **old** QR code (a photo of it) from A: it must not connect without a pairing code.
- [ ] 📱 QR code readable in both light and dark theme, and at maximum screen brightness or lower.
- [ ] 📱 Phones **not** on the same Wi-Fi: no QR code on Receive (QR needs a shared network). Normal discovery over Wi-Fi Direct still works.

## 3. Direct Share (new)
- [ ] ✅ Emulator: after a send, "Send to <device>" appears in the share sheet. Tapping it opened FlashDrop, found the device and sent.
- [ ] 📱 After one completed send from A to B, open Gallery on A → share a photo. **B appears** as a FlashDrop target in the share sheet's top row.
- [ ] 📱 Tap it while B is on Receive: sending starts without picking a device.
- [ ] 📱 Tap it while B is **not** receiving: "Looking for B" is shown. Open Receive on B and sending starts by itself.
- [ ] 📱 Long-press the FlashDrop icon on A's home screen: recent devices appear there too (tapping opens the app).

## 4. Light theme (new)
- [ ] ✅ Emulator: Settings → Appearance switches between Same as phone, Dark and Light instantly. Status bar icons follow.
- [ ] 📱 "Same as phone": switch the phone's dark mode on and off and FlashDrop follows.
- [ ] 📱 In Light, walk every screen: Home, Send, Choose a device, pairing code, incoming request, transfer, summary, History, History detail, Settings. All text is readable, with no white-on-white or invisible icons.
- [ ] 📱 Notifications and the system share sheet still look normal.
- [ ] 📱 Launch the app cold in Light: no dark flash before the first screen.

## 5. Regression checks (from 1.0.x)
- [ ] 📱 Large single file (2 GB or more) A → B. Speed: ______ MB/s
- [ ] 📱 Same file with B's screen off for the whole transfer. Speed: ______ MB/s (1.0.3 fix, still unverified)
- [ ] 📱 Notification **Pause**, then **Resume**, during a send (still unverified)
- [ ] 📱 Notification **Accept** and **Decline** on an incoming request
- [ ] 📱 Kill FlashDrop on A mid-send. History → **Resume** finishes it without a pairing code.
- [ ] 📱 Share from Files and from Gallery (several photos at once)
- [ ] 📱 Photo picker multi-select (Send → Photos)
- [ ] 📱 Open and share a received file from the summary and from History
- [ ] 📱 Wi-Fi Direct: phones on different networks, or one with no Wi-Fi network at all, still find each other and transfer
- [ ] 📱 Haptic feedback switch on and off

## Notes
Phone models / Android versions: A ______________ B ______________

Problems found:
-
