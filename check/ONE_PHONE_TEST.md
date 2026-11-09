# DirectVC One-Phone Test

This test checks the laptop server and the path from one real phone to it. It needs no code changes and no second person.

**Time:** about 30 minutes

## What You Need

- One phone: OnePlus 12R or Samsung S24
- A USB cable
- Mobile data on the phone
- The laptop on a working internet connection
- USB debugging turned on in the phone's Developer Options
- A screen lock on the phone

## What This Test Proves

- Funnel and WebSocket work over mobile data
- `directvc up`, `directvc pair` and `directvc down` work on the real laptop
- The sleep block holds with the lid closed
- Your phone has the HEVC hardware
- The app, permissions and logs work on a real phone

## What This Test Does Not Prove

- HEVC inside WebRTC
- DTLS and SRTP ciphers
- Finished pairing
- A real call, video quality or network recovery

Those need the second phone, or a separate HEVC self-test on this phone.

---

## Step 1: Set Up the Laptop

Do this once.

```bash
cd server
mkdir -p ~/.local/bin ~/.config/systemd/user
go build -o ~/.local/bin/directvc .
cp directvc.service ~/.config/systemd/user/
systemctl --user daemon-reload
```

**Pass:** no errors. `go build` prints nothing when it succeeds.

## Step 2: Install the App

Connect the phone by USB, and accept the debugging prompt on the phone.

```bash
adb devices
adb install -r ./app/build/outputs/apk/debug/app-debug.apk
```

**Pass:** `adb devices` lists the phone as `device`, and the install prints `Success`.

On a Samsung S24, Auto Blocker can block USB debugging or installation. Turn it off for the test, then turn it back on afterward.

## Step 3: Start the Server

```bash
sudo systemctl start tailscaled
~/.local/bin/directvc up
```

**Pass:** the output confirms all of these:

- The daemon is listening on `127.0.0.1:8787`
- The sleep block is active
- Funnel is enabled
- Funnel status shows your `https://…ts.net` address

Build your server address from it:

```text
wss://<your-address>.ts.net/ws
```

Keep this address private. Don't save it in the repository.

Also check the sleep block directly:

```bash
systemd-inhibit --list | grep -i directvc
```

**Pass:** a DirectVC entry appears.

## Step 4: Check the HEVC Hardware

```bash
adb shell dumpsys media.player | grep -iE "c2\.[a-z0-9]+\.(hevc|avc)|omx\.[a-z0-9]+\.video\.(encoder|decoder)\.(hevc|avc)"
```

If that shows nothing, run:

```bash
adb shell cat /vendor/etc/media_codecs*.xml | grep -iE "(c2|omx)\.[a-z0-9]+\.(video\.)?(encoder|decoder)?\.?hevc"
```

**Pass:** you see a hardware HEVC encoder and decoder (e.g. `c2.qti.hevc.encoder` on Qualcomm, `c2.sec.hevc.encoder` on Exynos, or `c2.google.hevc.encoder` on Tensor).

This only proves the phone has the hardware. It doesn't prove WebRTC can use it.

## Step 5: Start the Live Log

Leave this running in a second terminal, with the phone still connected by USB:

```bash
adb logcat -c
adb logcat -s DirectVC
```

## Step 6: Open the Pairing Window

```bash
~/.local/bin/directvc pair
```

**Pass:** it says the pairing window is open for 10 minutes.

## Step 7: Switch to Mobile Data

Turn off Wi-Fi on the phone, and check that mobile data is on. USB debugging keeps working.

## Step 8: Connect From the App

1. Open DirectVC.
2. Allow camera and microphone.
3. Enter your full `wss://…/ws` address.
4. Tap **Start Pairing**.

**Pass:** the live log and the small debug status line show these in order:

```text
[SIGNALING] status=OPEN
[SIGNALING] status=AUTH_OK
```

The main screen may keep saying "Connecting to pairing server…" after this. That's a known UI limitation, so trust `AUTH_OK` here.

Pairing won't finish because there is no second phone. This is expected.

## Step 9: Test the Lid

1. Note the time.
2. Close the lid for 1 minute.
3. Open the lid.
4. Check the system log:

```bash
journalctl -b --since "5 min ago" | grep -iE "suspend|sleep"
```

If that needs permission, add `sudo` at the start.

**Pass:** there's no `Suspending system` or `suspend entry` line in the last few minutes. A `Lid closed` line is fine.

Also confirm the phone stayed connected. The live log should show no `CLOSED_CODE` entry during that minute.

## Step 10: Stop the Server

```bash
~/.local/bin/directvc down
```

Then confirm everything stopped:

```bash
tailscale funnel status
systemctl --user is-active directvc.service
ss -ltn | grep 8787
systemd-inhibit --list | grep -i directvc
```

**Pass:**

- Funnel status shows no serve config
- The service is `inactive`
- The `ss` and `systemd-inhibit` commands print nothing

Check the phone too. The live log should show the connection closing.

## Step 11: Test Share Logs

**Share Logs** is hidden on the Pair screen. It appears on Waiting and error screens.

1. Watch for a Waiting or error screen after Step 10. If the button appears, tap it.
2. If it doesn't appear, close and reopen the app, and tap **Start Pairing** while the server is stopped. Wait for an error or Waiting screen, then tap **Share Logs**.
3. Send the file to yourself.
4. Check that it opens and isn't empty.

**Pass:** you receive `directvc-diagnostics.txt`, and it contains `[SIGNALING]` entries.

If the attachment is empty, note it. The app deletes its shared copy when the share flow returns, and some apps may read the file too late.

If the button never appears, use this debug-only command with USB connected:

```bash
adb exec-out run-as com.directvc.debug cat files/logs/directvc.log
```

Report that the button didn't appear.

## Step 12: Clean Up

1. Turn Wi-Fi back on.
2. Turn Samsung Auto Blocker back on, if you turned it off.
3. Stop the live log with `Ctrl+C`.
4. Optional: stop Tailscale.

```bash
sudo systemctl stop tailscaled
```

---

## If Something Fails

| Problem | What It Usually Means | What To Send |
|---|---|---|
| `directvc up` says Tailscale is stopped | `tailscaled` isn't running | Run the start command it prints, then try again |
| `directvc up` fails at the sleep block | Permission to block lid close was denied | The full `directvc up` output |
| `directvc up` fails at the daemon step | The service didn't start | `systemctl --user status directvc.service` and `journalctl --user -u directvc.service -n 50` |
| `directvc up` fails at Funnel | Funnel command or Tailscale problem | The full `directvc up` output and `tailscale funnel status` |
| `adb devices` shows `unauthorized` | The phone prompt wasn't accepted | Accept the prompt, then run it again |
| App never shows `OPEN` | Wrong address, or Funnel can't be reached | The address format without the real name, plus the live log |
| App shows `OPEN` but not `AUTH_OK` | The pairing window is closed or the slot is busy | The live log. Run `directvc pair` and try again |
| Live log shows `CLOSED_CODE_` | The server closed the connection | The full line with its code |
| Laptop suspended with the lid closed | The sleep block doesn't work | The `journalctl` and `systemd-inhibit --list` output |
| The HEVC codecs are missing | The phone may use different codec names | The full output from Step 4 |

## Results

Fill this in and send it back.

| Step | Result | Notes |
|---|---|---|
| Phone used | | |
| 1. Laptop setup | | |
| 2. App install | | |
| 3. `directvc up` | | |
| 4. HEVC hardware | | |
| 8. `OPEN` and `AUTH_OK` over mobile data | | |
| 9. Lid closed, laptop stayed awake | | |
| 10. `directvc down` stopped everything | | |
| 11. Share Logs worked | | |

Also send:

- Any exact error text
- The live log or shared log file

Before sending anything, check it for your `.ts.net` address and remove it.

## Next Step

If every step passes, the laptop and server path works.

The next test is the HEVC self-test on this phone, or the full two-phone call when the other person is available.
