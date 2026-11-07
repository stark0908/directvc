# DirectVC Rebuild & Signed APK Update Guide

This document specifies the exact, reproducible workflow for rebuilding the DirectVC signaling daemon and Android application, offline release signing, verifying binary provenance, and deploying updates across the OnePlus 12R (SM8550-AB) and Samsung Galaxy S24 (SM8650).

---

## 1. Prerequisites & Environment Setup

### 1.1 Tooling Requirements
* **OS:** Linux (Arch/Ubuntu/Debian) or macOS
* **JDK:** Java 17 (OpenJDK 17 or conda environment)
* **Android SDK:** API Level 34 (Android 14) with Android SDK Platform-Tools and Build-Tools `34.0.0`
* **Android NDK:** Version `26.1.10909125` or compatible
* **Go:** Go 1.22 or higher (for the signaling daemon)
* **Tailscale:** Tailscale daemon installed with Funnel entitlement enabled on the laptop

### 1.2 Environment Variables
Ensure the following variables are exported in your build shell:
```bash
export ANDROID_HOME="/path/to/android-sdk"
export JAVA_HOME="/path/to/jdk" # or your JDK 17 path
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/build-tools/34.0.0:$JAVA_HOME/bin:$PATH"
```

---

## 2. Signaling Daemon Build & Deployment

The signaling daemon is a single, zero-dependency static Go binary `directvc`.

### 2.1 Compiling the Daemon
From the repository root (`~/src/directvc`):
```bash
cd server
go test -v ./...
go build -ldflags="-s -w" -o directvc ./cmd/directvc
```

### 2.2 Systemd User Service Setup
Copy the binary to a user bin folder (e.g. `~/.local/bin/directvc`) and configure systemd:
```bash
mkdir -p ~/.config/systemd/user
cat << 'EOF' > ~/.config/systemd/user/directvc.service
[Unit]
Description=DirectVC Signaling Daemon
After=network.target

[Service]
ExecStart=%h/.local/bin/directvc serve
Restart=on-failure
RestartSec=5
StandardOutput=journal
StandardError=journal

[Install]
WantedBy=default.target
EOF

systemctl --user daemon-reload
```

### 2.3 Starting Daemon and Funnel
```bash
directvc up
```
This blocks system sleep during calls, starts the user service, turns on Funnel, and reports status. It cannot fully prove public access to `wss://<machine>.<tailnet>.ts.net/ws`, so a phone showing that the server is live is the real test.

---

## 3. Android Release Build

### 3.1 Clean and Assemble
Run the release assemble task without signing credentials configured in Gradle, guaranteeing that debug signing is never applied:
```bash
cd ~/src/directvc
JAVA_HOME="$JAVA_HOME" ./gradlew clean assembleRelease
```
The unsigned release artifact is output to:
`app/build/outputs/apk/release/app-release-unsigned.apk`

### 3.2 Inspect Artifact for Secrets and Debug Traces
Before signing, verify that the binary contains no embedded credentials, private keys, or debug signing:
```bash
# Verify it fails signature verification
apksigner verify app/build/outputs/apk/release/app-release-unsigned.apk
# Expected output: DOES NOT VERIFY (Missing META-INF/MANIFEST.MF)

# Disassemble classes and inspect for sensitive strings
dexdump -d app/build/outputs/apk/release/app-release-unsigned.apk | grep -i "BEGIN PRIVATE KEY"
# Expected output: empty (no matches)
```

---

## 4. Offline Release Signing Workflow

Per Section 3.5, the production release key is stored **strictly offline** on an encrypted, air-gapped USB drive or hardware token. It is never committed to git or stored on network-connected servers.

### 4.1 Generating the Dedicated Release Keystore (One-Time)
Run on an offline machine:
```bash
keytool -genkeypair -v \
  -keystore directvc-release.p12 \
  -alias directvc-release \
  -keyalg EC \
  -groupname secp256r1 \
  -validity 10000 \
  -storetype PKCS12
```
Store the passphrase in an offline password manager or physical vault.

### 4.2 Aligning the Unsigned APK
```bash
zipalign -v -p 4 \
  app/build/outputs/apk/release/app-release-unsigned.apk \
  DirectVC-aligned.apk
```

### 4.3 Signing with `apksigner`
Sign using APK Signature Scheme v2 and v3:
```bash
apksigner sign \
  --ks /media/offline/directvc-release.p12 \
  --ks-key-alias directvc-release \
  --out DirectVC.apk \
  DirectVC-aligned.apk
```

### 4.4 Verifying the Signed APK
```bash
apksigner verify --verbose --print-certs DirectVC.apk
```
Confirm:
* `Verified using v1 scheme (JAR signing): true`
* `Verified using v2 scheme (APK Signature Scheme v2): true`
* `Verified using v3 scheme (APK Signature Scheme v3): true`
* Signer Certificate contains your dedicated offline release identity, NOT `Android Debug`.

---

## 5. Deployment and Update Procedure

### 5.1 First-Install Voice SHA-256 Verification
When installing for the first time, Android has no prior certificate on device to verify against:
1. Generate the cryptographic hash on the host:
   ```bash
   sha256sum DirectVC.apk
   ```
2. Call the peer over a trusted cellular voice call (PSTN) and read the 64-character SHA-256 hash out loud.
3. Compare the checksum on both the OnePlus 12R and Samsung Galaxy S24 before proceeding with installation.

### 5.2 Samsung Galaxy S24 (Auto Blocker Procedure)
On Samsung One UI 6.0+, **Auto Blocker** blocks sideloaded apps from unauthorized sources:
1. Open **Settings** -> **Security and privacy** -> **Auto Blocker**.
2. Temporarily toggle Auto Blocker **OFF** (or authorize the file manager / ADB install source).
3. Sideload the APK via ADB or local storage:
   ```bash
   adb -s <samsung_s24_serial> install -r DirectVC.apk
   ```
4. Re-enable **Auto Blocker** in Settings.

### 5.3 OnePlus 12R Procedure
1. If installing via ADB:
   ```bash
   adb -s <oneplus_12r_serial> install -r DirectVC.apk
   ```
2. If installing via file manager, allow "Install unknown apps" when prompted.

### 5.4 In-Place Update Verification
For all future updates, Android's package manager enforces cryptographic certificate continuity:
* If an attacker attempts to substitute an APK signed by another key, Android rejects the install with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`.
* Existing Android Keystore pairing credentials in StrongBox / TEE and shared preferences are preserved intact across `-r` updates.

---

## 6. Monthly WebRTC Security Maintenance & Protocol Versioning

### 6.1 Monthly Vulnerability Monitoring
Schedule an automated or calendar check on the 1st of every month:
1. Review Chrome Releases Stable Channel updates:
   `https://chromereleases.googleblog.com/search/label/Stable%20Updates`
2. Check WebRTC native git repository commits and security trackers:
   `https://webrtc.googlesource.com/src/+log/main`
3. Cross-reference CVE identifiers impacting WebRTC codecs, RTP/SRTP packetizers, and STUN/ICE parsers.

### 6.2 Protocol Version Bumps
When security patches or breaking protocol changes are introduced:
1. Increment `PROTO_VERSION` in `app/src/main/java/com/directvc/crypto/SessionCrypto.kt`.
2. Increment `versionCode` and `versionName` in `app/build.gradle`.
3. If an updated client attempts to connect to a phone running an older build, the handshake automatically halts and displays **"Update Needed"** in the UI, preventing exploitation of legacy vulnerabilities.
