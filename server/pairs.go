package main

import (
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"syscall"
	"time"
)

const pairsFileVersion = 1

// ErrPendingExists means another completed pairing is still waiting for approval.
var ErrPendingExists = errors.New("another pairing is waiting for approval")

// Pair is two approved identity keys, sorted so each pair has one spelling.
type Pair [2]string

type pairsFile struct {
	Version int        `json:"version"`
	Pairs   [][]string `json:"pairs"`
}

func newPair(a, b string) (Pair, error) {
	for _, k := range []string{a, b} {
		if raw, err := base64.RawURLEncoding.DecodeString(k); err != nil || len(raw) == 0 {
			return Pair{}, errors.New("invalid key in pair")
		}
	}
	if a == b {
		return Pair{}, errors.New("a pair needs two different keys")
	}
	if a > b {
		a, b = b, a
	}
	return Pair{a, b}, nil
}

// ID is the short name used by 'directvc list' and 'directvc revoke <pair-id>'.
func (p Pair) ID() string {
	sum := sha256.Sum256([]byte(p[0] + "|" + p[1]))
	return fmt.Sprintf("%x", sum[:4])
}

func (p Pair) has(key string) bool { return p[0] == key || p[1] == key }

// withLock serialises read-change-write across goroutines and across the CLI
// and daemon processes. Plain reads do not need it: files are replaced atomically.
func (s *Storage) withLock(fn func() error) error {
	s.mu.Lock()
	defer s.mu.Unlock()

	f, err := os.OpenFile(s.lockFile, os.O_CREATE|os.O_RDWR, 0600)
	if err != nil {
		return fmt.Errorf("failed to open lock file: %w", err)
	}
	defer f.Close() // also releases the lock
	for {
		err = syscall.Flock(int(f.Fd()), syscall.LOCK_EX)
		if err != syscall.EINTR {
			break
		}
	}
	if err != nil {
		return fmt.Errorf("failed to lock storage: %w", err)
	}
	return fn()
}

// LoadPairs returns every approved pair, falling back to the pre-2.2 key file
// when the pairs file does not exist. Damaged data is an error, never "empty".
func (s *Storage) LoadPairs() ([]Pair, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	pairs, _, err := s.readPairs()
	return pairs, err
}

func (s *Storage) readPairs() (pairs []Pair, fromLegacy bool, err error) {
	data, err := os.ReadFile(s.pairsFile)
	if os.IsNotExist(err) {
		pairs, err = s.readLegacyPair()
		return pairs, true, err
	}
	if err != nil {
		return nil, false, err
	}

	var f pairsFile
	if err := json.Unmarshal(data, &f); err != nil {
		return nil, false, fmt.Errorf("%s is damaged: %w", s.pairsFile, err)
	}
	if f.Version != pairsFileVersion {
		return nil, false, fmt.Errorf("%s has unsupported version %d", s.pairsFile, f.Version)
	}
	seen := make(map[Pair]bool)
	for _, keys := range f.Pairs {
		if len(keys) != 2 {
			return nil, false, fmt.Errorf("%s is damaged: a pair must have two keys", s.pairsFile)
		}
		p, err := newPair(keys[0], keys[1])
		if err != nil {
			return nil, false, fmt.Errorf("%s is damaged: %w", s.pairsFile, err)
		}
		if !seen[p] {
			seen[p] = true
			pairs = append(pairs, p)
		}
	}
	return pairs, false, nil
}

func (s *Storage) readLegacyPair() ([]Pair, error) {
	data, err := os.ReadFile(s.approvedFile)
	if os.IsNotExist(err) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	var f ApprovedKeysFile
	if err := json.Unmarshal(data, &f); err != nil {
		return nil, fmt.Errorf("%s is damaged: %w", s.approvedFile, err)
	}
	if len(f.Keys) == 0 {
		return nil, nil
	}
	if len(f.Keys) != 2 {
		return nil, fmt.Errorf("%s has %d keys, expected 2; cannot tell which phones are paired", s.approvedFile, len(f.Keys))
	}
	p, err := newPair(f.Keys[0], f.Keys[1])
	if err != nil {
		return nil, fmt.Errorf("%s is damaged: %w", s.approvedFile, err)
	}
	return []Pair{p}, nil
}

func (s *Storage) writePairs(pairs []Pair) error {
	f := pairsFile{Version: pairsFileVersion, Pairs: make([][]string, 0, len(pairs))}
	for _, p := range pairs {
		f.Pairs = append(f.Pairs, []string{p[0], p[1]})
	}
	data, err := json.MarshalIndent(f, "", "  ")
	if err != nil {
		return err
	}
	return s.atomicWrite(s.pairsFile, data)
}

// clearLegacyKeys stops a rollback to an older server from restoring a removed phone.
// This server only ever deletes the old file, so any other change to it was made by
// an older server (see readPairsForChange).
func (s *Storage) clearLegacyKeys() error {
	return removeIfExists(s.approvedFile)
}

// legacyOverride returns the old file's pairs if an older server changed them during
// a rollback: revoked everything, or approved a pair that this server does not know.
func (s *Storage) legacyOverride(pairs []Pair) (legacy []Pair, changed bool) {
	if _, err := os.Stat(s.approvedFile); err != nil {
		return nil, false
	}
	legacy, err := s.readLegacyPair()
	if err != nil {
		return nil, false
	}
	for _, p := range pairs {
		if len(legacy) == 1 && p == legacy[0] {
			return nil, false
		}
	}
	return legacy, true
}

// MigratePairs copies the pre-2.2 pair into the pairs file. The old file stays for rollback.
func (s *Storage) MigratePairs() error {
	return s.withLock(func() error {
		_, err := s.readPairsForChange()
		return err
	})
}

// readPairsForChange completes the migration first, so that clearing the old
// file can never lose a pair that was only recorded there.
func (s *Storage) readPairsForChange() ([]Pair, error) {
	pairs, fromLegacy, err := s.readPairs()
	if err != nil {
		return nil, err
	}
	if legacy, changed := s.legacyOverride(pairs); !fromLegacy && changed {
		// A phone revoked during a rollback must stay revoked, so the old file wins.
		if err := s.writePairs(legacy); err != nil {
			return nil, err
		}
		fmt.Fprintf(os.Stderr, "An older server version changed the pairs, so its list replaced the %d saved pairs. Check 'directvc list'.\n", len(pairs))
		pairs = legacy
	}
	if len(pairs) == 0 {
		return nil, s.clearLegacyKeys() // an empty old file must not undo later pairs
	}
	if fromLegacy {
		if err := s.writePairs(pairs); err != nil {
			return nil, err
		}
	}
	return pairs, nil
}

// removePairs drops every pair that matches and reports how many were removed.
func (s *Storage) removePairs(match func(Pair) bool) (int, error) {
	pairs, err := s.readPairsForChange()
	if err != nil {
		return 0, err
	}
	var kept []Pair
	for _, p := range pairs {
		if !match(p) {
			kept = append(kept, p)
		}
	}
	removed := len(pairs) - len(kept)
	if removed == 0 {
		return 0, nil
	}
	if err := s.clearLegacyKeys(); err != nil {
		return 0, err
	}
	return removed, s.writePairs(kept)
}

// RevokePair removes the pair with this ID.
func (s *Storage) RevokePair(id string) error {
	return s.withLock(func() error {
		removed, err := s.removePairs(func(p Pair) bool { return p.ID() == id })
		if err != nil {
			return err
		}
		if removed == 0 {
			return fmt.Errorf("no approved pair with ID %q (see 'directvc list')", id)
		}
		return nil
	})
}

// Unpair removes one pair, approved or still waiting for approval. Removing a
// pair that does not exist succeeds, so a phone can safely repeat the request.
func (s *Storage) Unpair(a, b string) error {
	target, err := newPair(a, b)
	if err != nil {
		return nil // cannot be a stored pair
	}
	return s.withLock(func() error {
		if pending, err := s.readPending(); err == nil && pending != nil && pending.isFor(target) {
			if err := removeIfExists(s.pendingFile); err != nil {
				return err
			}
		}
		_, err := s.removePairs(func(p Pair) bool { return p == target })
		return err
	})
}

func (p *PendingPairFile) isFor(target Pair) bool {
	if len(p.Keys) != 2 {
		return false
	}
	pair, err := newPair(p.Keys[0], p.Keys[1])
	return err == nil && pair == target
}

// ApprovePending adds the pending pair and leaves every other pair alone. It
// returns the other pairs that either phone is in, one of which may be out of date.
func (s *Storage) ApprovePending(code string) (others []Pair, err error) {
	err = s.withLock(func() error {
		pending, err := s.readPending()
		if err != nil {
			return fmt.Errorf("failed to load pending pair: %w", err)
		}
		if pending == nil {
			return errors.New("no active pending pairing found or pairing expired")
		}
		if pending.Code != code {
			return errors.New("verification code mismatch")
		}
		if len(pending.Keys) != 2 {
			return errors.New("pending pairing is damaged")
		}
		pair, err := newPair(pending.Keys[0], pending.Keys[1])
		if err != nil {
			return fmt.Errorf("pending pairing is damaged: %w", err)
		}

		pairs, err := s.readPairsForChange()
		if err != nil {
			return fmt.Errorf("failed to load approved pairs: %w", err)
		}
		known := false
		for _, p := range pairs {
			if p == pair {
				known = true
			} else if p.has(pair[0]) || p.has(pair[1]) {
				others = append(others, p)
			}
		}
		if !known {
			if err := s.writePairs(append(pairs, pair)); err != nil {
				return fmt.Errorf("failed to save approved pair: %w", err)
			}
		}
		_ = os.Remove(s.pendingFile)
		_ = os.Remove(s.pairStateFile)
		return nil
	})
	if err != nil {
		return nil, err
	}
	return others, nil
}

// SavePendingPair records a completed pairing for the owner to approve. It will
// not replace a different pairing that is still waiting.
func (s *Storage) SavePendingPair(keys []string, code string, ttl time.Duration) error {
	if len(keys) != 2 {
		return errors.New("a pending pairing needs two keys")
	}
	pair, err := newPair(keys[0], keys[1])
	if err != nil {
		return err
	}
	return s.withLock(func() error {
		// An unreadable pending file cannot be approved, so it may be replaced.
		if existing, err := s.readPending(); err == nil && existing != nil && !existing.isFor(pair) {
			return ErrPendingExists
		}
		data, err := json.MarshalIndent(PendingPairFile{
			Keys:        keys,
			Code:        code,
			ExpiresUnix: time.Now().Add(ttl).Unix(),
		}, "", "  ")
		if err != nil {
			return err
		}
		return s.atomicWrite(s.pendingFile, data)
	})
}

// RevokeAll clears every pair and any pending pairing (CLIENT-SEC-01). It does
// not read the old data first, so it also recovers from damaged files.
func (s *Storage) RevokeAll() error {
	return s.withLock(func() error {
		if err := s.clearLegacyKeys(); err != nil {
			return err
		}
		if err := s.writePairs(nil); err != nil {
			return err
		}
		if err := removeIfExists(s.pendingFile); err != nil {
			return err
		}
		return removeIfExists(s.pairStateFile)
	})
}

func removeIfExists(path string) error {
	if err := os.Remove(path); err != nil && !os.IsNotExist(err) {
		return err
	}
	return nil
}
