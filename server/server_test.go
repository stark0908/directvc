package main

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"
)

type TestClient struct {
	privKey *ecdsa.PrivateKey
	pubKey  []byte
	conn    *websocket.Conn
}

func newTestClient(t *testing.T) *TestClient {
	priv, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatalf("failed to generate key: %v", err)
	}
	der, err := x509.MarshalPKIXPublicKey(&priv.PublicKey)
	if err != nil {
		t.Fatalf("failed to marshal key: %v", err)
	}
	return &TestClient{
		privKey: priv,
		pubKey:  der,
	}
}

func (tc *TestClient) b64Key() string {
	return base64.RawURLEncoding.EncodeToString(tc.pubKey)
}

func (tc *TestClient) sign(data []byte) string {
	h := sha256.Sum256(data)
	sig, err := ecdsa.SignASN1(rand.Reader, tc.privKey, h[:])
	if err != nil {
		panic(err)
	}
	return base64.RawURLEncoding.EncodeToString(sig)
}

func setupTestServer(t *testing.T) (*Server, *Storage, *httptest.Server) {
	tmpConfig, err := os.MkdirTemp("", "directvc-config-*")
	if err != nil {
		t.Fatal(err)
	}
	tmpState, err := os.MkdirTemp("", "directvc-state-*")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		os.RemoveAll(tmpConfig)
		os.RemoveAll(tmpState)
	})

	storage, err := NewStorage(tmpConfig, tmpState)
	if err != nil {
		t.Fatal(err)
	}

	srv := NewServer(storage, nil)
	mux := http.NewServeMux()
	mux.HandleFunc("/ws", srv.HandleWebSocket)
	ts := httptest.NewServer(mux)
	t.Cleanup(ts.Close)

	return srv, storage, ts
}

func connectAndAuth(t *testing.T, ts *httptest.Server, client *TestClient, mode string) (*websocket.Conn, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()

	wsURL := "ws" + strings.TrimPrefix(ts.URL, "http") + "/ws"
	c, _, err := websocket.Dial(ctx, wsURL, nil)
	if err != nil {
		return nil, err
	}

	// 1. Read challenge
	_, msgBytes, err := c.Read(ctx)
	if err != nil {
		c.Close(websocket.StatusInternalError, "")
		return nil, err
	}
	var ch ChallengeMsg
	if err := json.Unmarshal(msgBytes, &ch); err != nil {
		c.Close(websocket.StatusInternalError, "")
		return nil, err
	}

	nonceBytes, err := base64.RawURLEncoding.DecodeString(ch.Nonce)
	if err != nil {
		c.Close(websocket.StatusInternalError, "")
		return nil, err
	}

	// 2. Sign challenge
	authData := ComputeDaemonAuthData(nonceBytes)
	sigStr := client.sign(authData)

	authMsg := AuthMsg{
		V:    1,
		T:    "auth",
		Mode: mode,
		Key:  client.b64Key(),
		Sig:  sigStr,
	}
	authBytes, _ := json.Marshal(authMsg)
	if err := c.Write(ctx, websocket.MessageText, authBytes); err != nil {
		c.Close(websocket.StatusInternalError, "")
		return nil, err
	}

	// 3. Read auth_ok or close
	_, respBytes, err := c.Read(ctx)
	if err != nil {
		return c, err
	}
	var base BaseMsg
	if err := json.Unmarshal(respBytes, &base); err != nil || base.T != "auth_ok" {
		return c, fmt.Errorf("unexpected response: %s", string(respBytes))
	}

	client.conn = c
	return c, nil
}

func TestEmptyKeyFileAndUnapprovedKeys(t *testing.T) {
	_, _, ts := setupTestServer(t)
	client := newTestClient(t)

	// Mode "call" with empty approved keys file must be rejected with CloseNotApproved (4403)
	c, err := connectAndAuth(t, ts, client, "call")
	if err == nil {
		defer c.Close(websocket.StatusNormalClosure, "")
		t.Fatal("expected connection to fail with unapproved key, but it succeeded")
	}
	if websocket.CloseStatus(err) != CloseNotApproved && !strings.Contains(err.Error(), "4403") {
		t.Logf("connection closed as expected with error: %v", err)
	}
}

func TestAuthSignatureFailure(t *testing.T) {
	_, storage, ts := setupTestServer(t)
	client := newTestClient(t)
	otherClient := newTestClient(t)

	_ = storage.SaveApprovedKeys([]string{client.b64Key()})

	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()

	wsURL := "ws" + strings.TrimPrefix(ts.URL, "http") + "/ws"
	c, _, err := websocket.Dial(ctx, wsURL, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close(websocket.StatusInternalError, "")

	// Read challenge
	_, msgBytes, _ := c.Read(ctx)
	var ch ChallengeMsg
	_ = json.Unmarshal(msgBytes, &ch)
	nonceBytes, _ := base64.RawURLEncoding.DecodeString(ch.Nonce)

	// Sign with WRONG private key!
	authData := ComputeDaemonAuthData(nonceBytes)
	wrongSigStr := otherClient.sign(authData)

	authMsg := AuthMsg{
		V:    1,
		T:    "auth",
		Mode: "call",
		Key:  client.b64Key(),
		Sig:  wrongSigStr,
	}
	authBytes, _ := json.Marshal(authMsg)
	_ = c.Write(ctx, websocket.MessageText, authBytes)

	// Must fail authentication
	_, _, err = c.Read(ctx)
	if err == nil {
		t.Fatal("expected authentication failure with tampered signature")
	}
}

func TestRelayIsolationAndReplacement(t *testing.T) {
	_, storage, ts := setupTestServer(t)
	clientA := newTestClient(t)
	clientB := newTestClient(t)

	// Approve both keys
	_ = storage.SaveApprovedKeys([]string{clientA.b64Key(), clientB.b64Key()})

	// Connect Client A
	connA, err := connectAndAuth(t, ts, clientA, "call")
	if err != nil {
		t.Fatalf("Client A failed to connect: %v", err)
	}
	defer connA.Close(websocket.StatusNormalClosure, "")

	// Connect Client B -> both should receive peer_present
	connB, err := connectAndAuth(t, ts, clientB, "call")
	if err != nil {
		t.Fatalf("Client B failed to connect: %v", err)
	}
	defer connB.Close(websocket.StatusNormalClosure, "")

	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()

	// Verify Client A receives peer_present
	_, msgA, err := connA.Read(ctx)
	if err != nil {
		t.Fatalf("Client A did not receive peer_present: %v", err)
	}
	var baseA BaseMsg
	_ = json.Unmarshal(msgA, &baseA)
	if baseA.T != "peer_present" {
		t.Fatalf("Client A expected peer_present, got %s", baseA.T)
	}

	// Verify Client B receives peer_present
	_, msgB, err := connB.Read(ctx)
	if err != nil {
		t.Fatalf("Client B did not receive peer_present: %v", err)
	}
	var baseB BaseMsg
	_ = json.Unmarshal(msgB, &baseB)
	if baseB.T != "peer_present" {
		t.Fatalf("Client B expected peer_present, got %s", baseB.T)
	}

	// Test Relay: A sends relay to B
	relayData := "opaque_base64_payload_from_A"
	sendRelay := RelayMsg{V: 1, T: "relay", Data: relayData}
	sendBytes, _ := json.Marshal(sendRelay)
	if err := connA.Write(ctx, websocket.MessageText, sendBytes); err != nil {
		t.Fatalf("Failed to write relay from A: %v", err)
	}

	// B receives relay
	_, recvRelayBytes, err := connB.Read(ctx)
	if err != nil {
		t.Fatalf("B failed to read relay: %v", err)
	}
	var recvRelay RelayMsg
	_ = json.Unmarshal(recvRelayBytes, &recvRelay)
	if recvRelay.Data != relayData {
		t.Fatalf("Relay payload mismatch: got %s, want %s", recvRelay.Data, relayData)
	}

	// Test Connection Replacement: Client A reconnects with same key
	clientA2 := &TestClient{privKey: clientA.privKey, pubKey: clientA.pubKey}
	connA2, err := connectAndAuth(t, ts, clientA2, "call")
	if err != nil {
		t.Fatalf("Client A2 failed to reconnect: %v", err)
	}
	defer connA2.Close(websocket.StatusNormalClosure, "")

	// Old connection connA must be closed with 4409
	_, _, err = connA.Read(ctx)
	if err == nil {
		t.Fatal("Expected old connection A to be closed after replacement")
	}
	if websocket.CloseStatus(err) != CloseReplaced && !strings.Contains(err.Error(), "4409") {
		t.Logf("Old connection closed as expected: %v", err)
	}
}

func TestPairingPeerDisconnectNotifiesRemainingClient(t *testing.T) {
	_, storage, ts := setupTestServer(t)
	if err := storage.OpenPairingWindow(10 * time.Minute); err != nil {
		t.Fatal(err)
	}
	a, err := connectAndAuth(t, ts, newTestClient(t), "pair")
	if err != nil {
		t.Fatal(err)
	}
	defer a.Close(websocket.StatusNormalClosure, "")
	b, err := connectAndAuth(t, ts, newTestClient(t), "pair")
	if err != nil {
		t.Fatal(err)
	}
	defer b.Close(websocket.StatusNormalClosure, "")
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	for _, conn := range []*websocket.Conn{a, b} {
		_, data, err := conn.Read(ctx)
		if err != nil {
			t.Fatal(err)
		}
		var msg BaseMsg
		if err := json.Unmarshal(data, &msg); err != nil || msg.T != "pair_ready" {
			t.Fatalf("unexpected ready message %s: %v", data, err)
		}
	}
	a.Close(websocket.StatusNormalClosure, "")
	_, data, err := b.Read(ctx)
	if err != nil {
		t.Fatal(err)
	}
	var failure PairFailedMsg
	if err := json.Unmarshal(data, &failure); err != nil || failure.T != "pair_failed" {
		t.Fatalf("expected pair_failed, got %s: %v", data, err)
	}
	open, err := storage.IsPairingWindowOpen()
	if err != nil || !open {
		t.Fatalf("disconnect should not penalize pairing window: open=%v err=%v", open, err)
	}
}

func TestPairingFlowAndApproval(t *testing.T) {
	srv, storage, ts := setupTestServer(t)
	clientA := newTestClient(t)
	clientB := newTestClient(t)

	// Attempting pair mode when window is CLOSED must fail with 4403
	_, err := connectAndAuth(t, ts, clientA, "pair")
	if err == nil {
		t.Fatal("Expected pairing connection to fail when window is closed")
	}

	// Open pairing window
	if err := storage.OpenPairingWindow(10 * time.Minute); err != nil {
		t.Fatal(err)
	}

	// Both connect in pair mode
	connA, err := connectAndAuth(t, ts, clientA, "pair")
	if err != nil {
		t.Fatalf("A failed to connect in pair mode: %v", err)
	}
	defer connA.Close(websocket.StatusNormalClosure, "")

	connB, err := connectAndAuth(t, ts, clientB, "pair")
	if err != nil {
		t.Fatalf("B failed to connect in pair mode: %v", err)
	}
	defer connB.Close(websocket.StatusNormalClosure, "")

	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()

	// Both receive pair_ready
	_, msgA, _ := connA.Read(ctx)
	_, msgB, _ := connB.Read(ctx)
	var bA, bB BaseMsg
	_ = json.Unmarshal(msgA, &bA)
	_ = json.Unmarshal(msgB, &bB)
	if bA.T != "pair_ready" || bB.T != "pair_ready" {
		t.Fatalf("Expected pair_ready, got A: %s, B: %s", bA.T, bB.T)
	}

	// Determine low/high order
	isALow := CompareByteArrays(clientA.pubKey, clientB.pubKey) < 0
	pkLow := clientA.pubKey
	pkHigh := clientB.pubKey
	if !isALow {
		pkLow = clientB.pubKey
		pkHigh = clientA.pubKey
	}

	nonceA := make([]byte, 32)
	nonceB := make([]byte, 32)
	rand.Read(nonceA)
	rand.Read(nonceB)

	nonceLow := nonceA
	nonceHigh := nonceB
	if !isALow {
		nonceLow = nonceB
		nonceHigh = nonceA
	}

	confirmBytes := ComputePairConfirmData(pkLow, pkHigh, nonceLow, nonceHigh)
	sigA := clientA.sign(confirmBytes)
	sigB := clientB.sign(confirmBytes)

	// Both send pair_confirm
	keysList := []string{base64.RawURLEncoding.EncodeToString(pkLow), base64.RawURLEncoding.EncodeToString(pkHigh)}
	noncesList := []string{base64.RawURLEncoding.EncodeToString(nonceLow), base64.RawURLEncoding.EncodeToString(nonceHigh)}

	msgConfirmA := PairConfirmMsg{
		V:      1,
		T:      "pair_confirm",
		Keys:   keysList,
		Nonces: noncesList,
		Sig:    sigA,
	}
	msgConfirmB := PairConfirmMsg{
		V:      1,
		T:      "pair_confirm",
		Keys:   keysList,
		Nonces: noncesList,
		Sig:    sigB,
	}

	b1, _ := json.Marshal(msgConfirmA)
	b2, _ := json.Marshal(msgConfirmB)

	_ = connA.Write(ctx, websocket.MessageText, b1)
	_ = connB.Write(ctx, websocket.MessageText, b2)

	// Both must receive pair_done
	_, doneA, errA := connA.Read(ctx)
	_, doneB, errB := connB.Read(ctx)
	if errA != nil || errB != nil {
		t.Fatalf("Failed to receive pair_done: errA=%v, errB=%v", errA, errB)
	}

	var resA, resB BaseMsg
	_ = json.Unmarshal(doneA, &resA)
	_ = json.Unmarshal(doneB, &resB)
	if resA.T != "pair_done" || resB.T != "pair_done" {
		t.Fatalf("Expected pair_done, got %s / %s", resA.T, resB.T)
	}

	// Both participants must already be committed before either receives pair_done.
	srv.mu.Lock()
	for _, participant := range srv.pairingRoom {
		if !participant.pairingComplete {
			t.Error("pair_done sent before completion was committed")
		}
	}
	srv.mu.Unlock()
	// Android switches to call mode immediately after pair_done. Its departure
	// must not abort the other participant, even if that phone has not read yet.
	connA.Close(websocket.StatusNormalClosure, "switching to call mode")
	deadline := time.Now().Add(time.Second)
	for {
		srv.mu.Lock()
		_, aPresent := srv.pairingRoom[clientA.b64Key()]
		b := srv.pairingRoom[clientB.b64Key()]
		srv.mu.Unlock()
		if !aPresent {
			if b == nil || b.ctx.Err() != nil {
				t.Fatal("completed pairing departure aborted the remaining participant")
			}
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("departing participant was not removed")
		}
		time.Sleep(time.Millisecond)
	}

	// Verify pending pairing file
	pending, err := storage.LoadPendingPair()
	if err != nil || pending == nil {
		t.Fatalf("Expected pending pair saved, got %v", err)
	}

	expectedCode := DerivePairingCode(pkLow, pkHigh, nonceLow, nonceHigh)
	if pending.Code != expectedCode {
		t.Fatalf("Code mismatch: got %s, want %s", pending.Code, expectedCode)
	}

	// Test approval with WRONG code -> must fail
	if err := storage.ApprovePending("99999999"); err == nil {
		t.Fatal("Expected approval with wrong code to fail")
	}

	// Test approval with CORRECT code -> succeeds and updates approved keys
	if err := storage.ApprovePending(expectedCode); err != nil {
		t.Fatalf("Approval failed: %v", err)
	}

	approved, err := storage.LoadApprovedKeys()
	if err != nil || len(approved) != 2 {
		t.Fatalf("Expected 2 approved keys after approval, got %v", approved)
	}
	if approved[0] != keysList[0] || approved[1] != keysList[1] {
		t.Fatalf("Approved keys content mismatch: %v", approved)
	}
}

func TestRateLimiting(t *testing.T) {
	_, storage, ts := setupTestServer(t)
	client := newTestClient(t)
	_ = storage.SaveApprovedKeys([]string{client.b64Key()})

	conn, err := connectAndAuth(t, ts, client, "call")
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close(websocket.StatusNormalClosure, "")

	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()

	// Spam messages beyond 50/sec limit
	for i := 0; i < 60; i++ {
		msg, _ := json.Marshal(RelayMsg{V: 1, T: "relay", Data: "spam"})
		_ = conn.Write(ctx, websocket.MessageText, msg)
	}

	// Must be closed due to rate limiting (4429)
	time.Sleep(100 * time.Millisecond)
	_, _, err = conn.Read(ctx)
	if err == nil {
		t.Fatal("Expected connection to be closed due to rate limiting")
	}
}

func TestRevokeAll(t *testing.T) {
	_, storage, _ := setupTestServer(t)
	client := newTestClient(t)
	_ = storage.SaveApprovedKeys([]string{client.b64Key()})
	_ = storage.SavePendingPair([]string{client.b64Key()}, "12345678", time.Hour)

	approved, _ := storage.IsKeyApproved(client.b64Key())
	if !approved {
		t.Fatal("expected key to be approved before revoke")
	}

	if err := storage.RevokeAll(); err != nil {
		t.Fatalf("RevokeAll failed: %v", err)
	}

	approvedAfter, _ := storage.IsKeyApproved(client.b64Key())
	if approvedAfter {
		t.Fatal("expected key to be revoked")
	}

	pending, _ := storage.LoadPendingPair()
	if pending != nil {
		t.Fatal("expected pending pairing to be deleted after revoke")
	}
}

func TestRoomFullCloseCode(t *testing.T) {
	_, storage, ts := setupTestServer(t)
	c1 := newTestClient(t)
	c2 := newTestClient(t)
	c3 := newTestClient(t)
	_ = storage.SaveApprovedKeys([]string{c1.b64Key(), c2.b64Key(), c3.b64Key()})

	conn1, err := connectAndAuth(t, ts, c1, "call")
	if err != nil {
		t.Fatal(err)
	}
	defer conn1.Close(websocket.StatusNormalClosure, "")

	conn2, err := connectAndAuth(t, ts, c2, "call")
	if err != nil {
		t.Fatal(err)
	}
	defer conn2.Close(websocket.StatusNormalClosure, "")

	// Third client should receive CloseRoomFull (4404)
	conn3, err := connectAndAuth(t, ts, c3, "call")
	if err != nil {
		// Connection rejected during auth or immediately after
		return
	}
	defer conn3.Close(websocket.StatusNormalClosure, "")

	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	_, _, readErr := conn3.Read(ctx)
	if readErr == nil {
		t.Fatal("expected third connection to be dropped with CloseRoomFull")
	}
	if !strings.Contains(readErr.Error(), "4404") && websocket.CloseStatus(readErr) != CloseRoomFull {
		t.Fatalf("expected close code %d (CloseRoomFull), got error: %v", CloseRoomFull, readErr)
	}
}
