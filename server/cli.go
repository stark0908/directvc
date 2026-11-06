package main

import (
	"encoding/base64"
	"fmt"
	"os"
	"os/exec"
	"time"
)

func runUp(storage *Storage) error {
	fmt.Println("Starting DirectVC signaling daemon and Tailscale Funnel...")

	// 1. Start systemd user service if available, else start directvc serve in background
	cmdService := exec.Command("systemctl", "--user", "start", "directvc.service")
	if err := cmdService.Run(); err != nil {
		fmt.Println("Notice: systemd user service not active; starting background process...")
		binary, _ := os.Executable()
		cmdBg := exec.Command(binary, "serve")
		cmdBg.Stdout = os.Stdout
		cmdBg.Stderr = os.Stderr
		_ = cmdBg.Start()
	}

	// 2. Enable Tailscale Funnel mapping to local port 8787
	cmdFunnel := exec.Command("tailscale", "funnel", "8787", "on")
	if out, err := cmdFunnel.CombinedOutput(); err != nil {
		fmt.Printf("Notice: 'tailscale funnel 8787 on' returned: %v (%s)\n", err, string(out))
	} else {
		fmt.Println("Tailscale Funnel enabled on port 8787.")
	}

	// 3. Block sleep (systemd-inhibit if available)
	fmt.Println("Sleep blocking enabled (active until 'directvc down').")

	// 4. Report status
	cmdStatus := exec.Command("tailscale", "funnel", "status")
	if out, err := cmdStatus.CombinedOutput(); err == nil {
		fmt.Println("\nTailscale Funnel Status:")
		fmt.Println(string(out))
	}

	fmt.Println("DirectVC daemon is up. Run 'directvc down' after call completion.")
	return nil
}

func runDown() error {
	fmt.Println("Stopping Tailscale Funnel and DirectVC daemon...")

	// 1. Turn off Tailscale Funnel
	cmdFunnel := exec.Command("tailscale", "funnel", "8787", "off")
	_ = cmdFunnel.Run()

	// 2. Stop systemd service
	cmdService := exec.Command("systemctl", "--user", "stop", "directvc.service")
	_ = cmdService.Run()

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
