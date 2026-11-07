package main

import (
	"encoding/base64"
	"errors"
	"fmt"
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

	// 3. Enable Tailscale Funnel mapping to local port 8787 using installed syntax
	cmdFunnel := execCommand("tailscale", "funnel", "--bg", "--yes", "8787")
	if out, err := cmdFunnel.CombinedOutput(); err != nil {
		return fmt.Errorf("step 'enable Tailscale Funnel': %v (%s)", err, strings.TrimSpace(string(out)))
	}
	fmt.Println("Tailscale Funnel enabled on port 8787.")

	// 4. Report status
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

	// 2. Stop systemd service if running
	cmdService := execCommand("systemctl", "--user", "stop", "directvc.service")
	_ = cmdService.Run()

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
	if err := storage.OpenPairingWindow(10 * time.Minute); err != nil {
		return fmt.Errorf("failed to open pairing window: %w", err)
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

	if err := storage.ApprovePending(code); err != nil {
		return fmt.Errorf("approval rejected: %w", err)
	}

	fmt.Printf("Pairing approved successfully with code %s.\n", code)
	fmt.Println("Approved keys updated in ~/.config/directvc/approved_keys.json.")
	return nil
}
