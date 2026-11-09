package main

import (
	"encoding/json"
	"errors"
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
	approvedFile  string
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

func (s *Storage) LoadApprovedKeys() ([]string, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()

	data, err := os.ReadFile(s.approvedFile)
	if err != nil {
		if os.IsNotExist(err) {
			return nil, nil
		}
		return nil, err
	}

	var f ApprovedKeysFile
	if err := json.Unmarshal(data, &f); err != nil {
		return nil, err
	}
	return f.Keys, nil
}

func (s *Storage) IsKeyApproved(b64Key string) (bool, error) {
	keys, err := s.LoadApprovedKeys()
	if err != nil {
		return false, err
	}
	if len(keys) == 0 {
		return false, nil
	}
	for _, k := range keys {
		if k == b64Key {
			return true, nil
		}
	}
	return false, nil
}

func (s *Storage) SaveApprovedKeys(keys []string) error {
	s.mu.Lock()
	defer s.mu.Unlock()

	f := ApprovedKeysFile{Keys: keys}
	data, err := json.MarshalIndent(f, "", "  ")
	if err != nil {
		return err
	}
	return s.atomicWrite(s.approvedFile, data)
}

func (s *Storage) OpenPairingWindow(duration time.Duration) error {
	s.mu.Lock()
	defer s.mu.Unlock()

	st := PairingWindowState{
		ExpiresUnix:    time.Now().Add(duration).Unix(),
		FailedAttempts: 0,
	}
	data, err := json.Marshal(st)
	if err != nil {
		return err
	}
	return s.atomicWrite(s.pairStateFile, data)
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
	s.mu.Lock()
	defer s.mu.Unlock()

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
}

func (s *Storage) ClosePairingWindow() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	return os.Remove(s.pairStateFile)
}

func (s *Storage) SavePendingPair(keys []string, code string, ttl time.Duration) error {
	s.mu.Lock()
	defer s.mu.Unlock()

	p := PendingPairFile{
		Keys:        keys,
		Code:        code,
		ExpiresUnix: time.Now().Add(ttl).Unix(),
	}
	data, err := json.MarshalIndent(p, "", "  ")
	if err != nil {
		return err
	}
	return s.atomicWrite(s.pendingFile, data)
}

func (s *Storage) LoadPendingPair() (*PendingPairFile, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()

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

func (s *Storage) ClearPendingPair() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	err := os.Remove(s.pendingFile)
	if err != nil && os.IsNotExist(err) {
		return nil
	}
	return err
}

func (s *Storage) ApprovePending(code string) error {
	pending, err := s.LoadPendingPair()
	if err != nil {
		return fmt.Errorf("failed to load pending pair: %w", err)
	}
	if pending == nil {
		return errors.New("no active pending pairing found or pairing expired")
	}

	if pending.Code != code {
		return errors.New("verification code mismatch")
	}

	// Update approved keys
	if err := s.SaveApprovedKeys(pending.Keys); err != nil {
		return fmt.Errorf("failed to save approved keys: %w", err)
	}

	_ = s.ClearPendingPair()
	_ = s.ClosePairingWindow()
	return nil
}

// RevokeAll clears all approved keys and pending pairing data atomically (CLIENT-SEC-01)
func (s *Storage) RevokeAll() error {
	s.mu.Lock()
	defer s.mu.Unlock()

	f := ApprovedKeysFile{Keys: []string{}}
	data, err := json.MarshalIndent(f, "", "  ")
	if err != nil {
		return err
	}
	if err := s.atomicWrite(s.approvedFile, data); err != nil {
		return err
	}
	_ = os.Remove(s.pendingFile)
	_ = os.Remove(s.pairStateFile)
	return nil
}
