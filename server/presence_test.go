package main

import (
	"context"
	"encoding/json"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"
)

// phone reads its connection in the background so tests can wait for a state.
type phone struct {
	t      *testing.T
	client *TestClient
	conn   *websocket.Conn
	msgs   chan []byte
	closed chan websocket.StatusCode
	rev    uint64
}

func dialPhone(t *testing.T, ts *httptest.Server, client *TestClient, options ...func(*AuthMsg)) *phone {
	t.Helper()
	conn, err := connectAndAuth(t, ts, client, "call", options...)
	if err != nil {
		t.Fatalf("connect failed: %v", err)
	}
	p := &phone{t: t, client: client, conn: conn, msgs: make(chan []byte, 100), closed: make(chan websocket.StatusCode, 1)}
	t.Cleanup(func() { conn.CloseNow() })
	go func() {
		for {
			_, data, err := conn.Read(context.Background())
			if err != nil {
				p.closed <- websocket.CloseStatus(err)
				return
			}
			p.msgs <- data
		}
	}()
	return p
}

func newApp(m *AuthMsg)     { m.Proto = MultiPhoneProto }
func newAppBusy(m *AuthMsg) { m.Proto = MultiPhoneProto; m.Busy = true }

func (p *phone) send(v any) {
	p.t.Helper()
	data, _ := json.Marshal(v)
	if err := p.conn.Write(context.Background(), websocket.MessageText, data); err != nil {
		p.t.Fatal(err)
	}
}

func (p *phone) next() []byte {
	p.t.Helper()
	select {
	case m := <-p.msgs:
		return m
	case code := <-p.closed:
		p.t.Fatalf("connection closed with %d", code)
	case <-time.After(3 * time.Second):
		p.t.Fatal("timed out waiting for a message")
	}
	return nil
}

func (p *phone) expectType(want string) []byte {
	p.t.Helper()
	data := p.next()
	var base BaseMsg
	_ = json.Unmarshal(data, &base)
	if base.T != want {
		p.t.Fatalf("got %s, want type %s", data, want)
	}
	return data
}

func (p *phone) nextPeers() map[string]string {
	p.t.Helper()
	var msg PeersMsg
	if err := json.Unmarshal(p.expectType("peers"), &msg); err != nil {
		p.t.Fatal(err)
	}
	if msg.Rev <= p.rev {
		p.t.Fatalf("rev went from %d to %d", p.rev, msg.Rev)
	}
	p.rev = msg.Rev
	states := make(map[string]string)
	for _, peer := range msg.Peers {
		states[peer.Key] = peer.State
	}
	return states
}

// waitPeers reads lists until one matches exactly. Lists may be combined, so
// intermediate ones are allowed unless they contain a forbidden state.
func (p *phone) waitPeers(want map[*TestClient]string, forbidden ...string) {
	p.t.Helper()
	for {
		got := p.nextPeers()
		match := len(got) == len(want)
		for c, state := range want {
			match = match && got[c.b64Key()] == state
		}
		if match {
			return
		}
		for _, state := range got {
			for _, f := range forbidden {
				if state == f {
					p.t.Fatalf("saw forbidden state %q", f)
				}
			}
		}
	}
}

func (p *phone) expectRelay(from *TestClient, data string) {
	p.t.Helper()
	var msg RelayMsg
	_ = json.Unmarshal(p.expectType("relay"), &msg)
	if msg.Data != data || msg.From != from.b64Key() || msg.To != "" {
		p.t.Fatalf("unexpected relay %+v", msg)
	}
}

func (p *phone) expectQuiet() {
	p.t.Helper()
	select {
	case m := <-p.msgs:
		p.t.Fatalf("unexpected message %s", m)
	case code := <-p.closed:
		p.t.Fatalf("unexpected close %d", code)
	case <-time.After(150 * time.Millisecond):
	}
}

func (p *phone) expectClose(want websocket.StatusCode) {
	p.t.Helper()
	select {
	case code := <-p.closed:
		if code != want {
			p.t.Fatalf("closed with %d, want %d", code, want)
		}
	case <-time.After(3 * time.Second):
		p.t.Fatal("connection was not closed")
	}
}

func relayTo(to *TestClient, data string) RelayMsg {
	return RelayMsg{V: 1, T: "relay", To: to.b64Key(), Data: data}
}

type states = map[*TestClient]string

func TestRelayReachesOnlyTheNamedPhoneAndPeersStayPrivate(t *testing.T) {
	_, storage, ts := setupTestServer(t)
	a, b, c := newTestClient(t), newTestClient(t), newTestClient(t)
	approvePairs(t, storage, [2]*TestClient{a, b}, [2]*TestClient{a, c})

	pa := dialPhone(t, ts, a, newApp)
	pa.waitPeers(states{b: "offline", c: "offline"})
	pb := dialPhone(t, ts, b, newApp)
	pb.waitPeers(states{a: "ready"}) // B never sees C
	pc := dialPhone(t, ts, c, newApp)
	pc.waitPeers(states{a: "ready"}) // C never sees B
	pa.waitPeers(states{b: "ready", c: "ready"})

	pa.send(relayTo(b, "for-b"))
	pb.expectRelay(a, "for-b")
	pa.send(relayTo(c, "for-c"))
	pc.expectRelay(a, "for-c")

	// A sender's own "from" is ignored.
	forged := relayTo(a, "forged")
	forged.From = c.b64Key()
	pb.send(forged)
	pa.expectRelay(b, "forged")

	pb.send(relayTo(c, "not-approved"))
	pb.send(relayTo(b, "to-self"))
	pb.send(RelayMsg{V: 1, T: "relay", Data: "new app without to"})
	pa.expectQuiet()
	pb.expectQuiet()
	pc.expectQuiet()
}

func TestSeparatePairsDoNotAffectEachOther(t *testing.T) {
	_, storage, ts := setupTestServer(t)
	a, b, c, d := newTestClient(t), newTestClient(t), newTestClient(t), newTestClient(t)
	approvePairs(t, storage, [2]*TestClient{a, b}, [2]*TestClient{c, d})
	pa, pb := dialPhone(t, ts, a, newApp), dialPhone(t, ts, b, newApp)
	pa.waitPeers(states{b: "ready"})
	pb.waitPeers(states{a: "ready"})
	pc, pd := dialPhone(t, ts, c, newApp), dialPhone(t, ts, d, newApp)
	pc.waitPeers(states{d: "ready"})
	pd.waitPeers(states{c: "ready"})

	pc.send(StatusMsg{V: 1, T: "status", Busy: true})
	pd.waitPeers(states{c: "busy"})
	pa.send(relayTo(b, "ab"))
	pc.send(relayTo(d, "cd"))
	pb.expectRelay(a, "ab")
	pd.expectRelay(c, "cd")
	pd.conn.Close(websocket.StatusNormalClosure, "")
	pc.waitPeers(states{d: "offline"})
	pa.expectQuiet()
	pb.expectQuiet()
}

func TestBusyStatusAndBusyReconnectNeverShowsReady(t *testing.T) {
	_, storage, ts := setupTestServer(t)
	a, b := newTestClient(t), newTestClient(t)
	approvePairs(t, storage, [2]*TestClient{a, b})
	pa, pb := dialPhone(t, ts, a, newApp), dialPhone(t, ts, b, newApp)
	pa.waitPeers(states{b: "ready"})
	pb.send(StatusMsg{V: 1, T: "status", Busy: true})
	pa.waitPeers(states{b: "busy"})
	pb.send(StatusMsg{V: 1, T: "status", Busy: true}) // no change, no message
	pa.expectQuiet()

	// Replacement while the old connection is still open.
	pb2 := dialPhone(t, ts, b, newAppBusy)
	pb.expectClose(CloseReplaced)
	pa.waitPeers(states{b: "busy"}, "ready", "offline")

	// Drop, then reconnect.
	pb2.conn.Close(websocket.StatusNormalClosure, "")
	pa.waitPeers(states{b: "offline"}, "ready")
	pb3 := dialPhone(t, ts, b, newAppBusy)
	pa.waitPeers(states{b: "busy"}, "ready")
	pb3.send(StatusMsg{V: 1, T: "status", Busy: false})
	pa.waitPeers(states{b: "ready"})
}

func TestCommandLineChangesReachConnectedPhones(t *testing.T) {
	srv, daemon, ts := setupTestServer(t)
	srv.pollInterval = 20 * time.Millisecond // before any phone connects
	cli, err := NewStorage(daemon.configDir, daemon.stateDir)
	if err != nil {
		t.Fatal(err)
	}
	a, b, c := newTestClient(t), newTestClient(t), newTestClient(t)
	approvePairs(t, cli, [2]*TestClient{a, b})
	pa, pb := dialPhone(t, ts, a, newApp), dialPhone(t, ts, b, newApp)
	pa.waitPeers(states{b: "ready"})
	pb.waitPeers(states{a: "ready"})

	approvePairs(t, cli, [2]*TestClient{a, c})
	pa.waitPeers(states{b: "ready", c: "offline"})
	pb.expectQuiet()

	if err := cli.RevokePair(pairOf(t, a, b).ID()); err != nil {
		t.Fatal(err)
	}
	pa.waitPeers(states{c: "offline"})
	pb.expectClose(CloseNotApproved)

	// A damaged file does not disconnect phones that are already approved.
	good, _ := os.ReadFile(cli.pairsFile)
	if err := os.WriteFile(cli.pairsFile, []byte("{"), 0600); err != nil {
		t.Fatal(err)
	}
	pa.expectQuiet()
	if _, err := connectAndAuth(t, ts, c, "call", newApp); websocket.CloseStatus(err) != CloseNotApproved {
		t.Fatalf("login must fail while the file is damaged, got %v", err)
	}
	if err := os.WriteFile(cli.pairsFile, good, 0600); err != nil {
		t.Fatal(err)
	}
	if err := cli.RevokeAll(); err != nil {
		t.Fatal(err)
	}
	pa.expectClose(CloseNotApproved)
}

func TestUnpairRemovesOnlyTheSendersPair(t *testing.T) {
	srv, storage, ts := setupTestServer(t)
	srv.pollInterval = time.Hour // unpair must not depend on the poll
	a, b, c := newTestClient(t), newTestClient(t), newTestClient(t)
	approvePairs(t, storage, [2]*TestClient{a, b}, [2]*TestClient{a, c})
	pa, pb, pc := dialPhone(t, ts, a, newApp), dialPhone(t, ts, b, newApp), dialPhone(t, ts, c, newApp)
	pa.waitPeers(states{b: "ready", c: "ready"})
	pb.waitPeers(states{a: "ready"})
	pc.waitPeers(states{a: "ready"})

	// B is not paired with C, so this removes nothing. B still gets an answer.
	pb.send(UnpairMsg{V: 1, T: "unpair", Key: c.b64Key()})
	pb.waitPeers(states{a: "ready"})
	assertPairs(t, storage, pairOf(t, a, b), pairOf(t, a, c))

	pa.send(UnpairMsg{V: 1, T: "unpair", Key: c.b64Key()})
	pa.waitPeers(states{b: "ready"})
	pc.expectClose(CloseNotApproved)
	pb.expectQuiet()
	assertPairs(t, storage, pairOf(t, a, b))
}

func TestOldAppsKeepWorkingWithExactlyOnePair(t *testing.T) {
	srv, storage, ts := setupTestServer(t)
	srv.pollInterval = 20 * time.Millisecond
	a, b, c := newTestClient(t), newTestClient(t), newTestClient(t)
	approvePairs(t, storage, [2]*TestClient{a, b})
	pa := dialPhone(t, ts, a)
	pa.expectQuiet() // nothing is sent while the other phone is away
	pb := dialPhone(t, ts, b)
	pa.expectType("peer_present")
	pb.expectType("peer_present")

	old := RelayMsg{V: 1, T: "relay", Data: "old"}
	pa.send(old)
	pb.expectRelay(a, "old")

	pb.conn.Close(websocket.StatusNormalClosure, "")
	pa.expectType("peer_left")
	pb = dialPhone(t, ts, b)
	pa.expectType("peer_present")
	pb.expectType("peer_present")
	pb2 := dialPhone(t, ts, b) // replacement is announced again
	pa.expectType("peer_present")
	pb2.expectType("peer_present")

	// With a second pair an old app cannot tell phones apart, so it hears nothing.
	approvePairs(t, storage, [2]*TestClient{a, c})
	pa.expectType("peer_left")
	pb2.expectType("peer_left") // B cannot reach A either
	pa.send(old)
	pb2.send(old)
	pa.expectQuiet()
	pb2.expectQuiet()
}

func TestNewMessagesAreRejectedFromOldApps(t *testing.T) {
	_, storage, ts := setupTestServer(t)
	a, b := newTestClient(t), newTestClient(t)
	approvePairs(t, storage, [2]*TestClient{a, b})
	for _, msg := range []any{StatusMsg{V: 1, T: "status"}, UnpairMsg{V: 1, T: "unpair", Key: b.b64Key()}} {
		p := dialPhone(t, ts, a)
		p.send(msg)
		p.expectClose(CloseInvalidMessage)
	}
	assertPairs(t, storage, pairOf(t, a, b))
}

// Presence must arrive before the first relay from a phone that just connected.
func TestRelayNeverOvertakesPresence(t *testing.T) {
	_, storage, ts := setupTestServer(t)
	a, b := newTestClient(t), newTestClient(t)
	approvePairs(t, storage, [2]*TestClient{a, b})
	pa := dialPhone(t, ts, a, newApp)
	pa.waitPeers(states{b: "offline"})
	for i := 0; i < 7; i++ { // stays under the per-IP connection limit
		pb := dialPhone(t, ts, b, newApp)
		pb.send(relayTo(a, "hello"))
		pa.waitPeers(states{b: "ready"})
		pa.expectRelay(b, "hello")
		pb.conn.Close(websocket.StatusNormalClosure, "")
		pa.waitPeers(states{b: "offline"})
	}
}

func TestOldAppInTwoPairsIsShownAsOffline(t *testing.T) {
	srv, storage, ts := setupTestServer(t)
	srv.pollInterval = 20 * time.Millisecond
	a, b, c := newTestClient(t), newTestClient(t), newTestClient(t)
	approvePairs(t, storage, [2]*TestClient{a, b})
	pb := dialPhone(t, ts, b, newApp)
	pa := dialPhone(t, ts, a) // old app
	pa.expectType("peer_present")
	pb.waitPeers(states{a: "ready"})

	approvePairs(t, storage, [2]*TestClient{a, c})
	pb.waitPeers(states{a: "offline"})
	pb.send(relayTo(a, "dropped"))
	pa.expectType("peer_left")
	pa.expectQuiet()

	if err := storage.RevokePair(pairOf(t, a, c).ID()); err != nil {
		t.Fatal(err)
	}
	pb.waitPeers(states{a: "ready"})
	pa.expectType("peer_present")
	pb.send(relayTo(a, "works again"))
	pa.expectRelay(b, "works again")
}

// stall makes the server treat this phone's writer as stuck: messages queue up and
// nothing takes them out.
func stall(srv *Server, c *TestClient) *ClientConnection {
	srv.mu.Lock()
	defer srv.mu.Unlock()
	real := srv.callRoom[c.b64Key()]
	stuck := &ClientConnection{conn: real.conn, mode: "call", keyBase64: real.keyBase64, ctx: real.ctx,
		cancel: real.cancel, proto: real.proto, wake: make(chan struct{}, 1)}
	srv.callRoom[c.b64Key()] = stuck
	return stuck
}

func TestStalledPhoneIsDisconnectedWithoutHoldingUpItsSender(t *testing.T) {
	srv, storage, ts := setupTestServer(t)
	a, b, c := newTestClient(t), newTestClient(t), newTestClient(t)
	approvePairs(t, storage, [2]*TestClient{a, b}, [2]*TestClient{a, c})
	pa, pb, pc := dialPhone(t, ts, a, newApp), dialPhone(t, ts, b, newApp), dialPhone(t, ts, c, newApp)
	pa.waitPeers(states{b: "ready", c: "ready"})
	pb.waitPeers(states{a: "ready"})
	pc.waitPeers(states{a: "ready"})
	stuck := stall(srv, b)
	srv.mu.Lock()
	sender := srv.callRoom[a.b64Key()]
	srv.mu.Unlock()

	start := time.Now()
	for i := 0; i < maxQueuedRelays; i++ {
		srv.handleCallRelay(sender, relayTo(b, "queued"))
	}
	pa.expectQuiet() // B is behind but still within its limit
	srv.mu.Lock()
	queued := stuck.queuedRelays
	srv.mu.Unlock()
	if queued != maxQueuedRelays {
		t.Fatalf("%d relays queued, want %d", queued, maxQueuedRelays)
	}

	// One more cannot be delivered. Losing it silently could leave a call hanging.
	srv.handleCallRelay(sender, relayTo(b, "too many"))
	if elapsed := time.Since(start); elapsed > time.Second {
		t.Fatalf("the sender waited %v for a stalled phone", elapsed)
	}
	pa.waitPeers(states{b: "offline", c: "ready"})
	pb.expectClose(websocket.StatusTryAgainLater)
	pa.send(relayTo(c, "still fast"))
	pc.expectRelay(a, "still fast")
}

func TestLastMessageArrivesBeforeTheSenderIsShownOffline(t *testing.T) {
	for name, option := range map[string]func(*AuthMsg){"new app": newApp, "old app": func(*AuthMsg) {}} {
		t.Run(name, func(t *testing.T) {
			srv, storage, ts := setupTestServer(t)
			a, b := newTestClient(t), newTestClient(t)
			approvePairs(t, storage, [2]*TestClient{a, b})
			dialPhone(t, ts, b, option)
			pa := dialPhone(t, ts, a, newApp)
			pa.waitPeers(states{b: "ready"})
			stuck := stall(srv, b)
			srv.mu.Lock()
			srv.queuePresenceLocked(stuck) // A is online
			sender := srv.callRoom[a.b64Key()]
			srv.mu.Unlock()

			srv.handleCallRelay(sender, relayTo(b, "decline"))
			srv.unregisterClient(sender)

			first, last, online, offline := string(srv.nextOutgoing(stuck)), "", stateReady, stateOffline
			if name == "old app" {
				online, offline = "peer_present", "peer_left"
			}
			if !strings.Contains(first, online) {
				t.Fatalf("first message was %s", first)
			}
			if relay := string(srv.nextOutgoing(stuck)); !strings.Contains(relay, "decline") {
				t.Fatalf("second message was %s", relay)
			}
			if last = string(srv.nextOutgoing(stuck)); !strings.Contains(last, offline) {
				t.Fatalf("third message was %s", last)
			}
		})
	}
}

func TestReconnectingPhoneReusesItsSlotWhenFull(t *testing.T) {
	srv, storage, ts := setupTestServer(t)
	srv.rateLimiter.maxConcurrent = 2
	a, b, c := newTestClient(t), newTestClient(t), newTestClient(t)
	approvePairs(t, storage, [2]*TestClient{a, b}, [2]*TestClient{a, c})
	pa, pb := dialPhone(t, ts, a, newApp), dialPhone(t, ts, b, newApp)
	pa.waitPeers(states{b: "ready", c: "offline"})
	pb.waitPeers(states{a: "ready"})

	dialPhone(t, ts, c, newApp).expectClose(CloseRateLimited)
	pa2 := dialPhone(t, ts, a, newApp)
	pa2.waitPeers(states{b: "ready", c: "offline"})
	pa.expectClose(CloseReplaced)

	// The replaced connection gives its slot back, so the limit still holds.
	deadline := time.Now().Add(3 * time.Second)
	for {
		srv.rateLimiter.mu.Lock()
		n := srv.rateLimiter.currentConn
		srv.rateLimiter.mu.Unlock()
		if n == 2 {
			break
		}
		if time.Now().After(deadline) {
			t.Fatalf("%d slots in use, want 2", n)
		}
		time.Sleep(time.Millisecond)
	}
	dialPhone(t, ts, c, newApp).expectClose(CloseRateLimited)
}
