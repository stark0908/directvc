package main

import (
	"encoding/json"
	"errors"
	"os"
	"strings"
	"sync"
	"testing"
	"time"
)

func newTestStorage(t *testing.T) *Storage {
	t.Helper()
	storage, err := NewStorage(t.TempDir(), t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	return storage
}

// approvePairs uses the real pending and approve steps.
func approvePairs(t *testing.T, storage *Storage, pairs ...[2]*TestClient) {
	t.Helper()
	for _, p := range pairs {
		if err := storage.SavePendingPair([]string{p[0].b64Key(), p[1].b64Key()}, "12345678", time.Hour); err != nil {
			t.Fatal(err)
		}
		if _, err := storage.ApprovePending("12345678"); err != nil {
			t.Fatal(err)
		}
	}
}

func pairOf(t *testing.T, a, b *TestClient) Pair {
	t.Helper()
	p, err := newPair(a.b64Key(), b.b64Key())
	if err != nil {
		t.Fatal(err)
	}
	return p
}

func assertPairs(t *testing.T, storage *Storage, want ...Pair) {
	t.Helper()
	got, err := storage.LoadPairs()
	if err != nil {
		t.Fatal(err)
	}
	if len(got) != len(want) {
		t.Fatalf("got %d pairs, want %d", len(got), len(want))
	}
	for i := range want {
		if got[i] != want[i] {
			t.Fatalf("pair %d differs", i)
		}
	}
}

func writeLegacy(t *testing.T, storage *Storage, keys ...string) {
	t.Helper()
	data, _ := json.Marshal(ApprovedKeysFile{Keys: keys})
	if err := os.WriteFile(storage.approvedFile, data, 0600); err != nil {
		t.Fatal(err)
	}
}

func legacyKeys(t *testing.T, storage *Storage) []string {
	t.Helper()
	data, err := os.ReadFile(storage.approvedFile)
	if os.IsNotExist(err) {
		return nil
	}
	if err != nil {
		t.Fatal(err)
	}
	var f ApprovedKeysFile
	if err := json.Unmarshal(data, &f); err != nil {
		t.Fatal(err)
	}
	return f.Keys
}

func TestApproveAddsAndRevokePairRemovesOne(t *testing.T) {
	storage := newTestStorage(t)
	a, b, c := newTestClient(t), newTestClient(t), newTestClient(t)
	approvePairs(t, storage, [2]*TestClient{a, b}, [2]*TestClient{c, a}, [2]*TestClient{b, a})
	assertPairs(t, storage, pairOf(t, a, b), pairOf(t, a, c)) // approving again adds nothing

	info, err := os.Stat(storage.pairsFile)
	if err != nil || info.Mode().Perm() != 0600 {
		t.Fatalf("pairs file mode: %v err=%v", info.Mode(), err)
	}
	if err := storage.RevokePair("nope"); err == nil {
		t.Fatal("unknown pair ID must fail")
	}
	if err := storage.RevokePair(pairOf(t, a, b).ID()); err != nil {
		t.Fatal(err)
	}
	assertPairs(t, storage, pairOf(t, a, c))
}

func TestRevokeAll(t *testing.T) {
	storage := newTestStorage(t)
	a, b, c := newTestClient(t), newTestClient(t), newTestClient(t)
	approvePairs(t, storage, [2]*TestClient{a, b})
	if err := storage.SavePendingPair([]string{a.b64Key(), c.b64Key()}, "12345678", time.Hour); err != nil {
		t.Fatal(err)
	}
	if err := storage.RevokeAll(); err != nil {
		t.Fatal(err)
	}
	assertPairs(t, storage)
	if pending, _ := storage.LoadPendingPair(); pending != nil {
		t.Fatal("expected pending pairing to be deleted after revoke")
	}
}

func TestChangesMadeDuringARollbackHoldAfterUpgradingAgain(t *testing.T) {
	a, b, c := newTestClient(t), newTestClient(t), newTestClient(t)
	setup := func(t *testing.T) *Storage {
		storage := newTestStorage(t)
		writeLegacy(t, storage, a.b64Key(), b.b64Key())
		approvePairs(t, storage, [2]*TestClient{a, c})
		if err := storage.MigratePairs(); err != nil {
			t.Fatal(err)
		}
		assertPairs(t, storage, pairOf(t, a, b), pairOf(t, a, c)) // nothing changed yet
		return storage
	}
	t.Run("revoked", func(t *testing.T) {
		storage := setup(t)
		writeLegacy(t, storage) // what 'directvc revoke' writes before 2.2
		if err := storage.MigratePairs(); err != nil {
			t.Fatal(err)
		}
		assertPairs(t, storage)
		approvePairs(t, storage, [2]*TestClient{a, c})
		if err := storage.MigratePairs(); err != nil {
			t.Fatal(err)
		}
		assertPairs(t, storage, pairOf(t, a, c)) // applied once, not on every start
	})
	t.Run("replaced", func(t *testing.T) {
		storage := setup(t)
		writeLegacy(t, storage, b.b64Key(), c.b64Key())
		if err := storage.MigratePairs(); err != nil {
			t.Fatal(err)
		}
		assertPairs(t, storage, pairOf(t, b, c))
	})
	t.Run("old file was already empty", func(t *testing.T) {
		storage := newTestStorage(t)
		writeLegacy(t, storage)
		approvePairs(t, storage, [2]*TestClient{a, b})
		if err := storage.MigratePairs(); err != nil {
			t.Fatal(err)
		}
		assertPairs(t, storage, pairOf(t, a, b))
	})
}

func TestMigrationKeepsOldFileUntilARemoval(t *testing.T) {
	a, b, c := newTestClient(t), newTestClient(t), newTestClient(t)
	removals := map[string]func(*Storage) error{
		"revoke one": func(s *Storage) error { return s.RevokePair(pairOf(t, a, c).ID()) },
		"revoke all": func(s *Storage) error { return s.RevokeAll() },
		"unpair":     func(s *Storage) error { return s.Unpair(a.b64Key(), c.b64Key()) },
	}
	for name, remove := range removals {
		t.Run(name, func(t *testing.T) {
			storage := newTestStorage(t)
			writeLegacy(t, storage, a.b64Key(), b.b64Key())
			if err := storage.MigratePairs(); err != nil {
				t.Fatal(err)
			}
			if _, err := os.Stat(storage.pairsFile); err != nil {
				t.Fatal("migration did not write the pairs file")
			}
			approvePairs(t, storage, [2]*TestClient{a, c})
			assertPairs(t, storage, pairOf(t, a, b), pairOf(t, a, c))
			if len(legacyKeys(t, storage)) != 2 {
				t.Fatal("old file must stay for rollback")
			}
			if err := remove(storage); err != nil {
				t.Fatal(err)
			}
			if len(legacyKeys(t, storage)) != 0 {
				t.Fatal("a rollback could restore a removed phone")
			}
			if name == "revoke all" {
				assertPairs(t, storage)
			} else {
				assertPairs(t, storage, pairOf(t, a, b))
			}
		})
	}
}

func TestDamagedFilesAreErrorsAndRevokeAllRecovers(t *testing.T) {
	a, b := newTestClient(t).b64Key(), newTestClient(t).b64Key()
	pairs := func(s *Storage) string { return s.pairsFile }
	legacy := func(s *Storage) string { return s.approvedFile }
	cases := map[string]struct {
		file func(*Storage) string
		data string
	}{
		"pairs not json":     {pairs, "{"},
		"pairs empty file":   {pairs, ""},
		"pairs bad version":  {pairs, `{"version":2,"pairs":[]}`},
		"pairs three keys":   {pairs, `{"version":1,"pairs":[["` + a + `","` + b + `","` + a + `"]]}`},
		"pairs same key":     {pairs, `{"version":1,"pairs":[["` + a + `","` + a + `"]]}`},
		"pairs invalid key":  {pairs, `{"version":1,"pairs":[["` + a + `","***"]]}`},
		"legacy not json":    {legacy, "{"},
		"legacy one key":     {legacy, `{"keys":["` + a + `"]}`},
		"legacy three keys":  {legacy, `{"keys":["` + a + `","` + b + `","x"]}`},
		"legacy invalid key": {legacy, `{"keys":["` + a + `","***"]}`},
	}
	for name, tc := range cases {
		t.Run(name, func(t *testing.T) {
			storage := newTestStorage(t)
			if err := os.WriteFile(tc.file(storage), []byte(tc.data), 0600); err != nil {
				t.Fatal(err)
			}
			if err := storage.MigratePairs(); err == nil {
				t.Fatal("damaged data was accepted")
			}
			if err := storage.SavePendingPair([]string{a, b}, "12345678", time.Hour); err != nil {
				t.Fatal(err)
			}
			if _, err := storage.ApprovePending("12345678"); err == nil {
				t.Fatal("approve must not overwrite damaged data")
			}
			if got, _ := os.ReadFile(tc.file(storage)); string(got) != tc.data {
				t.Fatal("damaged file was changed")
			}
			if err := storage.RevokeAll(); err != nil {
				t.Fatal(err)
			}
			assertPairs(t, storage)
		})
	}
}

func TestPendingPairIsNotReplacedByAnother(t *testing.T) {
	storage := newTestStorage(t)
	a, b, c := newTestClient(t).b64Key(), newTestClient(t).b64Key(), newTestClient(t).b64Key()
	save := func(x, y, code string, ttl time.Duration) error {
		return storage.SavePendingPair([]string{x, y}, code, ttl)
	}
	if err := save(a, b, "11111111", time.Hour); err != nil {
		t.Fatal(err)
	}
	if err := save(a, c, "22222222", time.Hour); !errors.Is(err, ErrPendingExists) {
		t.Fatalf("expected ErrPendingExists, got %v", err)
	}
	if err := save(b, a, "33333333", -time.Hour); err != nil { // same pair may try again
		t.Fatal(err)
	}
	if err := save(a, c, "44444444", time.Hour); err != nil { // the first has now expired
		t.Fatal(err)
	}
	// Removing a phone that is still waiting also cancels its approval.
	if err := storage.Unpair(c, a); err != nil {
		t.Fatal(err)
	}
	if _, err := storage.ApprovePending("44444444"); err == nil {
		t.Fatal("a removed pending pair was approved")
	}
}

// The CLI and the daemon are separate processes, so use separate Storage values.
func TestApproveAndUnpairAtTheSameMomentBothSurvive(t *testing.T) {
	a, b, c := newTestClient(t), newTestClient(t), newTestClient(t)
	for i := 0; i < 25; i++ {
		cli := newTestStorage(t)
		daemon, err := NewStorage(cli.configDir, cli.stateDir)
		if err != nil {
			t.Fatal(err)
		}
		approvePairs(t, cli, [2]*TestClient{a, b})
		if err := cli.SavePendingPair([]string{a.b64Key(), c.b64Key()}, "87654321", time.Hour); err != nil {
			t.Fatal(err)
		}
		var wg sync.WaitGroup
		var approveErr, unpairErr error
		wg.Add(2)
		go func() { defer wg.Done(); _, approveErr = cli.ApprovePending("87654321") }()
		go func() { defer wg.Done(); unpairErr = daemon.Unpair(a.b64Key(), b.b64Key()) }()
		wg.Wait()
		if approveErr != nil || unpairErr != nil {
			t.Fatal(approveErr, unpairErr)
		}
		assertPairs(t, cli, pairOf(t, a, c))
	}
}

func TestPairIDIgnoresOrder(t *testing.T) {
	a, b := newTestClient(t), newTestClient(t)
	if id := pairOf(t, a, b).ID(); id != pairOf(t, b, a).ID() || len(id) != 8 || strings.ContainsAny(id, "-_") {
		t.Fatalf("unexpected pair ID %q", id)
	}
}

func TestOpeningThePairingWindowCancelsAnUnapprovedPairing(t *testing.T) {
	storage := newTestStorage(t)
	a, b, c := newTestClient(t), newTestClient(t), newTestClient(t)
	approvePairs(t, storage, [2]*TestClient{a, b})
	if cancelled, err := storage.OpenPairingWindow(time.Minute); err != nil || cancelled {
		t.Fatalf("cancelled=%v err=%v", cancelled, err)
	}
	if err := storage.SavePendingPair([]string{a.b64Key(), c.b64Key()}, "11111111", time.Hour); err != nil {
		t.Fatal(err)
	}
	if cancelled, err := storage.OpenPairingWindow(time.Minute); err != nil || !cancelled {
		t.Fatalf("cancelled=%v err=%v", cancelled, err)
	}
	if _, err := storage.ApprovePending("11111111"); err == nil {
		t.Fatal("a cancelled pairing was approved")
	}
	if err := storage.SavePendingPair([]string{b.b64Key(), c.b64Key()}, "22222222", time.Hour); err != nil {
		t.Fatalf("the new pairing is still blocked: %v", err)
	}
	assertPairs(t, storage, pairOf(t, a, b)) // approved pairs are untouched
}

func TestApproveReportsOtherPairsOfTheSamePhones(t *testing.T) {
	storage := newTestStorage(t)
	a, a2, b, c, d := newTestClient(t), newTestClient(t), newTestClient(t), newTestClient(t), newTestClient(t)
	approvePairs(t, storage, [2]*TestClient{a, b}, [2]*TestClient{c, d})
	if err := storage.SavePendingPair([]string{a2.b64Key(), b.b64Key()}, "12345678", time.Hour); err != nil {
		t.Fatal(err)
	}
	others, err := storage.ApprovePending("12345678")
	if err != nil || len(others) != 1 || others[0] != pairOf(t, a, b) {
		t.Fatalf("others=%v err=%v", others, err)
	}
}
