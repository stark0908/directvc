package main

import (
	"encoding/base64"
	"errors"
	"fmt"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"
)

// execCommand allows tests to mock command execution.
var execCommand = exec.Command

// checkDaemonListening confirms the daemon is accepting connections on 127.0.0.1:8787.
var checkDaemonListening = func() error {
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		conn, err := net.DialTimeout("tcp", "127.0.0.1:8787", 200*time.Millisecond)
		if err == nil {
			conn.Close()
			return nil
		}
		time.Sleep(100 * time.Millisecond)
	}
	return errors.New("daemon port 8787 unreachable on 127.0.0.1")
}

// checkSleepInhibitorHeld confirms an active sleep inhibitor is held for DirectVC (including lid switch).
var checkSleepInhibitorHeld = func() error {
	cmd := execCommand("systemd-inhibit", "--list")
	out, err := cmd.CombinedOutput()
	if err != nil {
		return fmt.Errorf("failed to query systemd-inhibit: %v (%s)", err, strings.TrimSpace(string(out)))
	}
	outStr := string(out)
	if (!strings.Contains(outStr, "DirectVC") && !strings.Contains(outStr, "directvc")) ||
		(!strings.Contains(outStr, "sleep") && !strings.Contains(outStr, "handle-lid-switch")) {
		return errors.New("sleep inhibitor not held by DirectVC (check systemd-inhibit permissions)")
	}
	return nil
}

func getPidFile(storage *Storage) string {
	if storage != nil && storage.stateDir != "" {
		return filepath.Join(storage.stateDir, "daemon.pid")
	}
	home, err := os.UserHomeDir()
	if err != nil {
		return "/tmp/directvc_daemon.pid"
	}
	return filepath.Join(home, ".local", "state", "directvc", "daemon.pid")
}

func checkTailscaleRunning() error {
	cmd := execCommand("tailscale", "status")
	out, err := cmd.CombinedOutput()
	if err != nil || strings.Contains(string(out), "Tailscale is stopped") || strings.Contains(string(out), "Logged out") {
		fmt.Println("Tailscale is stopped. Start it with:")
		fmt.Println("  sudo systemctl start tailscaled")
		return fmt.Errorf("step 'check Tailscale': Tailscale is not running (%v: %s)", err, strings.TrimSpace(string(out)))
	}
	return nil
}

func runUp(storage *Storage) error {
	fmt.Println("Starting DirectVC signaling daemon and Tailscale Funnel...")

	// 1. Check Tailscale is active before proceeding
	if err := checkTailscaleRunning(); err != nil {
		return err
	}

	// 2. Start daemon (systemd service or background fallback with systemd-inhibit)
	cmdService := execCommand("systemctl", "--user", "start", "directvc.service")
	if err := cmdService.Run(); err != nil {
		fmt.Println("Notice: systemd user service not active; starting background process with sleep inhibitor...")
		binary, err := os.Executable()
		if err != nil {
			return fmt.Errorf("step 'start daemon': failed to get executable path: %w", err)
		}

		var cmdBg *exec.Cmd
		if _, err := exec.LookPath("systemd-inhibit"); err == nil {
			cmdBg = execCommand("systemd-inhibit", "--what=sleep:handle-lid-switch", "--who=DirectVC", "--why=DirectVC signaling daemon", binary, "serve")
		} else {
			cmdBg = execCommand(binary, "serve")
		}
		cmdBg.Stdout = os.Stdout
		cmdBg.Stderr = os.Stderr
		if err := cmdBg.Start(); err != nil {
			return fmt.Errorf("step 'start daemon': failed to start background daemon: %w", err)
		}

		pidFile := getPidFile(storage)
		_ = os.MkdirAll(filepath.Dir(pidFile), 0700)
		if err := os.WriteFile(pidFile, []byte(strconv.Itoa(cmdBg.Process.Pid)), 0600); err != nil {
			return fmt.Errorf("step 'start daemon': failed to write pid file: %w", err)
		}
		fmt.Printf("Started background DirectVC daemon [PID %d] with sleep inhibition.\n", cmdBg.Process.Pid)
	} else {
		fmt.Println("Started directvc.service via systemd.")
	}

	// 3. Confirm daemon is listening on 127.0.0.1:8787
	if err := checkDaemonListening(); err != nil {
		return fmt.Errorf("step 'confirm daemon listening': %w", err)
	}
	fmt.Println("Confirmed DirectVC daemon is listening on 127.0.0.1:8787.")

	// 4. Confirm sleep inhibitor is held
	if err := checkSleepInhibitorHeld(); err != nil {
		return fmt.Errorf("step 'confirm sleep inhibitor active': %w", err)
	}
	fmt.Println("Confirmed sleep inhibitor is active (lid close and sleep blocked).")

	// 5. Enable Tailscale Funnel mapping to local port 8787 using installed syntax
	cmdFunnel := execCommand("tailscale", "funnel", "--bg", "--yes", "8787")
	if out, err := cmdFunnel.CombinedOutput(); err != nil {
		return fmt.Errorf("step 'enable Tailscale Funnel': %v (%s)", err, strings.TrimSpace(string(out)))
	}
	fmt.Println("Tailscale Funnel enabled on port 8787.")

	// 6. Report status
	cmdStatus := execCommand("tailscale", "funnel", "status")
	out, err := cmdStatus.CombinedOutput()
	if err != nil {
		return fmt.Errorf("step 'report Tailscale Funnel status': %v (%s)", err, strings.TrimSpace(string(out)))
	}
	fmt.Println("\nTailscale Funnel Status:")
	fmt.Println(string(out))

	fmt.Println("DirectVC daemon is up. Run 'directvc down' after call completion.")
	return nil
}

func runDown(storage *Storage) error {
	fmt.Println("Stopping Tailscale Funnel and DirectVC daemon...")
	var stepErrors []string

	// 1. Turn off Tailscale Funnel using installed syntax: tailscale funnel reset
	cmdFunnel := execCommand("tailscale", "funnel", "reset")
	if out, err := cmdFunnel.CombinedOutput(); err != nil {
		stepErrors = append(stepErrors, fmt.Sprintf("step 'stop Tailscale Funnel': %v (%s)", err, strings.TrimSpace(string(out))))
	}

	// 2. Stop systemd service if running or active
	cmdIsActive := execCommand("systemctl", "--user", "is-active", "--quiet", "directvc.service")
	if err := cmdIsActive.Run(); err == nil {
		cmdService := execCommand("systemctl", "--user", "stop", "directvc.service")
		if out, err := cmdService.CombinedOutput(); err != nil {
			stepErrors = append(stepErrors, fmt.Sprintf("step 'stop systemd service directvc.service': %v (%s)", err, strings.TrimSpace(string(out))))
		}
	} else {
		cmdService := execCommand("systemctl", "--user", "stop", "directvc.service")
		if out, err := cmdService.CombinedOutput(); err != nil {
			outStr := strings.TrimSpace(string(out))
			if !strings.Contains(outStr, "not loaded") && !strings.Contains(outStr, "not found") {
				stepErrors = append(stepErrors, fmt.Sprintf("step 'stop systemd service directvc.service': %v (%s)", err, outStr))
			}
		}
	}

	// 3. Stop background fallback process if running
	pidFile := getPidFile(storage)
	if data, err := os.ReadFile(pidFile); err == nil {
		pidStr := strings.TrimSpace(string(data))
		if pid, err := strconv.Atoi(pidStr); err == nil && pid > 0 {
			if proc, err := os.FindProcess(pid); err == nil {
				if err := proc.Signal(syscall.SIGTERM); err != nil && !errors.Is(err, os.ErrProcessDone) && !strings.Contains(err.Error(), "process already finished") {
					stepErrors = append(stepErrors, fmt.Sprintf("step 'stop fallback daemon': %v", err))
				}
			}
		}
		_ = os.Remove(pidFile)
	}

	if len(stepErrors) > 0 {
		return errors.New(strings.Join(stepErrors, "; "))
	}

	fmt.Println("DirectVC daemon and Funnel are offline. Sleep block released.")
	return nil
}

func runPair(storage *Storage) error {
	fmt.Println("Opening DirectVC pairing window for 10 minutes...")
	cancelled, err := storage.OpenPairingWindow(10 * time.Minute)
	if err != nil {
		return fmt.Errorf("failed to open pairing window: %w", err)
	}
	if cancelled {
		fmt.Println("Note: an earlier pairing was still waiting for approval. It has been cancelled.")
	}
	fmt.Println("Pairing window is now OPEN for 10 minutes (3 attempt limit).")
	fmt.Println("Both users can now tap 'Start Pairing' on their phones.")
	return nil
}

func runPending(storage *Storage) error {
	pending, err := storage.LoadPendingPair()
	if err != nil {
		return fmt.Errorf("error reading pending pairing: %w", err)
	}
	if pending == nil {
		fmt.Println("No completed pairings pending approval.")
		return nil
	}

	expiresIn := time.Until(time.Unix(pending.ExpiresUnix, 0)).Round(time.Second)
	fmt.Println("=== Pending Pairing Awaiting Approval ===")
	fmt.Printf("Verification Code : %s\n", pending.Code)
	fmt.Printf("Expires In        : %v\n", expiresIn)

	for i, k := range pending.Keys {
		kDer, _ := base64.RawURLEncoding.DecodeString(k)
		fmt.Printf("Device %d Key Fingerprint: %s\n", i+1, KeyFingerprint(kDer))
	}
	fmt.Printf("\nTo approve, run: directvc approve %s\n", pending.Code)
	return nil
}

func runApprove(storage *Storage, code string) error {
	if code == "" {
		return fmt.Errorf("usage: directvc approve <code>")
	}

	others, err := storage.ApprovePending(code)
	if err != nil {
		return fmt.Errorf("approval rejected: %w", err)
	}

	fmt.Printf("Pairing approved successfully with code %s.\n", code)
	fmt.Println("Pair added to ~/.config/directvc/approved_pairs.json. Other pairs are unchanged.")
	if len(others) > 0 {
		fmt.Println("\nThese phones are also in other approved pairs:")
		printPairs(others)
		fmt.Println("If a phone was reset or replaced, remove its old pair with 'directvc revoke <pair-id>'.")
		fmt.Println("App versions before 2.2 only work while their phone is in one pair.")
	}
	return nil
}

func runRevoke(storage *Storage) error {
	if err := storage.RevokeAll(); err != nil {
		return fmt.Errorf("failed to revoke approved pairs: %w", err)
	}
	fmt.Println("All approved pairs revoked and pending pairings cleared.")
	fmt.Println("Any subsequent connection will be rejected until a new pair is approved via 'directvc approve'.")
	return nil
}

func runList(storage *Storage) error {
	pairs, err := storage.LoadPairs()
	if err != nil {
		return fmt.Errorf("error reading approved pairs: %w", err)
	}
	if len(pairs) == 0 {
		fmt.Println("No approved pairs.")
		return nil
	}
	printPairs(pairs)
	return nil
}

func printPairs(pairs []Pair) {
	for _, p := range pairs {
		a, _ := base64.RawURLEncoding.DecodeString(p[0])
		b, _ := base64.RawURLEncoding.DecodeString(p[1])
		fmt.Printf("%s  %s <-> %s\n", p.ID(), KeyFingerprint(a), KeyFingerprint(b))
	}
}

func runRevokePair(storage *Storage, id string) error {
	if err := storage.RevokePair(id); err != nil {
		return fmt.Errorf("failed to revoke pair: %w", err)
	}
	fmt.Printf("Pair %s revoked. Connected phones are updated within a few seconds.\n", id)
	return nil
}
