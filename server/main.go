package main

import (
	"context"
	"fmt"
	"os"
	"os/signal"
	"syscall"
)

func main() {
	if len(os.Args) < 2 {
		printUsage()
		os.Exit(1)
	}

	storage, err := NewStorage("", "")
	if err != nil {
		fmt.Fprintf(os.Stderr, "Storage initialization error: %v\n", err)
		os.Exit(1)
	}

	command := os.Args[1]
	switch command {
	case "up":
		if err := runUp(storage); err != nil {
			fmt.Fprintf(os.Stderr, "Error: %v\n", err)
			os.Exit(1)
		}

	case "down":
		if err := runDown(storage); err != nil {
			fmt.Fprintf(os.Stderr, "Error: %v\n", err)
			os.Exit(1)
		}

	case "pair":
		if err := runPair(storage); err != nil {
			fmt.Fprintf(os.Stderr, "Error: %v\n", err)
			os.Exit(1)
		}

	case "pending":
		if err := runPending(storage); err != nil {
			fmt.Fprintf(os.Stderr, "Error: %v\n", err)
			os.Exit(1)
		}

	case "approve":
		code := ""
		if len(os.Args) >= 3 {
			code = os.Args[2]
		}
		if err := runApprove(storage, code); err != nil {
			fmt.Fprintf(os.Stderr, "Error: %v\n", err)
			os.Exit(1)
		}

	case "revoke":
		if err := runRevoke(storage); err != nil {
			fmt.Fprintf(os.Stderr, "Error: %v\n", err)
			os.Exit(1)
		}

	case "serve":
		srv := NewServer(storage, func() {
			fmt.Println("Daemon idle timeout reached (4 hours without activity). Shutting down.")
			os.Exit(0)
		})

		httpServer, _, err := srv.StartListening("127.0.0.1:8787")
		if err != nil {
			fmt.Fprintf(os.Stderr, "Failed to start listener on 127.0.0.1:8787: %v\n", err)
			os.Exit(1)
		}
		fmt.Println("DirectVC daemon listening on 127.0.0.1:8787/ws")

		sigChan := make(chan os.Signal, 1)
		signal.Notify(sigChan, os.Interrupt, syscall.SIGTERM)
		<-sigChan

		_ = httpServer.Shutdown(context.Background())
		fmt.Println("DirectVC daemon shut down cleanly.")

	default:
		printUsage()
		os.Exit(1)
	}
}

func printUsage() {
	fmt.Println("DirectVC Signaling Daemon CLI")
	fmt.Println("\nUsage:")
	fmt.Println("  directvc up               Start daemon and Funnel, block sleep, report status")
	fmt.Println("  directvc down             Stop Funnel and daemon, release sleep block")
	fmt.Println("  directvc pair             Open pairing slot for 10 minutes")
	fmt.Println("  directvc pending          Show pending pairing awaiting approval")
	fmt.Println("  directvc approve <code>   Authorize pending pairing with 8-digit code")
	fmt.Println("  directvc revoke           Wipe all approved keys and pending pairings immediately")
	fmt.Println("  directvc serve            Run daemon server process (for directvc.service)")
}
