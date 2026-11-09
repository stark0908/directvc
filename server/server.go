package main

import (
	"context"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"net"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/coder/websocket"
)

const (
	MaxMessageSize     = 64 * 1024
	AuthTimeout        = 5 * time.Second
	PingInterval       = 20 * time.Second
	PongWait           = 60 * time.Second
	CallRoomTimeout    = 11 * time.Minute
	PairingSlotTimeout = 10 * time.Minute
	IdleShutdownTime   = 4 * time.Hour

	CloseInvalidMessage = 4400
	CloseAuthFailed     = 4401
	CloseNotApproved    = 4403
	CloseRoomFull       = 4404
	CloseTimedOut       = 4408
	CloseReplaced       = 4409
	CloseRateLimited    = 4429
)

type ClientConnection struct {
	conn       *websocket.Conn
	mode       string // "call" or "pair"
	keyDER     []byte
	keyBase64  string
	msgLimiter *MessageLimiter
	ctx        context.Context
	cancel     context.CancelFunc
	// Protected by Server.mu. Completion must precede either phone leaving.
	pairingComplete bool
}

type Server struct {
	storage     *Storage
	rateLimiter *RateLimiter

	mu           sync.Mutex
	callRoom     map[string]*ClientConnection // keyed by keyBase64 (max 2)
	pairingRoom  map[string]*ClientConnection // keyed by keyBase64 (max 2)
	pairConfirms map[string]PairConfirmMsg    // keyed by keyBase64

	idleTimer     *time.Timer
	onIdleTimeout func()
}

type BaseMsg struct {
	V int    `json:"v"`
	T string `json:"t"`
}

type ChallengeMsg struct {
	V     int    `json:"v"`
	T     string `json:"t"`
	Nonce string `json:"nonce"`
}

type AuthMsg struct {
	V    int    `json:"v"`
	T    string `json:"t"`
	Mode string `json:"mode"`
	Key  string `json:"key"`
	Sig  string `json:"sig"`
}

type RelayMsg struct {
	V    int    `json:"v"`
	T    string `json:"t"`
	Data string `json:"data"`
}

type PairConfirmMsg struct {
	V      int      `json:"v"`
	T      string   `json:"t"`
	Keys   []string `json:"keys"`
	Nonces []string `json:"nonces"`
	Sig    string   `json:"sig"`
}

type PairFailedMsg struct {
	V      int    `json:"v"`
	T      string `json:"t"`
	Reason string `json:"reason"`
}

func NewServer(storage *Storage, onIdleTimeout func()) *Server {
	s := &Server{
		storage:       storage,
		rateLimiter:   NewRateLimiter(8, 30, time.Minute),
		callRoom:      make(map[string]*ClientConnection),
		pairingRoom:   make(map[string]*ClientConnection),
		pairConfirms:  make(map[string]PairConfirmMsg),
		onIdleTimeout: onIdleTimeout,
	}
	s.resetIdleTimer()
	return s
}

func (s *Server) resetIdleTimer() {
	s.mu.Lock()
	defer s.mu.Unlock()

	if s.idleTimer != nil {
		s.idleTimer.Stop()
	}
	if s.onIdleTimeout != nil {
		s.idleTimer = time.AfterFunc(IdleShutdownTime, s.onIdleTimeout)
	}
}

func (s *Server) HandleWebSocket(w http.ResponseWriter, r *http.Request) {
	clientIP, _, _ := net.SplitHostPort(r.RemoteAddr)
	if fwd := r.Header.Get("X-Forwarded-For"); fwd != "" {
		parts := strings.Split(fwd, ",")
		if len(parts) > 0 && strings.TrimSpace(parts[0]) != "" {
			clientIP = strings.TrimSpace(parts[0])
		}
	}
	if !s.rateLimiter.TryAcquirePreAuth(clientIP) {
		http.Error(w, "Rate limit reached", http.StatusTooManyRequests)
		return
	}
	isPromoted := false
	defer func() {
		if isPromoted {
			s.rateLimiter.ReleaseConnection()
		} else {
			s.rateLimiter.ReleasePreAuth()
		}
	}()

	c, err := websocket.Accept(w, r, &websocket.AcceptOptions{
		InsecureSkipVerify: true, // Sitting behind Tailscale Funnel proxy on 127.0.0.1
	})
	if err != nil {
		return
	}
	defer c.Close(websocket.StatusInternalError, "")

	c.SetReadLimit(MaxMessageSize)

	// Step 1: Send challenge (random 32 bytes)
	challengeNonce := make([]byte, 32)
	if _, err := rand.Read(challengeNonce); err != nil {
		c.Close(websocket.StatusInternalError, "internal error")
		return
	}

	challengeMsg := ChallengeMsg{
		V:     1,
		T:     "challenge",
		Nonce: base64.RawURLEncoding.EncodeToString(challengeNonce),
	}
	challengeBytes, _ := json.Marshal(challengeMsg)
	if err := c.Write(r.Context(), websocket.MessageText, challengeBytes); err != nil {
		return
	}

	// Step 2: Auth within 5 seconds
	authCtx, authCancel := context.WithTimeout(r.Context(), AuthTimeout)
	defer authCancel()

	_, authBytes, err := c.Read(authCtx)
	if err != nil {
		c.Close(CloseTimedOut, "auth timeout")
		return
	}

	var auth AuthMsg
	if err := json.Unmarshal(authBytes, &auth); err != nil || auth.V != 1 || auth.T != "auth" {
		c.Close(CloseInvalidMessage, "invalid auth message")
		return
	}

	keyDER, err := base64.RawURLEncoding.DecodeString(auth.Key)
	if err != nil {
		c.Close(CloseAuthFailed, "invalid key encoding")
		return
	}

	sigDER, err := base64.RawURLEncoding.DecodeString(auth.Sig)
	if err != nil {
		c.Close(CloseAuthFailed, "invalid sig encoding")
		return
	}

	// Verify signature: "DirectVC-daemon-v1" || challengeNonce
	expectedAuthData := ComputeDaemonAuthData(challengeNonce)
	if err := VerifyECDSASignature(keyDER, expectedAuthData, sigDER); err != nil {
		c.Close(CloseAuthFailed, "auth signature failed")
		return
	}

	// Mode verification
	switch auth.Mode {
	case "call":
		approved, err := s.storage.IsKeyApproved(auth.Key)
		if err != nil || !approved {
			c.Close(CloseNotApproved, "key not approved")
			return
		}
	case "pair":
		windowOpen, err := s.storage.IsPairingWindowOpen()
		if err != nil || !windowOpen {
			c.Close(CloseNotApproved, "pairing window closed")
			return
		}
	default:
		c.Close(CloseInvalidMessage, "invalid auth mode")
		return
	}

	// Auth successful: send auth_ok
	authOkBytes, _ := json.Marshal(BaseMsg{V: 1, T: "auth_ok"})
	if err := c.Write(r.Context(), websocket.MessageText, authOkBytes); err != nil {
		return
	}

	if !s.rateLimiter.PromoteToAuthenticated() {
		c.Close(CloseRateLimited, "concurrent connection limit reached")
		return
	}
	isPromoted = true

	s.resetIdleTimer()

	clientCtx, clientCancel := context.WithCancel(r.Context())
	defer clientCancel()

	client := &ClientConnection{
		conn:       c,
		mode:       auth.Mode,
		keyDER:     keyDER,
		keyBase64:  auth.Key,
		msgLimiter: NewMessageLimiter(50),
		ctx:        clientCtx,
		cancel:     clientCancel,
	}

	// Register in room & handle connection replacement
	s.registerClient(client)
	defer s.unregisterClient(client)

	// Keepalive ping loop
	go s.pingLoop(client)

	// Waiting timeout in room (11 min for call, 10 min for pair)
	roomTimeout := CallRoomTimeout
	if auth.Mode == "pair" {
		roomTimeout = PairingSlotTimeout
	}
	roomTimer := time.AfterFunc(roomTimeout, func() {
		client.conn.Close(CloseTimedOut, "room timeout")
		client.cancel()
	})
	defer roomTimer.Stop()

	// Main message read loop
	for {
		_, msgBytes, err := c.Read(client.ctx)
		if err != nil {
			break
		}

		// Rate limit per connection
		if !client.msgLimiter.Allow() {
			c.Close(CloseRateLimited, "too many messages")
			break
		}

		var base BaseMsg
		if err := json.Unmarshal(msgBytes, &base); err != nil || base.V != 1 {
			c.Close(CloseInvalidMessage, "invalid message format")
			break
		}

		s.resetIdleTimer()

		switch base.T {
		case "relay":
			var relay RelayMsg
			if err := json.Unmarshal(msgBytes, &relay); err != nil {
				c.Close(CloseInvalidMessage, "invalid relay message")
				return
			}
			s.handleRelay(client, msgBytes)

		case "pair_confirm":
			if client.mode != "pair" {
				c.Close(CloseInvalidMessage, "pair_confirm not allowed in call mode")
				return
			}
			var confirm PairConfirmMsg
			if err := json.Unmarshal(msgBytes, &confirm); err != nil {
				c.Close(CloseInvalidMessage, "invalid pair_confirm message")
				return
			}
			s.handlePairConfirm(client, confirm)

		default:
			c.Close(CloseInvalidMessage, "unknown message type")
			return
		}
	}
}

func (s *Server) registerClient(client *ClientConnection) {
	s.mu.Lock()

	room := s.callRoom
	if client.mode == "pair" {
		room = s.pairingRoom
	}

	// Check if already connected with same key (connection replacement, Section 7.3 rule 7)
	if existing, found := room[client.keyBase64]; found {
		existing.conn.Close(CloseReplaced, "replaced by newer connection")
		existing.cancel()
		delete(room, client.keyBase64)
	} else if len(room) >= 2 {
		s.mu.Unlock()
		client.conn.Close(CloseRoomFull, "room is full")
		client.cancel()
		return
	}

	room[client.keyBase64] = client

	// Check if room is full (2 clients) - collect recipients, unlock before writing (SERVER-AVAIL-03)
	var notifyRecipients []*ClientConnection
	var notifyMsg []byte
	if len(room) == 2 {
		if client.mode == "call" {
			notifyMsg, _ = json.Marshal(BaseMsg{V: 1, T: "peer_present"})
		} else {
			notifyMsg, _ = json.Marshal(BaseMsg{V: 1, T: "pair_ready"})
		}
		for _, peer := range room {
			notifyRecipients = append(notifyRecipients, peer)
		}
	}
	s.mu.Unlock()

	for _, peer := range notifyRecipients {
		writeCtx, cancel := context.WithTimeout(peer.ctx, 5*time.Second)
		_ = peer.conn.Write(writeCtx, websocket.MessageText, notifyMsg)
		cancel()
	}
}

func (s *Server) unregisterClient(client *ClientConnection) {
	s.mu.Lock()

	room := s.callRoom
	if client.mode == "pair" {
		room = s.pairingRoom
	}

	var notifyRecipients []*ClientConnection
	var peerLeftMsg []byte
	if current, exists := room[client.keyBase64]; exists && current == client {
		delete(room, client.keyBase64)
		if client.mode == "pair" {
			delete(s.pairConfirms, client.keyBase64)
			if len(room) > 0 && !client.pairingComplete {
				s.abortPairingLocked("peer disconnected during pairing", false)
				return // abortPairingLocked releases s.mu
			}
		}

		// Notify remaining peer if in call room
		if client.mode == "call" {
			peerLeftMsg, _ = json.Marshal(BaseMsg{V: 1, T: "peer_left"})
			for _, peer := range room {
				notifyRecipients = append(notifyRecipients, peer)
			}
		}
	}
	s.mu.Unlock()

	for _, peer := range notifyRecipients {
		writeCtx, cancel := context.WithTimeout(peer.ctx, 5*time.Second)
		_ = peer.conn.Write(writeCtx, websocket.MessageText, peerLeftMsg)
		cancel()
	}
}

func (s *Server) handleRelay(sender *ClientConnection, rawMsg []byte) {
	s.mu.Lock()
	room := s.callRoom
	if sender.mode == "pair" {
		room = s.pairingRoom
	}

	var peer *ClientConnection
	for k, c := range room {
		if k != sender.keyBase64 {
			peer = c
			break
		}
	}
	s.mu.Unlock()

	// Relay messages are never queued; dropped if peer is absent (Section 7.3 Rule 6)
	if peer != nil {
		writeCtx, cancel := context.WithTimeout(peer.ctx, 2*time.Second)
		_ = peer.conn.Write(writeCtx, websocket.MessageText, rawMsg)
		cancel()
	}
}

func (s *Server) handlePairConfirm(sender *ClientConnection, confirm PairConfirmMsg) {
	s.mu.Lock()
	if s.pairingRoom[sender.keyBase64] != sender || sender.pairingComplete {
		s.mu.Unlock()
		return
	}

	if len(confirm.Keys) != 2 || len(confirm.Nonces) != 2 {
		s.abortPairingLocked("invalid confirmation fields")
		return
	}

	// Confirm keys must match authenticated room participants
	if _, exists := s.pairingRoom[confirm.Keys[0]]; !exists {
		s.abortPairingLocked("confirmation key not in pairing room")
		return
	}
	if _, exists := s.pairingRoom[confirm.Keys[1]]; !exists {
		s.abortPairingLocked("confirmation key not in pairing room")
		return
	}

	s.pairConfirms[sender.keyBase64] = confirm

	if len(s.pairConfirms) < 2 {
		s.mu.Unlock()
		return
	}

	// Both phones sent pair_confirm!
	var confirms []PairConfirmMsg
	for _, c := range s.pairConfirms {
		confirms = append(confirms, c)
	}

	c1, c2 := confirms[0], confirms[1]

	// 1. Verify keys and nonces match between both phones
	if c1.Keys[0] != c2.Keys[0] || c1.Keys[1] != c2.Keys[1] ||
		c1.Nonces[0] != c2.Nonces[0] || c1.Nonces[1] != c2.Nonces[1] {
		s.abortPairingLocked("confirmation keys or nonces mismatch")
		return
	}

	pkLow, err1 := base64.RawURLEncoding.DecodeString(c1.Keys[0])
	pkHigh, err2 := base64.RawURLEncoding.DecodeString(c1.Keys[1])
	nonceLow, err3 := base64.RawURLEncoding.DecodeString(c1.Nonces[0])
	nonceHigh, err4 := base64.RawURLEncoding.DecodeString(c1.Nonces[1])
	if err1 != nil || err2 != nil || err3 != nil || err4 != nil {
		s.abortPairingLocked("malformed confirmation base64")
		return
	}

	// Verify ordering
	if CompareByteArrays(pkLow, pkHigh) >= 0 {
		s.abortPairingLocked("keys not in low then high order")
		return
	}

	// 2. Verify each client's signature strictly against its own authenticated public key
	confirmData := ComputePairConfirmData(pkLow, pkHigh, nonceLow, nonceHigh)
	for clientKey, c := range s.pairConfirms {
		sigBytes, err := base64.RawURLEncoding.DecodeString(c.Sig)
		if err != nil {
			s.abortPairingLocked("invalid signature encoding")
			return
		}
		clientConn, ok := s.pairingRoom[clientKey]
		if !ok {
			s.abortPairingLocked("confirmation sender not in pairing room")
			return
		}
		if err := VerifyECDSASignature(clientConn.keyDER, confirmData, sigBytes); err != nil {
			s.abortPairingLocked("pairing signature verification failed for client")
			return
		}
	}

	// 3. Compute 8-digit code
	code := DerivePairingCode(pkLow, pkHigh, nonceLow, nonceHigh)

	// 4. Save to pending.json (expires in 30 minutes, Section 7.3)
	keys := []string{c1.Keys[0], c1.Keys[1]}
	if err := s.storage.SavePendingPair(keys, code, 30*time.Minute); err != nil {
		s.abortPairingLocked("failed to write pending pair")
		return
	}

	// 5. Send pair_done to both phones outside lock (SERVER-BLOCK-01 & SERVER-AVAIL-03)
	var doneClients []*ClientConnection
	for _, cl := range s.pairingRoom {
		cl.pairingComplete = true
		doneClients = append(doneClients, cl)
	}
	s.mu.Unlock()

	doneBytes, _ := json.Marshal(BaseMsg{V: 1, T: "pair_done"})
	for _, cl := range doneClients {
		writeCtx, cancel := context.WithTimeout(cl.ctx, 5*time.Second)
		_ = cl.conn.Write(writeCtx, websocket.MessageText, doneBytes)
		cancel()
	}
}

func (s *Server) abortPairingLocked(reason string, recordFailure ...bool) {
	if len(recordFailure) == 0 || recordFailure[0] {
		_ = s.storage.RecordPairingFailure()
	}
	failMsg, _ := json.Marshal(PairFailedMsg{V: 1, T: "pair_failed", Reason: reason})
	var clients []*ClientConnection
	for _, cl := range s.pairingRoom {
		clients = append(clients, cl)
	}
	s.pairingRoom = make(map[string]*ClientConnection)
	s.pairConfirms = make(map[string]PairConfirmMsg)
	s.mu.Unlock()

	for _, cl := range clients {
		writeCtx, cancel := context.WithTimeout(cl.ctx, 2*time.Second)
		_ = cl.conn.Write(writeCtx, websocket.MessageText, failMsg)
		cancel()
		cl.conn.Close(CloseInvalidMessage, reason)
		cl.cancel()
	}
}

func (s *Server) pingLoop(client *ClientConnection) {
	ticker := time.NewTicker(PingInterval)
	defer ticker.Stop()

	for {
		select {
		case <-client.ctx.Done():
			return
		case <-ticker.C:
			ctx, cancel := context.WithTimeout(client.ctx, 5*time.Second)
			err := client.conn.Ping(ctx)
			cancel()
			if err != nil {
				client.conn.Close(websocket.StatusGoingAway, "ping failed")
				client.cancel()
				return
			}
		}
	}
}

// StartListening starts HTTP server on 127.0.0.1:8787 path /ws
func (s *Server) StartListening(addr string) (*http.Server, net.Listener, error) {
	if addr == "" {
		addr = "127.0.0.1:8787"
	}

	listener, err := net.Listen("tcp", addr)
	if err != nil {
		return nil, nil, err
	}

	mux := http.NewServeMux()
	mux.HandleFunc("/ws", s.HandleWebSocket)

	server := &http.Server{
		Handler:      mux,
		ReadTimeout:  PongWait,
		WriteTimeout: 10 * time.Second,
	}

	go func() {
		_ = server.Serve(listener)
	}()

	return server, listener, nil
}
