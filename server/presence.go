package main

import (
	"context"
	"encoding/json"
	"sort"
	"time"

	"github.com/coder/websocket"
)

const (
	// MultiPhoneProto is the first app protocol that understands several phones.
	MultiPhoneProto = 2

	PairsPollInterval = 2 * time.Second

	// Enough for a burst of call setup messages. A phone further behind than this is
	// disconnected, because losing one of them silently would leave a call hanging.
	maxQueuedRelays = 64
	writeTimeout    = 5 * time.Second

	stateOffline = "offline"
	stateReady   = "ready"
	stateBusy    = "busy"
)

type PeerState struct {
	Key   string `json:"key"`
	State string `json:"state"`
}

// PeersMsg is always the full list for one phone, so a missed update repairs itself.
type PeersMsg struct {
	V     int         `json:"v"`
	T     string      `json:"t"`
	Rev   uint64      `json:"rev"`
	Peers []PeerState `json:"peers"`
}

type StatusMsg struct {
	V    int    `json:"v"`
	T    string `json:"t"`
	Busy bool   `json:"busy"`
}

type UnpairMsg struct {
	V   int    `json:"v"`
	T   string `json:"t"`
	Key string `json:"key"`
}

// peerGraph maps each key to the keys it is paired with.
type peerGraph map[string]map[string]bool

func buildPeerGraph(pairs []Pair) peerGraph {
	g := make(peerGraph)
	link := func(a, b string) {
		if g[a] == nil {
			g[a] = make(map[string]bool)
		}
		g[a][b] = true
	}
	for _, p := range pairs {
		link(p[0], p[1])
		link(p[1], p[0])
	}
	return g
}

func samePeers(a, b map[string]bool) bool {
	if len(a) != len(b) {
		return false
	}
	for k := range a {
		if !b[k] {
			return false
		}
	}
	return true
}

func (c *ClientConnection) multiPhone() bool { return c.proto >= MultiPhoneProto }

// refreshPairs applies the pairs file to connected phones. refreshMu keeps an
// older read of the file from being applied after a newer one.
func (s *Server) refreshPairs() error {
	s.refreshMu.Lock()
	defer s.refreshMu.Unlock()

	pairs, err := s.storage.LoadPairs()
	if err != nil {
		return err // keep the last good list for phones already connected
	}
	next := buildPeerGraph(pairs)

	s.mu.Lock()
	previous := s.pairs
	s.pairs = next
	var changed []string
	var removed []*ClientConnection
	for key, client := range s.callRoom {
		if samePeers(previous[key], next[key]) {
			continue
		}
		if len(next[key]) == 0 {
			delete(s.callRoom, key)
			removed = append(removed, client)
			continue
		}
		changed = append(changed, key)
	}
	// After every removal, so that each list shows the final state.
	for _, key := range changed {
		client := s.callRoom[key]
		s.queuePresenceLocked(client)
		if !client.multiPhone() {
			// Its number of pairs decides whether others can reach an old app.
			s.queuePeersPresenceLocked(key)
		}
	}
	s.mu.Unlock()

	for _, client := range removed {
		closeAsync(client, CloseNotApproved, "key not approved")
	}
	return nil
}

// startPairsPollLocked picks up CLI changes while any phone is connected.
func (s *Server) startPairsPollLocked() {
	if s.polling {
		return
	}
	s.polling = true
	go func() {
		ticker := time.NewTicker(s.pollInterval)
		defer ticker.Stop()
		for range ticker.C {
			s.mu.Lock()
			if len(s.callRoom) == 0 {
				s.polling = false
				s.mu.Unlock()
				return
			}
			s.mu.Unlock()
			_ = s.refreshPairs()
		}
	}()
}

// outgoingMsg is one message waiting for a phone's writer.
type outgoingMsg struct {
	data     []byte
	presence bool
}

// queuePeersPresenceLocked tells every connected phone paired with key what changed.
func (s *Server) queuePeersPresenceLocked(key string) {
	for peerKey := range s.pairs[key] {
		if peer := s.callRoom[peerKey]; peer != nil {
			s.queuePresenceLocked(peer)
		}
	}
}

// queuePresenceLocked queues the state as it is now. Presence and relays share one
// queue, so a phone hears that a peer is online before that peer's first message,
// and that it left only after its last. Of several lists in a row, the newest wins.
func (s *Server) queuePresenceLocked(client *ClientConnection) {
	data := s.presenceLocked(client)
	if data == nil {
		return
	}
	msg := outgoingMsg{data: data, presence: true}
	if last := len(client.queue) - 1; last >= 0 && client.queue[last].presence {
		client.queue[last] = msg
	} else {
		client.queue = append(client.queue, msg)
	}
	client.wakeWriter()
}

// queueRelayLocked reports false when the phone is too far behind.
func (s *Server) queueRelayLocked(client *ClientConnection, data []byte) bool {
	if client.queuedRelays >= maxQueuedRelays {
		return false
	}
	client.queuedRelays++
	client.queue = append(client.queue, outgoingMsg{data: data})
	client.wakeWriter()
	return true
}

func (c *ClientConnection) wakeWriter() {
	select {
	case c.wake <- struct{}{}:
	default: // already due to run
	}
}

// writeLoop is the only sender of presence and relays to one phone, so a stalled
// phone holds up nobody else.
func (s *Server) writeLoop(client *ClientConnection) {
	for {
		select {
		case <-client.ctx.Done():
			return
		case <-client.wake:
		}
		for client.ctx.Err() == nil {
			data := s.nextOutgoing(client)
			if data == nil {
				break
			}
			writeWithTimeout(client, data, writeTimeout)
		}
	}
}

func (s *Server) nextOutgoing(client *ClientConnection) []byte {
	s.mu.Lock()
	defer s.mu.Unlock()
	if len(client.queue) == 0 {
		return nil
	}
	msg := client.queue[0]
	client.queue = client.queue[1:]
	if !msg.presence {
		client.queuedRelays--
	}
	return msg.data
}

func writeWithTimeout(client *ClientConnection, msg []byte, timeout time.Duration) {
	ctx, cancel := context.WithTimeout(client.ctx, timeout)
	defer cancel()
	_ = client.conn.Write(ctx, websocket.MessageText, msg)
}

// reachableLocked returns the connection for key if messages can be sent to it.
// An old app cannot tell senders apart, so it is reachable only while it has
// exactly one pair. Presence and relays must agree on this.
func (s *Server) reachableLocked(key string) *ClientConnection {
	client := s.callRoom[key]
	if client != nil && !client.multiPhone() {
		if _, ok := s.onlyPeerLocked(key); !ok {
			return nil
		}
	}
	return client
}

// presenceLocked builds the presence message for one phone, or nil if an old app
// has nothing new to hear.
func (s *Server) presenceLocked(client *ClientConnection) []byte {
	if !client.multiPhone() {
		return s.legacyPresenceLocked(client)
	}

	peers := make([]PeerState, 0, len(s.pairs[client.keyBase64]))
	for key := range s.pairs[client.keyBase64] {
		state := stateOffline
		if peer := s.reachableLocked(key); peer != nil {
			state = stateReady
			if peer.busy {
				state = stateBusy
			}
		}
		peers = append(peers, PeerState{Key: key, State: state})
	}
	sort.Slice(peers, func(i, j int) bool { return peers[i].Key < peers[j].Key })

	s.presenceRev++
	msg, _ := json.Marshal(PeersMsg{V: 1, T: "peers", Rev: s.presenceRev, Peers: peers})
	return msg
}

// legacyPresenceLocked keeps pre-2.2 apps working. They know one other phone, so
// they only hear about it while their key is in exactly one pair. A reconnected
// peer is announced again, as before.
func (s *Server) legacyPresenceLocked(client *ClientConnection) []byte {
	var peer *ClientConnection
	if key, ok := s.onlyPeerLocked(client.keyBase64); ok {
		peer = s.reachableLocked(key)
	}
	if peer == client.announcedPeer {
		return nil
	}
	client.announcedPeer = peer

	event := "peer_present"
	if peer == nil {
		event = "peer_left"
	}
	msg, _ := json.Marshal(BaseMsg{V: 1, T: event})
	return msg
}

func (s *Server) onlyPeerLocked(key string) (string, bool) {
	if len(s.pairs[key]) != 1 {
		return "", false
	}
	for peer := range s.pairs[key] {
		return peer, true
	}
	return "", false
}

// handleCallRelay forwards to one named phone, and only inside an approved pair.
// Messages are dropped if the phone is absent.
func (s *Server) handleCallRelay(sender *ClientConnection, relay RelayMsg) {
	s.mu.Lock()
	to := relay.To
	if to == "" && !sender.multiPhone() {
		to, _ = s.onlyPeerLocked(sender.keyBase64)
	}
	var target *ClientConnection
	if s.callRoom[sender.keyBase64] == sender && s.pairs[sender.keyBase64][to] {
		target = s.reachableLocked(to)
	}
	if target == nil {
		s.mu.Unlock()
		return
	}
	msg, _ := json.Marshal(RelayMsg{V: 1, T: "relay", Data: relay.Data, From: sender.keyBase64})
	queued := s.queueRelayLocked(target, msg)
	if !queued {
		delete(s.callRoom, to)
		s.queuePeersPresenceLocked(to)
	}
	s.mu.Unlock()

	if !queued {
		closeAsync(target, websocket.StatusTryAgainLater, "too far behind")
	}
}

func (s *Server) handleStatus(client *ClientConnection, busy bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.callRoom[client.keyBase64] == client && client.busy != busy {
		client.busy = busy
		s.queuePeersPresenceLocked(client.keyBase64)
	}
}

// handleUnpair removes the sender's own pair with key. The new list, or a 4403
// close when no pairs remain, tells the phone that it worked.
func (s *Server) handleUnpair(client *ClientConnection, key string) {
	if err := s.storage.Unpair(client.keyBase64, key); err != nil {
		return // the phone still sees the pair listed and can try again
	}
	if err := s.refreshPairs(); err != nil {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.callRoom[client.keyBase64] == client {
		s.queuePresenceLocked(client)
	}
}

// closeAsync avoids waiting for a close handshake from a phone that may be gone.
func closeAsync(client *ClientConnection, code websocket.StatusCode, reason string) {
	go func() {
		client.conn.Close(code, reason)
		client.cancel()
	}()
}
