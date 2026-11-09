# DirectVC Runtime Bug Findings

## Bug 01: Unhandled `IllegalStateException` on "Pair Again" (Stale Pairing Lock Crash Loop)

### Description
> The reason the app was trapped in a crash loop is an error-handling bug in the app:
> When the server rejected the connection (`4403`), the app showed an error dialog with a button saying "Pair Again". Tapping that button brought the user back to the "Start Pairing" button, but it never triggered the reset flow first. When the user tapped "Start Pairing", the app crashed because it was still in the locked state.

### Technical Details
- **Trigger**: Azure signaling server rejection code `4403` (`"Key is not approved"`).
- **Locations**:
  - [`PairingManager.kt`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/pairing/PairingManager.kt#L53-L58)
  - [`MainActivity.kt`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/MainActivity.kt)
- **Logcat Evidence**:
  ```text
  D DirectVC: [SIGNALING] status=CLOSED_CODE_4403
  D DirectVC: [APP_CRASH] type=IllegalStateException class=com.directvc.pairing.PairingManager method=startPairing line=57
  ```
- **Root Cause**:
  [`PairingManager.startPairing()`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/pairing/PairingManager.kt#L54-L58) strictly prevents starting a handshake if paired state exists:
  ```kotlin
  if (isPairedAndLocked()) {
      state = PairingState.FAILED
      failureReason = "Device is already paired. Reset required before pairing."
      throw IllegalStateException(failureReason)
  }
  ```
  When the "Pair Again" button was clicked, the UI transitioned back to the pairing setup screen without calling `resetPairing()` or clearing `directvc_secure_prefs.xml`. Clicking `btn_start_pairing` immediately triggered an unhandled `IllegalStateException`, crashing the activity.

### Recommended Remediation
1. **Auto-Reset on "Pair Again"**: When the user explicitly selects "Pair Again" after an authentication failure, automatically trigger `pairingManager.resetPairing()` or show a confirmation prompt to clear previous keys before navigating to the setup screen.
2. **Crash Guard**: Wrap `pairingManager.startPairing()` in `MainActivity` with a guard check against `pairingManager.isPairedAndLocked()`, showing an in-app error/reset prompt rather than allowing an uncaught crash.

---

## Bug 02: Missing WebRTC Chromium JNI Binding Classes in `libwebrtc.aar` (Crash on Call Pickup / Answer)

### Description
> When a call invitation is accepted and the audio/video media pipeline initializes, the app instantly crashes on both physical and emulated devices with `java.lang.NoClassDefFoundError: Failed resolution of: Lorg/webrtc/PeerConnectionFactoryJni;`.

### Technical Details
- **Trigger**: Initiating or picking up a call (`acceptIncomingCall()` or `startCallFlow()` progressing to WebRTC peer connection creation).
- **Locations**:
  - [`app/libs/libwebrtc.aar`](https://github.com/stark0908/directvc/blob/main/app/libs/libwebrtc.aar)
  - [`WebRtcEngine.kt#L157`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/call/WebRtcEngine.kt#L157)
  - [`MainActivity.kt#L1973`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/MainActivity.kt#L1973)
- **Logcat Evidence**:
  ```text
  FATAL EXCEPTION: main
  Process: com.directvc.debug, PID: 32747
  java.lang.NoClassDefFoundError: Failed resolution of: Lorg/webrtc/PeerConnectionFactoryJni;
  	at org.webrtc.PeerConnectionFactory.initialize(PeerConnectionFactory.java:328)
  	at com.directvc.call.WebRtcEngine.initializePeerConnectionFactory(WebRtcEngine.kt:157)
  	at com.directvc.call.WebRtcEngine.<init>(WebRtcEngine.kt:149)
  	at com.directvc.MainActivity$webRtcEngineFactory$1.invoke(MainActivity.kt:166)
  	at com.directvc.call.RecoveryCoordinator.onPeerPresent(RecoveryCoordinator.kt:31)
  	at com.directvc.MainActivity.beginAcceptedCallHandshake(MainActivity.kt:1973)
  Caused by: java.lang.ClassNotFoundException: Didn't find class "org.webrtc.PeerConnectionFactoryJni" on path: DexPathList[...]
  	at dalvik.system.BaseDexClassLoader.findClass(BaseDexClassLoader.java:259)
  ```
- **Root Cause**:
  `libwebrtc.aar` bundles `classes.jar` containing only the top-level WebRTC Java source files, but omitted all generated Chromium JNI bindings (`generated_*_jni_java.javac.jar` in `out/Release-arm64/obj/sdk/android/`). Line 328 of `PeerConnectionFactory.java` invokes:
  ```java
  PeerConnectionFactoryJni.get().initializeAndroidGlobals();
  ```
  Because `PeerConnectionFactoryJni.class` does not exist in the APK DEX files, ART aborts with a fatal `NoClassDefFoundError`.

### Recommended Remediation
- Merge the 19 compiled JNI binding JARs (`/home/developer/webrtc_build/src/out/Release-arm64/obj/sdk/android/generated_*.javac.jar` and `obj/third_party/jni_zero/`) into `classes.jar` inside [`app/libs/libwebrtc.aar`](https://github.com/stark0908/directvc/blob/main/app/libs/libwebrtc.aar).

---

## Bug 03: Ephemeral "Awaiting Approval" State Lost Across App Restart (Premature Transition to Call Mode & 4403 Error Dialog)

### Description
> After completing the pairing exchange, if the app process is recreated or restarted before the Azure terminal command `directvc approve <code>` is executed, the app bypasses the approval screen, connects in call mode, receives server rejection `4403`, and displays a misleading error dialog: `"Key Not Approved / This device is not approved by server / PAIR AGAIN"`.

### Technical Details
- **Trigger**: Process recreation (recents swipe, activity destruction, low-memory kill) while keys are locked in storage but awaiting terminal approval.
- **Locations**:
  - [`MainActivity.kt#L510-L514`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/MainActivity.kt#L510-L514)
  - [`MainActivity.kt#L1820-L1830`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/MainActivity.kt#L1820-L1830)
- **Root Cause**:
  `pairing_locked = true` is persisted to disk storage in [`directvc_secure_prefs.xml`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/storage/SharedPreferencesAppStorage.kt), but whether the server has approved the pairing is kept **only in RAM** as `UiState.Pairing.AwaitingApproval`.
  On fresh launch, [`onPermissionsReady()`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/MainActivity.kt#L510-L514) checks `isPairedAndLocked()`, sees `true`, and jumps straight to `startCallFlow()` with `mode = "call"`. The server returns `4403` because approval is still pending, causing the app to display the modal "Key Not Approved / Pair Again" error dialog instead of waiting for approval.

### Recommended Remediation
- Persist a distinct `is_server_approved` boolean flag in `SharedPreferencesAppStorage`. Until the first successful `AUTH_OK` in call mode is confirmed, the app must restore to the "Awaiting Terminal Approval" UI state rather than attempting regular calls.
