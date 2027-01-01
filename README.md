# DirectVC

DirectVC is a native app for Android and Linux for encrypted, peer-to-peer calls between paired devices. A device can be paired with several others and calls them one at a time. A Go daemon exchanges call invitations and connection setup messages. Audio, video, and screen sharing use a direct WebRTC connection; no TURN or media relay is configured.

Current release: **2.2.1** (Android version code **19**).

The target devices are the OnePlus 12R and Snapdragon Galaxy S24. The Android app requires Android 13 or newer and currently packages only `arm64-v8a` native libraries.

## Call behavior

- Both users open the app and connect to the signaling server.
- One user taps **Start call**; the other accepts or declines in the app. Opening the app alone does not start a call.
- With two or more paired phones, the app opens on a list that shows who is ready, on another call, or not available. With one phone there is no list.
- The two dots at the top show the connection to the server and the other person: green is ready, orange is in a call with someone else, red is not available.
- Someone who calls a phone that is already on a call sees **On another call**; the running call is not disturbed.
- During calls the authenticated signaling socket stays connected for encrypted hangup and recovery messages. Hangup is sent over both signaling and the data channel; audio and video remain direct P2P.
- Video quality has three modes in settings: **SD** (up to 540p, default), **HD** (up to 720p), and **FHD** (up to 1080p). The lower choice of the two phones applies.
- The camera steps down along the mode's ladder when the last ten seconds average below the current rung's threshold. An average below 120 kbps for five seconds drops directly to 144p at 15 fps. Recovery goes straight to the mode's top after a five-second window, with longer waits after quick repeat drops. A separate ten-second window can bring a call off 144p on a medium connection.
- At severe thermal status, the ceilings are 270p in SD, 360p in HD, and 540p in FHD.
- The front-camera preview is mirrored locally, including when expanded. The floating preview keeps its rounded corners at each resolution. Turning the camera off or losing it returns the peer's video to full screen.
- The call notification shows a running call timer.
- Hardware HEVC is preferred, with hardware H.264 fallback. The engine supports audio-only operation when suitable video hardware is unavailable.
- Screen sharing uses Android's capture consent flow and adapts resolution to the display and codec capabilities. Home or Back can open Picture-in-Picture with the peer's video while sharing continues. If Android refuses PiP, Back moves the call to the background.
- Android can capture the call in screenshots and screen recordings and show it in the recent-apps preview.

There are no push notifications or background incoming-call delivery. A foreground service supports an active call. Networks that cannot establish a direct path will fail to connect because there is no relay fallback.

## Security and diagnostics

The implementation uses:

- Android Keystore ECDSA P-256 identity keys, backed by StrongBox or TEE on physical devices.
- Commitment/reveal pairing with an 8-digit verification code, peer-key pinning, and separate server approval.
- Signed ephemeral X25519 session handshakes and directional AES-256-GCM keys for encrypted SDP and ICE messages. Call invitations carry identity signatures.
- Negotiated-cipher validation requiring `SRTP_AEAD_AES_256_GCM` and ECDHE-ECDSA with AES-256-GCM for DTLS. Rejected or missing cipher information ends the call.
- Local diagnostic logs with sanitization, two rotating files of approximately 1 MiB each, and seven-day pruning. Users can explicitly export logs; there is no automatic log upload.
- A developer diagnostics screen in settings shows live call stats (path, bandwidth estimate, loss, codec, resolution, FPS, QP, current quality step).

The current call behavior and quality ladder are documented in [DESIGN.md](DESIGN.md).

## Repository

| Path | Contents |
| --- | --- |
| `core/` | Logic shared by the Android and Linux apps (calls, pairing, encryption, screens' state), with its tests |
| `app/` | Android client, resources, unit tests, and custom WebRTC AAR |
| `linux/` | Linux app: Qt Quick window, call engine (WebRTC in C++), and tests |
| `server/` | Go daemon, CLI, storage, rate limiting, and server tests |
| `server/directvc.service` | Laptop systemd **user** service with sleep inhibition |
| `scripts/build_webrtc_custom.sh` | Custom WebRTC build script |
| `patches/` | WebRTC patches |
| `docs/` | Decisions, pairing notes, UI documentation, and call quality notes |
| `check/` | Acceptance procedures and previous test records |
| `DESIGN.md` | Architecture and design notes |

## Build the Android app

Requirements:

- JDK 17, available through `JAVA_HOME` and `PATH`.
- Android SDK with platform 34; configure `ANDROID_HOME` or `sdk.dir` in `local.properties`.
- The custom `app/libs/libwebrtc.aar`. If it is missing, see [the WebRTC build script](scripts/build_webrtc_custom.sh); rebuilding it is separate from the normal APK build.
- Only for the shared code's Linux tests (`make test-core`): a C compiler and the OpenSSL 3 development files.

From the repository root:

```bash
./gradlew assembleDebug assembleRelease
```

Outputs:

- Debug: `app/build/outputs/apk/debug/app-debug.apk`
- Release, signed (when `keystore.properties` exists): `app/build/outputs/apk/release/app-release.apk`
- Release without signing configuration: `app/build/outputs/apk/release/app-release-unsigned.apk` (cannot be installed)

Debug builds use application ID `com.directvc.debug`; release builds use `com.directvc`. They have separate app data and pairings. Release minification is currently disabled.

Debug builds log a per-second `CALL_QUALITY` line (`adb logcat -s DirectVC`) and read optional test controls from `quality_test.conf` in the app's files directory (`cap_kbps=`, `rung=`, `thermal=on|off`). See [the current verification targets](DESIGN.md#8-implementation-verification-targets).

### Release signing

Releases from 2.1.0 on are signed. Android only installs an update signed with the same key, so every future release must use the same keystore. If the key is lost, the app must be uninstalled and both phones paired again.

- The keystore lives outside the repository in `~/.directvc-keys/directvc-release.jks` (alias `directvc_release`, PKCS12). A copy of the matching `keystore.properties` is kept next to it.
- `keystore.properties` in the repository root points Gradle at the keystore. It is gitignored; never commit it, the keystore, or the password.
- Keep an offline backup of `~/.directvc-keys/` (for example on an encrypted USB drive).
- To set up a new machine, copy `~/.directvc-keys/keystore.properties` to the repository root, or start from [keystore.properties.example](keystore.properties.example).

The release certificate's SHA-256 is `73d953480199f8a3fcadbcea8dc8f926dab7dc73bfccc0e759d15c0490ea41d9`. Check that a release APK is signed with it:

```bash
$ANDROID_HOME/build-tools/<version>/apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

### Install

The release app (`com.directvc`) and the debug app (`com.directvc.debug`) are separate apps with separate pairings. Moving from the debug app to the release app needs one new pairing on both phones.

```bash
adb install -r app/build/outputs/apk/release/app-release.apk   # release
adb install -r app/build/outputs/apk/debug/app-debug.apk       # debug
```

From 2.1.1, GitHub releases name the signed release APK `Reminder.apk` (the build output is still `app-release.apk`); the debug APK stays `app-debug.apk`. Users compare the APK's SHA-256 (from `SHA256SUMS` in the GitHub release) on a call before the first install.

## Build and install the Linux app

The laptop is a device of its own: it pairs like another phone. It shares all rules in `core/` with the phones, and takes words, colours and icons from `app/src/main/res`.

Requirements: JDK 17 and the Android SDK as above, CMake, Qt 6.5 or newer (Quick, WebSockets, DBus, ShaderTools, SVG), FFmpeg, libva with a driver for the video chip, libpulse, libsecret, and OpenSSL 3, each with its development files. On Arch they come with KDE Plasma and `base-devel`, plus `cmake`, `qt6-websockets` and `qt6-shadertools`.

1. Make the call engine once, in a WebRTC checkout of about 15 GB: `WEBRTC=/path/to/webrtc linux/engine/build.sh` (details in the script).
2. Run `linux/install.sh`. It installs for your user only, without root. `linux/install.sh remove` takes it away again.

The identity key is kept in the desktop's keyring, everything else in `~/.local/share/reminder`. The app must be open to be called, as on the phone.

During a call, a click on the video hides the controls or brings them back, and they hide by themselves after five seconds without the mouse. A double click switches full screen. **Developer diagnostics** in settings shows the same live numbers as on the phone.

A call may fail when the laptop uses the hotspot of the very phone it calls. Use another network for it.

Tests, in the debug build: `cmake -S linux -B linux/build/debug -DCMAKE_BUILD_TYPE=Debug && cmake --build linux/build/debug && ctest --test-dir linux/build/debug`. They start their own server and let two copies of the app call each other. The `window` test needs `kwin_wayland` and Python's GObject bindings.

## Build and update the Azure server

For a self-hosted deployment, replace the example hostname and SSH user below with your own values:

- SSH: `deploy@signaling.example.com`
- App endpoint: `wss://signaling.example.com/ws`
- Binary: `/usr/local/bin/directvc`
- System service: `directvc.service`

The daemon listens on `127.0.0.1:8787/ws`. The HTTPS reverse proxy provides public WSS access. The following procedure updates an existing VM deployment; see [server/DEPLOYMENT.md](server/DEPLOYMENT.md) for initial setup.

The server module declares Go 1.27.1. On the development laptop:

```bash
cd server

go test -race -count=1 ./...
go vet ./...
CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -o /tmp/directvc.new .

scp /tmp/directvc.new deploy@signaling.example.com:~/directvc.new
ssh deploy@signaling.example.com
```

On the VM:

```bash
sudo systemctl stop directvc
sudo install -m 755 ~/directvc.new /usr/local/bin/directvc
sudo systemctl start directvc
sudo systemctl status directvc --no-pager
```

Confirm `active (running)` and the message `DirectVC daemon listening on 127.0.0.1:8787/ws`.

Useful VM checks:

```bash
sudo journalctl -u directvc -n 50 --no-pager
sudo systemctl status caddy --no-pager
```

Replacing the binary preserves pairing data. The daemon stores approved pairs under its service user's `~/.config/directvc/` and pending pairing state under `~/.local/state/directvc/`. Run pairing commands as the same user configured in the service, so the CLI and daemon use the same files.

## Pair the phones and make a call

1. On the server, run `directvc pair` to open a ten-minute pairing window.
2. On both phones, enter the WSS endpoint above and start pairing.
3. Compare the displayed 8-digit code over a separate trusted channel, then tap **Codes match** on both phones.
4. On the server, run `directvc pending`, then `directvc approve <8-digit-code>` using the matching code.
5. Wait for both phones to recognize approval. Tap **Start call** on one phone and accept on the other.

To add another phone later, open settings on a paired phone and tap **Pair new person**, then follow the same steps. The existing pairs keep working before, during, and after approval, although a phone looks offline to the others while it is pairing. To remove a phone, use **Remove** in settings (shown with two or more phones), or on the server run `directvc list` and `directvc revoke <pair-id>`.

A closed pairing window shows **Pairing is closed**. Until the other phone joins, and again after tapping **Codes match**, a phone shows **Waiting for the other person…**. When both have confirmed, it shows the code to approve on the server. With a second person, the app asks for names after the approval.

### Updating from 2.1.1 to several phones

Update the server first, then every phone. Paired phones stay paired. Until both phones of a pair are updated they cannot call each other: the call ends with **No Answer**. An updated phone on an old server shows everyone as not available. See [the server notes](server/DEPLOYMENT.md#7-updating-to-22-and-rolling-back) for the backup and rollback.

Both phones pin their peer when pairing completes and wait for server approval before normal calls. A routine APK update with the same application ID and signing key, or a server binary update, does not require re-pairing. Resetting identity, clearing app data, or changing app variants does.

## Optional laptop signaling server

For the Tailscale Funnel deployment, build and install from the repository root:

```bash
mkdir -p ~/.local/bin ~/.config/systemd/user
go build -C server -o "$HOME/.local/bin/directvc" .
cp server/directvc.service ~/.config/systemd/user/
systemctl --user daemon-reload
~/.local/bin/directvc up
```

Check with `systemctl --user status directvc --no-pager` and `tailscale funnel status`. Stop with `~/.local/bin/directvc down`.

The laptop `up` and `down` commands manage Tailscale Funnel and a user service or fallback process. For the Azure deployment, manage the system service with `sudo systemctl`; the bundled laptop service is a separate configuration.

## Verification

Run Android unit tests, lint, and both APK builds from the repository root:

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease --no-daemon
```

Run server checks:

```bash
cd server
go test -race -count=1 ./...
go vet ./...
go build -o /tmp/directvc-check .
```

The release verification of v2.2.1 on 2027-01-01 ran without failures: 269 Android unit tests (four skipped), the tests of `core/` on the JVM (160) and on Linux (188), Android lint, and the Linux app's three test groups. The server passed its race tests and vet for 2.2. Pairing and a call between a Galaxy S24 and a Linux laptop worked with 2.2.0; 2.2.1 has not been through the device acceptance procedures below.

Device acceptance procedures:

- [Single-phone checks](check/ONE_PHONE_TEST.md)
- [Two-phone and network tests](check/HUMAN_TESTS.md)
- [Implementation checklist](check/CHECKLIST.md)
- [Design decisions](docs/DECISIONS.md)
- [v2.1.0 call quality phone tests](docs/CALL_QUALITY_PHONE_TESTS.md) and [v2.1.0 ladder notes](docs/CALL_QUALITY_LADDER.md)

Physical-device calling, Wi-Fi/mobile handoffs, codec operation, and screen sharing still require acceptance testing on the target phones. Recovery thresholds for the revised ladder remain provisional until calibrated on cellular.

## License

Private and confidential. Intended for personal peer-to-peer use.
