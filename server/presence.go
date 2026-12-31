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
	var changed, removed []*ClientConnection
	for key, client := range s.callRoom {
		if samePeers(previous[key], next[key]) {
			continue
		}
		if len(next[key]) == 0 {
			delete(s.callRoom, key)
			removed = append(removed, client)
			continue
		}
		client.presenceDirty = true
		changed = append(changed, client)
	}
	s.mu.Unlock()

	s.flushPresence(changed)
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

// markPeersLocked flags every connected phone paired with key for a new list.
func (s *Server) markPeersLocked(key string) []*ClientConnection {
	var marked []*ClientConnection
	for peerKey := range s.pairs[key] {
		if peer := s.callRoom[peerKey]; peer != nil {
			peer.presenceDirty = true
			marked = append(marked, peer)
		}
	}
	return marked
}

// flushPresence sends without waiting, so one slow phone cannot delay the others.
func (s *Server) flushPresence(clients []*ClientConnection) {
	for _, client := range clients {
		go s.deliver(client, nil)
	}
}

// deliver writes any outstanding presence and then msg. A relayed message can
// therefore never overtake the news that its sender is online.
func (s *Server) deliver(client *ClientConnection, msg []byte) {
	client.writeMu.Lock()
	defer client.writeMu.Unlock()

	if presence := s.takePresence(client); presence != nil {
		writeWithTimeout(client, presence, 5*time.Second)
	}
	if msg != nil {
		writeWithTimeout(client, msg, 2*time.Second)
	}
}

func writeWithTimeout(client *ClientConnection, msg []byte, timeout time.Duration) {
	ctx, cancel := context.WithTimeout(client.ctx, timeout)
	defer cancel()
	_ = client.conn.Write(ctx, websocket.MessageText, msg)
}

// takePresence returns the presence message this phone still needs, if any.
func (s *Server) takePresence(client *ClientConnection) []byte {
	s.mu.Lock()
	defer s.mu.Unlock()

	if !client.presenceDirty || s.callRoom[client.keyBase64] != client {
		return nil
	}
	client.presenceDirty = false

	if !client.multiPhone() {
		return s.legacyPresenceLocked(client)
	}

	peers := make([]PeerState, 0, len(s.pairs[client.keyBase64]))
	for key := range s.pairs[client.keyBase64] {
		state := stateOffline
		if peer := s.callRoom[key]; peer != nil {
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
		peer = s.callRoom[key]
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
// Messages are never queued; they are dropped if the phone is absent.
func (s *Server) handleCallRelay(sender *ClientConnection, relay RelayMsg) {
	s.mu.Lock()
	to := relay.To
	if to == "" && !sender.multiPhone() {
		to, _ = s.onlyPeerLocked(sender.keyBase64)
	}
	var target *ClientConnection
	if s.callRoom[sender.keyBase64] == sender && s.pairs[sender.keyBase64][to] {
		target = s.callRoom[to]
	}
	if target != nil && !target.multiPhone() {
		// An old app cannot tell senders apart.
		if _, ok := s.onlyPeerLocked(to); !ok {
			target = nil
		}
	}
	s.mu.Unlock()

	if target == nil {
		return
	}
	msg, _ := json.Marshal(RelayMsg{V: 1, T: "relay", Data: relay.Data, From: sender.keyBase64})
	s.deliver(target, msg)
}

func (s *Server) handleStatus(client *ClientConnection, busy bool) {
	s.mu.Lock()
	var peers []*ClientConnection
	if s.callRoom[client.keyBase64] == client && client.busy != busy {
		client.busy = busy
		peers = s.markPeersLocked(client.keyBase64)
	}
	s.mu.Unlock()
	s.flushPresence(peers)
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
	client.presenceDirty = true
	s.mu.Unlock()
	s.flushPresence([]*ClientConnection{client})
}

// closeAsync avoids waiting for a close handshake from a phone that may be gone.
func closeAsync(client *ClientConnection, code websocket.StatusCode, reason string) {
	go func() {
		client.conn.Close(code, reason)
		client.cancel()
	}()
}
