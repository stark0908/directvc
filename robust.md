# DirectVC Other-Phone Robustness Plan

**Status:** Plan only. Nothing here is implemented yet.

## 1. Goal

DirectVC should work if one or both phones are replaced by another modern Android phone.

The app stays a private app for **two phones at a time**. This plan changes which phones can be used. It doesn't add more users.

### Rules

1. **No new dependencies:** no third-party SDKs, cloud services or analytics.
2. **No loss on the current phones:** the OnePlus 12R and Samsung S24 must keep their hardware HEVC, 1080p and low latency.
3. **No weaker security:** a phone that can't meet the security rules must stop with a clear error. It must not fall back to something weaker.
4. **Check the phone, don't guess from its name:** use Android's reported capabilities, not model or chip names.
5. **Keep it simple:** no capability tiers saved to storage, and no per-brand code. Query the phone when needed.

### Supported Phones

| Requirement | Why |
|---|---|
| Android 13 or newer | X25519 is documented for `KeyAgreement` from API 33. See Section 3.1 |
| 64-bit ARM (`arm64-v8a`) | The custom WebRTC library is built only for this |
| Hardware-backed Android Keystore | The identity key must stay in secure hardware |
| Hardware AVC or HEVC encoder and decoder for video | Software video stays disabled. Without both, the call is audio only |

---

## 2. Checked Against the Code

| Original Claim | Result | Correction |
|---|---|---|
| The app crashes on a blank or malformed address | **True** | Logged on the S24 in `tested_issue.md`. The original fix would retry forever and allowed `ws://` |
| Missing StrongBox causes a crash in `sign()` | **Not proven** | `generateIdentityKey()` already falls back to TEE. No Snapdragon 7 Gen 3 log is recorded. Reset has a confirmed crash path, covered in Section 3.2 |
| Failed StrongBox generation leaves a broken alias | **Not proven** | Automatic delete and regenerate is unsafe, as Section 3.2 explains |
| Codec selection is Qualcomm-only | **True, and worse** | See Section 3.3 |
| Intra-refresh is set without checking support | **True** | The planned 1-second keyframe fallback would hurt quality. See Section 3.4 |
| Screen share depends on the phone model | **Mostly false** | Other shapes already use general math. Removing the special cases still gives 874 and 886 |
| Hardware AVC exists on 100% of Android phones | **False** | Android doesn't guarantee this. The app needs an audio-only path |
| Signaling uses ChaCha20-Poly1305 | **False** | The code and `DESIGN.md` use AES-256-GCM |
| Any Android 10+ phone can work | **False** | Blocked by X25519 on older versions, and by the arm64-only build |
| +0 KB, +1.5 ms, 0.0% runtime cost | **Unmeasured** | Removed. Measure on the phones |
| Tensor, Exynos and MediaTek codec names | **Unverified** | Tests must use capability flags, not guessed names |

---

## 3. Required Changes

### 3.1 Android Version

**File:** `app/build.gradle`

`SessionCrypto` uses `KeyPairGenerator`, `KeyFactory` and `KeyAgreement` with `X25519`. Android documents XDH for `KeyAgreement` from API 33, but the app's `minSdk` is 29. Android 10–12 phones may fail when a session starts.

**Change:** set `minSdk` to 33.

Supporting Android 10–12 would need a third-party crypto library, which breaks Rule 1. Revisit this only if a real phone needs it.

### 3.2 Identity Key

**Files:** `crypto/IdentityKeyManager.kt`, `MainActivity.kt`, `pairing/PairingManager.kt`

**Confirmed bug on every phone:** Reset deletes the key, but `MainActivity` keeps the same signer. The key is only created when that signer is constructed. Pairing again without restarting the app reaches `cert.publicKey` with a null certificate and crashes.

**Changes:**

1. Create a new key immediately after Reset, or create it on the next use if it is missing.
2. Replace the unsafe casts with clear handling:
   - Key **missing** and no pinned peer: create a key.
   - Key **missing** with a pinned peer: clear the pin and show "Pair again". The old pairing can't work without the old key.
   - Keystore **error**: show an error and allow a retry. **Never delete the key.** A temporary failure must not destroy the phone's identity.
3. Skip the StrongBox attempt when `FEATURE_STRONGBOX_KEYSTORE` is absent.
4. Keep the existing StrongBox-to-TEE fallback and 300 ms benchmark. They run only while creating a new key, before it is pinned.
5. After creating a key, read `KeyInfo.securityLevel`:
   - Accept StrongBox, TEE or unknown-secure.
   - Refuse software keys and stop with a clear error.

**Never change the identity key silently.** The other phone and daemon have pinned it, so a replacement must go through pairing and `directvc approve`.

**Security effect:** TEE keys still can't be exported in normal use. StrongBox gives stronger protection against physical attacks, so a phone using TEE accepts a small and known reduction.

### 3.3 Video Codecs

**Files:** `media/CodecUtils.kt`, `media/CustomHardwareVideoEncoderFactory.kt`, `media/CustomHardwareVideoDecoderFactory.kt`, `org/webrtc/DirectVcMediaCodecCustomizer.java`

**Current problems:**

| Problem | Effect | Affects Current Phones |
|---|---|---|
| H.265 and H.264 are advertised without checking the phone | The call can agree on a codec the phone can't run | No, if both are Qualcomm |
| `createEncoder` and `createDecoder` always use `c2.qti.*` names | Video fails on non-Qualcomm phones | No, if both are Qualcomm |
| The WebRTC delegate rejects H.265 encoders and only allows `OMX.qcom.` or `OMX.Exynos.` H.264 prefixes | The fallback can't rescue a non-Qualcomm phone | Yes, for recovery |
| The codec object is created before the codec is opened | The `?:` fallback doesn't run when the name doesn't exist | No, if both are Qualcomm |
| The surface format is `COLOR_QCOM_FORMATYUV420PackedSemiPlanar32m` | WebRTC's own factory uses `COLOR_FormatSurface` here. Surface input may fail | **Possibly. Not tested** |
| The encoder restart creates a new encoder but never calls `initEncode` | The one-time recovery can't work. Check the decoder too | **Yes** |
| `isSoftwareCodec` searches for `sw` inside names | A hardware codec can be wrongly rejected | Unknown |

**Selection rule:**

1. List codecs with `MediaCodecList(REGULAR_CODECS)`.
2. Keep a codec only if all of these are true:
   - `isHardwareAccelerated` is true
   - `isSoftwareOnly` is false
   - `isAlias` is false
   - The name doesn't end in `.secure`
   - For encoders, it supports `COLOR_FormatSurface`
3. Offer **H.265** only if this phone has both a hardware encoder and decoder for it.
4. Offer **H.264** only if this phone has both a hardware encoder and decoder for it.
5. List H.265 first. Both factories must return the same list, so both call directions use one codec.
6. If neither is available, make an audio-only call, show "Video isn't supported on this phone", and log it.

| Phone A | Phone B | Result |
|---|---|---|
| HEVC + AVC | HEVC + AVC | H.265 |
| HEVC + AVC | AVC only | H.264 |
| AVC only | AVC only | H.264 |
| Video codecs | No hardware video | Audio only |

Remove the old `Build.VERSION` branch from the original plan, because `isHardwareAccelerated` always exists on supported versions.

**Other changes:**

- Pass the selected real codec name into `DirectVcMediaCodecCustomizer`.
- Use `MediaCodecUtils.selectColorFormat(TEXTURE_COLOR_FORMATS, caps)` for the surface format, and `ENCODER_COLOR_FORMATS` for the YUV format.
- Restart a failed codec through the same customized path, and call `initEncode` or `initDecode` with the saved settings and callback.
- Keep the existing limit of one restart, and keep audio running if it fails.
- Replace the `Qualcomm` method names. Delete the `QTI_*` constants from code paths once nothing uses them.

### 3.4 Encoder and Decoder Settings

**File:** `org/webrtc/DirectVcMediaCodecCustomizer.java`

The current `try/catch` blocks protect only `format.setInteger()`, which doesn't fail. A rejected setting fails later in `codec.configure()`.

**Changes:**

1. Set `KEY_INTRA_REFRESH_PERIOD` only if `FEATURE_IntraRefresh` is supported.
2. Set `KEY_LOW_LATENCY` only if `FEATURE_LowLatency` is supported.
3. Keep `KEY_PRIORITY = 0`.
4. If `codec.configure()` rejects the optional settings, call `codec.reset()`, remove them, and configure once more.

**Don't add a 1-second keyframe fallback.** Frequent keyframes use extra bitrate and can cause visible quality pulses. Without intra-refresh, keep the 3600-second interval and let the existing keyframe requests recover lost video.

### 3.5 Video and Screen Sizes

**Files:** `media/ScreenShareConfig.kt`, `MainActivity.kt`, `call/WebRtcEngine.kt`

The original plan's "round down to 16" would change the S24 from 886 to 880 and the 12R from 874 to 864. It would also break the current tests.

**Changes:**

1. Remove the `874` and `886` special cases. General math already gives those values for the current screen ratios.
2. Never scale up. A 1600-pixel screen stays at 1600 or below.
3. Round down using the selected encoder's `widthAlignment` and `heightAlignment`. Use 16 if that information isn't available.
4. Read the full display size from `WindowManager.maximumWindowMetrics`. `resources.displayMetrics` may exclude system bars or reflect split-screen size.
5. Check `videoCapabilities.areSizeAndRateSupported()` before starting:
   - Camera: 1920×1080 at 30 FPS, then 1280×720 at 30 FPS.
   - Screen: full size at 60 FPS, then 30 FPS, then a 1280-pixel longer side.
6. Log the camera or capture error in `startCameraCapture()`. It currently hides every failure.

### 3.6 Server Address

**Files:** `net/SignalingClient.kt`, `MainActivity.kt`

**Accept `wss://` only.** The app blocks cleartext traffic, and allowing `ws://` would be misleading.

```kotlin
object ServerAddress {
    fun isValid(raw: String): Boolean {
        val value = raw.trim()
        if (!value.startsWith("wss://", ignoreCase = true)) return false
        val url = ("https://" + value.substring(6)).toHttpUrlOrNull() ?: return false
        return url.host.isNotEmpty()
    }
}
```

1. **`startPairingFlow()`:** check the typed address before saving it. If the field is blank, use a valid saved address. Otherwise show "Enter a wss:// server address".
2. **`startCallFlow()`:** if the saved address is invalid, return to the Pair screen with the same message.
3. **`SignalingClient.connect()`:** catch `IllegalArgumentException`, set the state to disconnected, and report an invalid address through a new callback.

Don't use `handleConnectionFailed()` for this. It would retry a bad address forever.

### 3.7 Device Log

**File:** `log/DeviceLog.kt`

Add fixed safe events so a report from a new phone can be understood:

```text
[DEVICE] sdk=34 strongbox=false key_level=TEE
[DEVICE] encoder_hevc=<name> decoder_hevc=<name> encoder_avc=<name> decoder_avc=<name>
[DEVICE] camera_size=1920x1080 screen_size=1920x886 screen_fps=60
```

Don't log the server address, keys or other private data.

---

## 4. Things Not to Change

- Security: P-256 identity keys, X25519, AES-256-GCM signaling, DTLS 1.2 and SRTP AES-256-GCM.
- The ban on software video codecs.
- `clampDisplayRefreshRate()`. It already handles phones without a 120 Hz screen.
- Echo cancellation selection. It already checks for platform support, but each new phone still needs an echo test.
- The foreground service design.
- The two-phone approval model.

---

## 5. Using a New Phone

1. Install the **same signed release APK** on the new phone.
2. Run the checks in Section 7.
3. Reset the phone that is staying.
4. Run `directvc pair` on the laptop.
5. Pair both phones and compare the 8-digit code.
6. Run `directvc approve <code>` on the laptop.
7. The old phone stops working when the approved keys are replaced.

---

## 6. Work Order

| Phase | Work | Why This Order |
|---|---|---|
| 1 | Sections 3.1, 3.2 and 3.6 | Small changes that fix crashes on all phones |
| 2 | Sections 3.3 and 3.4 | Possible fixes for the current phones too |
| 3 | Sections 3.5 and 3.7 | Depends on the selected codec |
| 4 | Update the docs | See below |
| 5 | Device tests in Section 7 | Unit tests can't prove codec behavior |

Update these docs when the code changes:

- `DESIGN.md`: supported phones, Qualcomm-only codec rules and fixed sizes
- `CHECKLIST.md`: add these items as open work
- `DECISIONS.md`: record the `minSdk` and identity key rules
- `ONE_PHONE_TEST.md`: Step 4 searches only for `c2.qti` names
- `tested_issue.md`: update Issue #1 when it is fixed

---

## 7. Tests

### Unit Tests

- **Identity key:**
  - Reset, then pair without restarting the app.
  - Missing key with a pinned peer clears the pin.
  - A Keystore error never deletes the key.
  - A software key is refused.
- **Codec selection:** use fake capability data. Names shouldn't affect the result.
  - Hardware HEVC and AVC.
  - AVC only.
  - An encoder without a decoder.
  - No hardware codecs.
  - A hardware codec with `sw` in its name is accepted.
- **Codec restart:** the new codec receives `initEncode` or `initDecode` once.
- **Screen sizes:**
  - 12R gives 1920×874.
  - S24 gives 1920×886.
  - Alignment 16 rounds down.
  - Small screens never scale up.
  - Foldable and 16:9 shapes work.
- **Server address:** blank, plain text, `http://`, `ws://` and `wss://` without a host are rejected without a crash or retry.

### Before Using a New Phone

```bash
adb shell getprop ro.soc.model
adb shell getprop ro.build.version.sdk
adb shell getprop ro.product.cpu.abi
adb shell pm list features | grep -i strongbox
adb shell dumpsys media.player
```

Also check the current S24. `tested_issue.md` lists `SM-S921E`, while `DESIGN.md` assumes Snapdragon. Most Indian S24 phones use Exynos 2400, so confirm the chip with the first command.

### Real Device Matrix

Test the phones you actually use. There's no need to buy phones to fill this table.

| Test | Pass |
|---|---|
| Launch, pair and Reset | No crash |
| Log shows codec names | Hardware codec, never software |
| Current phone + new phone | Correct codec for both directions |
| Camera call | 1080p, or the expected lower size |
| Screen share | No green lines or crash, in portrait and landscape |
| Audio | Clear audio, no echo on speaker |
| Network switch | Recovers within the design limits |
| Cipher check | AES-256-GCM SRTP on both phones |
| Regression on 12R and S24 | Same codec, size and latency as before |

A new phone counts as supported only after it passes this table.

---

## 8. Open Risks

- **HEVC between different brands:** Qualcomm, Exynos and MediaTek streams may behave differently. H.264 may be needed for some pairs, and that needs real testing.
- **False hardware flags:** a phone may report support and still fail. The codec restart protects audio, but video may stop.
- **Thermal limits:** a mid-range phone may not hold 1080p or 60 FPS. Existing mitigation should reduce quality, but this needs testing.
- **Battery settings:** some brands stop background apps aggressively. Test a call with the screen off.
- **Installation warnings:** a new phone may show a Play Protect warning for a sideloaded app.
