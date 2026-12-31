package main

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"sync"
	"time"
)

type ApprovedKeysFile struct {
	Keys []string `json:"keys"`
}

type PendingPairFile struct {
	Keys        []string `json:"keys"`
	Code        string   `json:"code"`
	ExpiresUnix int64    `json:"expires_unix"`
}

type PairingWindowState struct {
	ExpiresUnix    int64 `json:"expires_unix"`
	FailedAttempts int   `json:"failed_attempts"`
}

type Storage struct {
	mu            sync.RWMutex
	configDir     string
	stateDir      string
	approvedFile  string // pre-2.2 format, kept only for migration and rollback
	pairsFile     string
	lockFile      string
	pendingFile   string
	pairStateFile string
}

func NewStorage(baseConfigDir, baseStateDir string) (*Storage, error) {
	if baseConfigDir == "" {
		home, err := os.UserHomeDir()
		if err != nil {
			return nil, fmt.Errorf("failed to get home dir: %w", err)
		}
		baseConfigDir = filepath.Join(home, ".config", "directvc")
	}
	if baseStateDir == "" {
		home, err := os.UserHomeDir()
		if err != nil {
			return nil, fmt.Errorf("failed to get home dir: %w", err)
		}
		baseStateDir = filepath.Join(home, ".local", "state", "directvc")
	}

	if err := os.MkdirAll(baseConfigDir, 0700); err != nil {
		return nil, fmt.Errorf("failed to create config dir: %w", err)
	}
	if err := os.MkdirAll(baseStateDir, 0700); err != nil {
		return nil, fmt.Errorf("failed to create state dir: %w", err)
	}

	return &Storage{
		configDir:     baseConfigDir,
		stateDir:      baseStateDir,
		approvedFile:  filepath.Join(baseConfigDir, "approved_keys.json"),
		pairsFile:     filepath.Join(baseConfigDir, "approved_pairs.json"),
		lockFile:      filepath.Join(baseConfigDir, ".lock"),
		pendingFile:   filepath.Join(baseStateDir, "pending.json"),
		pairStateFile: filepath.Join(baseStateDir, "pairing_window.json"),
	}, nil
}

func (s *Storage) atomicWrite(targetPath string, data []byte) error {
	dir := filepath.Dir(targetPath)
	tmpFile, err := os.CreateTemp(dir, "tmp-*")
	if err != nil {
		return fmt.Errorf("failed to create temp file: %w", err)
	}
	tmpName := tmpFile.Name()
	defer os.Remove(tmpName)

	if err := tmpFile.Chmod(0600); err != nil {
		tmpFile.Close()
		return fmt.Errorf("failed to chmod temp file: %w", err)
	}

	if _, err := tmpFile.Write(data); err != nil {
		tmpFile.Close()
		return fmt.Errorf("failed to write temp file: %w", err)
	}

	if err := tmpFile.Sync(); err != nil {
		tmpFile.Close()
		return fmt.Errorf("failed to sync temp file: %w", err)
	}

	if err := tmpFile.Close(); err != nil {
		return fmt.Errorf("failed to close temp file: %w", err)
	}

	if err := os.Rename(tmpName, targetPath); err != nil {
		return fmt.Errorf("failed to rename temp file: %w", err)
	}
	directory, err := os.Open(dir)
	if err != nil {
		return fmt.Errorf("failed to open directory for sync: %w", err)
	}
	defer directory.Close()
	if err := directory.Sync(); err != nil {
		return fmt.Errorf("failed to sync directory: %w", err)
	}
	return nil
}

// OpenPairingWindow also cancels a completed pairing that was never approved, which
// would otherwise block the new one. It reports whether there was one.
func (s *Storage) OpenPairingWindow(duration time.Duration) (cancelled bool, err error) {
	err = s.withLock(func() error {
		pending, readErr := s.readPending()
		cancelled = readErr == nil && pending != nil
		if err := removeIfExists(s.pendingFile); err != nil {
			return err
		}
		data, err := json.Marshal(PairingWindowState{ExpiresUnix: time.Now().Add(duration).Unix()})
		if err != nil {
			return err
		}
		return s.atomicWrite(s.pairStateFile, data)
	})
	return cancelled, err
}

func (s *Storage) IsPairingWindowOpen() (bool, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()

	data, err := os.ReadFile(s.pairStateFile)
	if err != nil {
		if os.IsNotExist(err) {
			return false, nil
		}
		return false, err
	}

	var st PairingWindowState
	if err := json.Unmarshal(data, &st); err != nil {
		return false, err
	}

	if st.FailedAttempts >= 3 {
		return false, nil
	}
	if time.Now().Unix() > st.ExpiresUnix {
		return false, nil
	}
	return true, nil
}

func (s *Storage) RecordPairingFailure() error {
	return s.withLock(func() error {
		data, err := os.ReadFile(s.pairStateFile)
		if err != nil {
			return nil
		}

		var st PairingWindowState
		if err := json.Unmarshal(data, &st); err != nil {
			return nil
		}
		st.FailedAttempts++
		newData, err := json.Marshal(st)
		if err != nil {
			return err
		}
		return s.atomicWrite(s.pairStateFile, newData)
	})
}

func (s *Storage) LoadPendingPair() (*PendingPairFile, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.readPending()
}

func (s *Storage) readPending() (*PendingPairFile, error) {
	data, err := os.ReadFile(s.pendingFile)
	if err != nil {
		if os.IsNotExist(err) {
			return nil, nil
		}
		return nil, err
	}

	var p PendingPairFile
	if err := json.Unmarshal(data, &p); err != nil {
		return nil, err
	}

	if time.Now().Unix() > p.ExpiresUnix {
		return nil, nil
	}
	return &p, nil
}
