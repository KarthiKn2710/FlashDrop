# FlashDrop

Fast, private file transfer between Android phones. FlashDrop sends files directly from one phone to another over Wi-Fi, without the internet, an account or a cloud server in between.

[Download the latest APK](https://github.com/KarthiKn2710/FlashDrop/releases/latest) · Android 10 or newer

## Features

- **Direct and fast.** Phones on the same Wi-Fi find each other automatically. Without a shared network, FlashDrop sets up a Wi-Fi Direct link between them, or uses Wi-Fi Aware or Nearby Connections (Bluetooth, then Wi-Fi) when that is what both phones can do.
- **Any file, any size.** Photos, videos, documents, APKs and whole folders. Multi-gigabyte files are streamed and never held in memory.
- **Thousands of small files.** Small files are read ahead on the sending phone and saved in parallel on the receiving phone, so photo albums don't crawl.
- **Verified.** Every file is checked with SHA-256 before it appears on the receiving phone. A corrupted file is never saved.
- **Resumable.** If the connection drops, or FlashDrop is closed, the transfer continues where it stopped. Interrupted sends can be resumed from History.
- **Encrypted and paired.** Every connection uses TLS 1.3. The first time two phones connect, both screens show the same short code to confirm. Trusted devices skip this step.
- **QR code connect.** The Receive screen shows a QR code. Scanning it from Send connects straight to that phone and confirms both sides, with no code to compare.
- **Share from anywhere.** FlashDrop appears in every app's Share menu. Devices you sent to recently appear in the share sheet, so one tap sends to them.
- **Notifications.** Accept or decline incoming files, and pause, resume or cancel transfers, from the notification.
- **Light and dark themes**, haptic feedback, and support for large font sizes and TalkBack.

## Using it

1. On the receiving phone, open FlashDrop and tap **Receive**.
2. On the sending phone, tap **Send**, pick files, then choose the receiving phone. You can also tap **Scan QR code** and scan the code on the receiving phone.
3. If the phones haven't paired before, check that both screens show the same code, then confirm.
4. The receiving phone accepts the files. They are saved to `Download/FlashDrop`, or to a folder you choose in Settings.

## Building

You need JDK 21 and the Android SDK (API 35).

```sh
./gradlew :app:assembleDebug          # debug build
./gradlew :protocol:test               # protocol tests
./gradlew :protocol:test -Dfdtp.load=true   # also the load tests (4 GiB file, 10,000 files, ...)
```

Release builds are signed with a key that is not in the repository. Without `keystore.properties`, `assembleRelease` produces an unsigned APK.

To test with a single device, install the `peer` build type next to the debug build. It has its own application ID (`com.flashdrop.android.peer`), so one emulator can play both sender and receiver.

## Architecture

| Module | Role |
| --- | --- |
| `protocol` | FDTP, the transfer protocol: handshake, pairing, manifest, chunked data with flow control, resume, verification. Pure Kotlin, unit-tested over real sockets. |
| `connectivity:*` | Transports (LAN with mDNS discovery, Wi-Fi Direct, Wi-Fi Aware, Nearby Connections) and the TLS layer. |
| `storage` | Reads sources through the Storage Access Framework, and writes to MediaStore or a chosen folder through temporary files. |
| `data` | The transfer manager (sessions, reconnects, persistence) and repositories. |
| `core:*` | Models, Room database, DataStore settings, device identity and design system. |
| `feature:*` | Compose screens: Home, Send, Receive and Transfer, History, Settings. |
| `service` | The foreground service and notifications. |

FlashDrop requests no storage permission: files are read through the system pickers and the Share menu, and received files are written through MediaStore or a folder the user grants.
