package main

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
)

func TestServerSetup(t *testing.T) {
	// Baseline setup test for Go server module
}

func TestHelperProcess(t *testing.T) {
	if os.Getenv("GO_WANT_HELPER_PROCESS") != "1" {
		return
	}
	defer os.Exit(0)

	args := os.Args
	for len(args) > 0 {
		if args[0] == "--" {
			args = args[1:]
			break
		}
		args = args[1:]
	}
	if len(args) == 0 {
		os.Exit(2)
	}

	cmd := args[0]
	sub := ""
	if len(args) > 1 {
		sub = args[1]
	}

	scenario := os.Getenv("TEST_SCENARIO")
	switch scenario {
	case "tailscale_stopped":
		if cmd == "tailscale" && sub == "status" {
			fmt.Fprintln(os.Stderr, "Tailscale is stopped")
			os.Exit(1)
		}
	case "funnel_up_fail":
		if cmd == "tailscale" && sub == "status" {
			fmt.Println("100.64.0.1  tesla  test@  linux  -")
			os.Exit(0)
		}
		if cmd == "systemctl" {
			os.Exit(1) // simulate user service not available, will use fallback
		}
		if cmd == "tailscale" && sub == "funnel" && args[2] == "--bg" {
			fmt.Fprintln(os.Stderr, "Funnel access denied in admin console")
			os.Exit(1)
		}
	case "funnel_down_fail":
		if cmd == "tailscale" && (sub == "reset" || (len(args) > 2 && args[2] == "reset")) {
			fmt.Fprintln(os.Stderr, "failed to reset funnel")
			os.Exit(1)
		}
	case "all_success":
		if cmd == "tailscale" && sub == "status" {
			fmt.Println("100.64.0.1  tesla  test@  linux  -")
			os.Exit(0)
		}
		if cmd == "tailscale" && sub == "funnel" {
			fmt.Println("Funnel active on 8787")
			os.Exit(0)
		}
		if cmd == "systemctl" {
			os.Exit(0)
		}
	}
}

func mockExec(scenario string) func(command string, args ...string) *exec.Cmd {
	return func(command string, args ...string) *exec.Cmd {
		cs := []string{"-test.run=TestHelperProcess", "--", command}
		cs = append(cs, args...)
		cmd := exec.Command(os.Args[0], cs...)
		cmd.Env = append(os.Environ(), "GO_WANT_HELPER_PROCESS=1", "TEST_SCENARIO="+scenario)
		return cmd
	}
}

func TestTailscaleStoppedExitsWithError(t *testing.T) {
	origExec := execCommand
	defer func() { execCommand = origExec }()
	execCommand = mockExec("tailscale_stopped")

	tmpDir := t.TempDir()
	storage, err := NewStorage(tmpDir, tmpDir)
	if err != nil {
		t.Fatalf("NewStorage failed: %v", err)
	}

	err = runUp(storage)
	if err == nil {
		t.Fatalf("expected runUp to fail when Tailscale is stopped, but got nil")
	}
	if !strings.Contains(err.Error(), "step 'check Tailscale'") {
		t.Errorf("expected error to name failed step 'check Tailscale', got: %v", err)
	}
}

func TestRunUpFunnelFailureNamesStep(t *testing.T) {
	origExec := execCommand
	defer func() { execCommand = origExec }()
	execCommand = mockExec("funnel_up_fail")

	tmpDir := t.TempDir()
	storage, err := NewStorage(tmpDir, tmpDir)
	if err != nil {
		t.Fatalf("NewStorage failed: %v", err)
	}

	err = runUp(storage)
	if err == nil {
		t.Fatalf("expected runUp to fail when Funnel fails, but got nil")
	}
	if !strings.Contains(err.Error(), "step 'enable Tailscale Funnel'") {
		t.Errorf("expected error to name failed step 'enable Tailscale Funnel', got: %v", err)
	}
}

func TestRunDownStopsFallbackProcessAndCleansPid(t *testing.T) {
	origExec := execCommand
	defer func() { execCommand = origExec }()
	execCommand = mockExec("all_success")

	tmpDir := t.TempDir()
	storage, err := NewStorage(tmpDir, tmpDir)
	if err != nil {
		t.Fatalf("NewStorage failed: %v", err)
	}

	// Start a dummy process to simulate the fallback daemon
	dummyCmd := exec.Command("sleep", "60")
	if err := dummyCmd.Start(); err != nil {
		t.Fatalf("failed to start dummy process: %v", err)
	}
	defer func() {
		if dummyCmd.Process != nil {
			_ = dummyCmd.Process.Kill()
		}
	}()

	pidFile := filepath.Join(storage.stateDir, "daemon.pid")
	if err := os.WriteFile(pidFile, []byte(strconv.Itoa(dummyCmd.Process.Pid)), 0600); err != nil {
		t.Fatalf("failed to write pid file: %v", err)
	}

	if err := runDown(storage); err != nil {
		t.Fatalf("runDown failed: %v", err)
	}

	// Check pid file was removed
	if _, err := os.Stat(pidFile); !os.IsNotExist(err) {
		t.Errorf("expected pid file to be removed, but it exists")
	}
}

func TestRunDownFunnelFailureNamesStep(t *testing.T) {
	origExec := execCommand
	defer func() { execCommand = origExec }()
	execCommand = mockExec("funnel_down_fail")

	tmpDir := t.TempDir()
	storage, err := NewStorage(tmpDir, tmpDir)
	if err != nil {
		t.Fatalf("NewStorage failed: %v", err)
	}

	err = runDown(storage)
	if err == nil {
		t.Fatalf("expected runDown to fail when Funnel reset fails, but got nil")
	}
	if !strings.Contains(err.Error(), "step 'stop Tailscale Funnel'") {
		t.Errorf("expected error to name failed step 'stop Tailscale Funnel', got: %v", err)
	}
}
