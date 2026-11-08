# Component State Decomposition & Exhaustive Permutation Matrix

This document defines the **formal state space** of the application. It breaks down the UI into **orthogonal state variables**, calculates their cross-combinations, and rigorously specifies the rendering and interaction rules for every edge case.

---

## 1. Orthogonal State Axis Decomposition

The client UI state is the cartesian product of **7 independent subsystems**:

```mermaid
graph TD
    Root["Application System State"]
    Root --> S1["1. Screen / Lifecycle Phase"]
    Root --> S2["2. Signaling Server Tunnel"]
    Root --> S3["3. Peer Transport / Presence"]
    Root --> S4["4. Local Media Capture"]
    Root --> S5["5. Remote Media Stream"]
    Root --> S6["6. Audio Hardware & Proximity"]
    Root --> S7["7. Modal & Overlays"]
```

### Axis 1: Screen / Lifecycle Phase ($S_1$)
| State Key | Visual Presentation | Primary Invariant |
| :--- | :--- | :--- |
| `PERMISSIONS` | Frameless prompt, bare "Continue" | Blocks media access until granted. |
| `PAIRING_SETUP` | 5 substates (2A Start, 2B Connect, 2C Code, 2D Approve, 2E Failed) | One-time cryptographic pairing. |
| `BOOT_CONNECTING` | Shared Standby layout, amber pulsing presence ring | Passive boot; auto-resolves to Standby. |
| `STANDBY_HOME` | Avatar 'U', "Waiting" or "Online", deliberate `[ Start Call ]` | Accidental call prevention; mutual consent. |
| `OUTGOING_CALL` | Avatar 'U', "Calling…", unblockable `[ Cancel Call ]` | Caller can abort at any second. |
| `INCOMING_CALL` | Avatar 'U' with ringing ripple, `[ Accept ]` & `[ Decline ]` | Callee holds full consent. |
| `ACTIVE_CALL` | Full-bleed video, PiP thumbnail, 5 floating action buttons | Media streaming; unblockable controls. |
| `CALL_ENDED` | Minimal summary card, `[ Return to Standby ]` | Clean termination summary. |

---

### Axis 2: Signaling Server Tunnel ($S_2$) — Left Dot (`● SVR`)
| State Key | Indicator | System Meaning | Media Impact |
| :--- | :--- | :--- | :--- |
| `SVR_CONNECTED` | 🟢 Green | WebSocket authenticated with signaling server. | None. |
| `SVR_RECONNECTING` | 🟡 Amber (pulsing) | WebSocket dropped; background backoff retry. | **Zero media impact** during active P2P calls. |
| `SVR_OFFLINE` | 🔴 Red | Server unreachable (DNS/Network down). | Blocks new calls; active P2P stays live. |

---

### Axis 3: Peer Transport / Presence ($S_3$) — Right Dot (`● PEER`)
| State Key | Indicator | System Meaning | Media Impact |
| :--- | :--- | :--- | :--- |
| `PEER_OFFLINE` | 🔴 Red | Peer not registered on signaling server. | Standby shows "Waiting for User…"; Start Call hidden. |
| `PEER_ONLINE` | 🟢 Green | Peer active on signaling server. | Standby shows "User is Online"; `[ Start Call ]` appears. |
| `PEER_P2P_DIRECT` | 🟢 Green | Direct DTLS-SRTP host/reflexive path live. | High-definition 60fps media streaming. |
| `PEER_P2P_RECOVERING` | 🟡 Amber | ICE connection dropped (e.g. Wi-Fi ➔ 5G handover). | **Media dims + 1-circle recovery spinner**. |
| `PEER_P2P_FAILED` | 🔴 Red | ICE restart timed out / path dead. | Prompt user to End Call or Retry. |

---

### Axis 4: Local Media Capture ($S_4$)
| State Variable | Values | Invariant |
| :--- | :--- | :--- |
| `MicState` | `UNMUTED` \| `MUTED` | Muted: hardware mic muted + mic button dark (`active-off`). |
| `CameraState` | `ON` \| `OFF` | Off: local camera stops + PiP shows dimmed mesh + cam button dark. |
| `ScreenShareState` | `INACTIVE` \| `ACTIVE` | Active: button glows green (`active-screen-share`). |
| `CameraFacing` | `FRONT` \| `BACK` | Tap flip button: 180° rotation feedback + camera swap. |
| `PipPosition` | `CORNER_TL` \| `TR` \| `BL` \| `BR` \| `STASHED_L` \| `STASHED_R` | Adaptive bottom inset (glides up when buttons show, down when hidden). |
| `FeedSwap` | `NORMAL` \| `SWAPPED` | Normal: Remote is full-bleed, Self is PiP. Swapped: Self is full-bleed, Remote is PiP. |

---

### Axis 5: Remote Media Stream ($S_5$)
| State Key | Visual Representation | Audio Behavior |
| :--- | :--- | :--- |
| `REMOTE_ACTIVE` | Full-bleed remote video stream. | Remote mic audio plays normally. |
| `REMOTE_PAUSED` | Centered pure `"U"` avatar circle (`#18181B`). | **Audio continues uninterrupted** (peer locked phone/pocket mode). |
| `REMOTE_MUTED` | Top timer/meta indicates mute or peer mic icon. | Silence from remote peer. |

---

### Axis 6: Audio Routing & Hardware Proximity ($S_6$)
| State Variable | Values | System Behavior |
| :--- | :--- | :--- |
| `AudioRoute` | `SPEAKER` \| `EARPIECE` \| `BLUETOOTH` | Managed in In-Call Settings (⚙). |
| `BluetoothHardware` | `AVAILABLE` \| `UNAVAILABLE` | When available, Bluetooth appears in Settings selector. |
| `ProximitySensor` | `FAR` (Display ON) \| `NEAR` (Display OFF) | **Call-scoped only**: Active *only* during InCall; 100% disabled elsewhere. |

---

### Axis 7: Modals & Overlays ($S_7$)
| Overlay Key | Z-Index | Dismiss Behavior |
| :--- | :--- | :--- |
| `NONE` | — | Base canvas interactive. |
| `SETTINGS_STANDBY` | `110` | Address edit, reset pairing, server save. |
| `SETTINGS_INCALL` | `110` | Context-aware: Audio routing (Speaker/Earpiece/BT), locks destructive inputs. |
| `DIAGNOSTICS_HUD` | `120` | Telemetry HUD. When opened from Settings, **stacks above Settings**; closing reveals Settings. |
| `PROXIMITY_BLACKOUT` | `200` | Full pitch-black overlay blocking all touch inputs during ear contact. |

---

## 2. In-Call Multi-State Collision Matrix

When multiple subsystems change state simultaneously, the UI must resolve priority deterministically. The matrix below defines every collision:

| State Combination | Visual Presentation | Audio State | In-Call Controls | Edge Case Resolution Rule |
| :--- | :--- | :--- | :--- | :--- |
| **Normal Call**<br>`P2P_DIRECT` + `REMOTE_ACTIVE` | Full-bleed video + floating PiP | Normal | All 5 buttons active | Standard operational state. |
| **Peer Pockets Phone**<br>`P2P_DIRECT` + `REMOTE_PAUSED` | Centered pure `"U"` avatar replaces video | Normal audio streaming | All 5 buttons active | Zero text clutter; avatar indicates camera is intentionally stopped. |
| **Network Handover**<br>`P2P_RECOVERING` + `REMOTE_ACTIVE` | Video dimmed 45% + 1 rotating circle | Audio buffer holds / reconnects | All 5 buttons active | Invariant 3: End Call is 100% responsive during network drops. |
| **Drop while Paused**<br>`P2P_RECOVERING` + `REMOTE_PAUSED` | Centered `"U"` avatar dimmed + 1 rotating circle | Audio reconnecting | All 5 buttons active | **Z-Index priority**: Recovery spinner (`z:26`) sits *above* paused avatar (`z:25`). |
| **Phone to Ear**<br>`PROXIMITY_NEAR` + any state | Pitch-black screen (`z:200`) | Audio routes to Earpiece | Touch disabled (no cheek hangs) | Ear sensor overrides all video rendering; lifting phone immediately restores view. |
| **Server Disconnects Mid-Call**<br>`SVR_OFFLINE` + `P2P_DIRECT` | Video & audio 100% smooth, Left dot turns 🔴 | Normal audio | All 5 buttons active | **Zero media impact**: Media flows host-to-host; signaling reconnects quietly. |
| **BT Headset Disconnects**<br>`BLUETOOTH_DISCONNECT` + in call | Media stays live | Seamless fallback to Loudspeaker (or Earpiece if at ear) | In Settings, BT button disables | Call never drops on audio accessory disconnect. |
| **Screen Share while Cam Off**<br>`ScreenShare ON` + `Cam OFF` | Remote sees screen share, local PiP shows muted icon | Normal | Screen share glows green | User knows their camera is private while sharing screen. |
| **Immersive Mode during Drop**<br>`OVERLAYS_HIDDEN` + `P2P_RECOVERING` | Controls remain hidden, video dims + spinner | Audio reconnecting | Tap reveals controls | User can tap anywhere to reveal controls and hang up. |

---

## 3. Full-Lifecycle State Flow Verification

```mermaid
stateDiagram-v2
    [*] --> Permissions: App First Run
    Permissions --> Pairing_Setup: Permissions Granted
    Pairing_Setup --> Standby: Cryptographic Pairing Complete

    Standby --> Boot_Connecting: App Restart / Server Reconnect
    Boot_Connecting --> Standby: Signaling Authenticated (Zero-jump)

    Standby --> OutgoingCall: User taps [ Start Call ]
    OutgoingCall --> Standby: Caller taps [ Cancel Call ]

    Standby --> IncomingCall: Peer initiates call
    IncomingCall --> Standby: Callee taps [ Decline ]

    OutgoingCall --> ActiveCall: Peer accepts
    IncomingCall --> ActiveCall: Callee taps [ Accept ]

    ActiveCall --> CallEnded: Either party taps [ End Call ]
    CallEnded --> Standby: Tap [ Return to Standby ]
```

---

## 4. Edge Cases Identified & Hardened

1. **Double-Modal Trap (Diagnostics over Settings):**
   * *Old behavior:* Opening Diagnostics closed Settings, dropping user on the call screen when dismissed.
   * *Hardened rule:* Diagnostics (`z:120`) stacks over Settings (`z:110`). Dismissing Diagnostics leaves Settings open.
2. **Layer Occlusion during Combined Remote Pause + P2P Recovery:**
   * *Old behavior:* Paused avatar sat at `z:25` with opaque black fill, masking the network spinner at `z:24`.
   * *Hardened rule:* Recovery overlay sits at `z:26`, cleanly spinning over live video AND paused avatars.
3. **Signaling Server vs. Media Conflation:**
   * *Old behavior:* Network drop toggle turned the Server dot amber and dimmed video.
   * *Hardened rule:* Server dot (`● SVR`) reflects signaling only (calls stay alive). Peer dot (`● PEER`) reflects direct media.
4. **Accidental Pocket Dials:**
   * *Old behavior:* Tapping anywhere on the standby avatar would dial immediately.
   * *Hardened rule:* Standby requires deliberate tap on `[ Start Call ]`, which renders *only* when peer is verified online.
5. **Cheek Hang-up Invariant:**
   * *Old behavior:* Touch events remained active during audio routing.
   * *Hardened rule:* Call-scoped proximity sensor blacks out display and locks touch inputs when phone is against ear.
