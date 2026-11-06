package main

import (
	"fmt"
	"os"
)

func main() {
	if len(os.Args) < 2 {
		fmt.Println("Usage: directvc <up|down|pair|serve|pending|approve>")
		os.Exit(1)
	}
}
