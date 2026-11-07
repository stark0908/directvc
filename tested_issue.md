# DirectVC Field & Device Test Issues

This document tracks bugs, edge cases, and crashes discovered during real-device testing (e.g. `ONE_PHONE_TEST.md` and `HUMAN_TESTS.md`).

---

## Issue #1: App Crash on Empty or Malformed Server URL

* **Date Reported:** 2026-11-07
* **Device:** Samsung Galaxy S24 (`SM-S921E`)
* **Severity:** Medium (Input Validation Crash)
* **Status:** Fixed in code (pending device confirmation)

### Description & Steps to Reproduce
1. Launch DirectVC on a physical phone.
2. Leave the server address input blank (or type a random string without a `ws://` or `wss://` scheme).
3. Tap **Start Pairing**.
4. The application crashes immediately.

### Observed Diagnostic Log
Captured via `adb exec-out run-as com.directvc.debug cat files/logs/directvc.log`:
```text
2026-11-07T14:26:26.169Z [APP_CRASH] type=IllegalArgumentException class=com.directvc.net.SignalingClient method=connect line=113
2026-11-07T14:27:12.237Z [APP_CRASH] type=IllegalArgumentException class=com.directvc.net.SignalingClient method=connect line=113
2026-11-07T14:27:44.038Z [APP_CRASH] type=IllegalArgumentException class=com.directvc.net.SignalingClient method=connect line=113
```

### Root Cause
In `SignalingClient.kt` at line 113:
```kotlin
val request = Request.Builder().url(serverUrl).build()
```
OkHttp’s `Request.Builder().url()` throws an unhandled `IllegalArgumentException: unexpected url: ...` when passed an empty string or a URL without a valid scheme. Because `connect()` did not catch this exception, it escalated to an uncaught crash.

### Target Fix
1. **Defensive Connect:** Wrap `Request.Builder().url(serverUrl)` inside a `try/catch (t: Throwable)` block in `SignalingClient.connect()`. On exception, set `socketState = SocketState.DISCONNECTED` and invoke `handleConnectionFailed("Invalid server address")`.
2. **UI Validation:** In `MainActivity.startPairingFlow()`, validate that the input string is not empty and begins with `ws://` or `wss://`. If invalid, present an on-screen dialog/toast prompting the user to enter a valid address rather than attempting connection.
3. **Unit Tests:** Add unit tests in `SignalingClientTest.kt` asserting that calling `connect()` with blank or invalid strings fails safely without throwing exceptions.
