package main

import (
	"sync"
	"time"
)

type RateLimiter struct {
	mu            sync.Mutex
	maxConcurrent int
	currentConn   int

	maxPreAuth     int
	currentPreAuth int

	newConnRateLimit  int
	newConnWindow     time.Duration
	newConnTimestamps []time.Time

	lastIPPrune     time.Time
	perIPRateLimit  int
	perIPTimestamps map[string][]time.Time
}

func NewRateLimiter(maxConcurrent, newConnRateLimit int, window time.Duration) *RateLimiter {
	return &RateLimiter{
		maxConcurrent:    maxConcurrent,
		maxPreAuth:       32,
		newConnRateLimit: newConnRateLimit,
		newConnWindow:    window,
		perIPRateLimit:   15,
		perIPTimestamps:  make(map[string][]time.Time),
	}
}

func (rl *RateLimiter) TryAcquirePreAuth(clientIP ...string) bool {
	rl.mu.Lock()
	defer rl.mu.Unlock()

	now := time.Now()
	cutoff := now.Add(-rl.newConnWindow)

	// Filter timestamps outside window
	valid := rl.newConnTimestamps[:0]
	for _, t := range rl.newConnTimestamps {
		if t.After(cutoff) {
			valid = append(valid, t)
		}
	}
	rl.newConnTimestamps = valid

	// Prune inactive IPs at most once per window, including when requests are rejected.
	if rl.lastIPPrune.IsZero() || now.Sub(rl.lastIPPrune) >= rl.newConnWindow {
		for key, timestamps := range rl.perIPTimestamps {
			if len(timestamps) == 0 || !timestamps[len(timestamps)-1].After(cutoff) {
				delete(rl.perIPTimestamps, key)
			}
		}
		rl.lastIPPrune = now
	}

	// Check per-IP pre-auth limit if IP provided (SERVER-AVAIL-01)
	var ip string
	if len(clientIP) > 0 && clientIP[0] != "" {
		ip = clientIP[0]
		if rl.perIPTimestamps == nil {
			rl.perIPTimestamps = make(map[string][]time.Time)
		}
		ipValid := rl.perIPTimestamps[ip][:0]
		for _, t := range rl.perIPTimestamps[ip] {
			if t.After(cutoff) {
				ipValid = append(ipValid, t)
			}
		}
		if len(ipValid) == 0 {
			delete(rl.perIPTimestamps, ip)
		} else {
			rl.perIPTimestamps[ip] = ipValid
		}
		if rl.perIPRateLimit > 0 && len(ipValid) >= rl.perIPRateLimit {
			return false
		}
	}

	// Check new connections per minute
	if len(rl.newConnTimestamps) >= rl.newConnRateLimit {
		return false
	}

	// Check unauthenticated concurrent connections
	if rl.maxPreAuth > 0 && rl.currentPreAuth >= rl.maxPreAuth {
		return false
	}

	rl.currentPreAuth++
	rl.newConnTimestamps = append(rl.newConnTimestamps, now)
	if ip != "" {
		rl.perIPTimestamps[ip] = append(rl.perIPTimestamps[ip], now)
	}
	return true
}

func (rl *RateLimiter) ReleasePreAuth() {
	rl.mu.Lock()
	defer rl.mu.Unlock()
	if rl.currentPreAuth > 0 {
		rl.currentPreAuth--
	}
}

func (rl *RateLimiter) PromoteToAuthenticated() bool {
	rl.mu.Lock()
	defer rl.mu.Unlock()

	if rl.currentConn >= rl.maxConcurrent {
		return false
	}
	if rl.currentPreAuth > 0 {
		rl.currentPreAuth--
	}
	rl.currentConn++
	return true
}

func (rl *RateLimiter) TryAcquireConnection() bool {
	rl.mu.Lock()
	defer rl.mu.Unlock()

	now := time.Now()
	cutoff := now.Add(-rl.newConnWindow)

	// Filter timestamps outside window
	valid := rl.newConnTimestamps[:0]
	for _, t := range rl.newConnTimestamps {
		if t.After(cutoff) {
			valid = append(valid, t)
		}
	}
	rl.newConnTimestamps = valid

	// Check new connections per minute
	if len(rl.newConnTimestamps) >= rl.newConnRateLimit {
		return false
	}

	// Check concurrent connections
	if rl.currentConn >= rl.maxConcurrent {
		return false
	}

	rl.currentConn++
	rl.newConnTimestamps = append(rl.newConnTimestamps, now)
	return true
}

func (rl *RateLimiter) ReleaseConnection() {
	rl.mu.Lock()
	defer rl.mu.Unlock()
	if rl.currentConn > 0 {
		rl.currentConn--
	}
}

// Token bucket for per-connection messages (50/sec)
type MessageLimiter struct {
	mu         sync.Mutex
	rate       int
	capacity   int
	tokens     float64
	lastUpdate time.Time
}

func NewMessageLimiter(ratePerSec int) *MessageLimiter {
	return &MessageLimiter{
		rate:       ratePerSec,
		capacity:   ratePerSec,
		tokens:     float64(ratePerSec),
		lastUpdate: time.Now(),
	}
}

func (ml *MessageLimiter) Allow() bool {
	ml.mu.Lock()
	defer ml.mu.Unlock()

	now := time.Now()
	elapsed := now.Sub(ml.lastUpdate).Seconds()
	ml.lastUpdate = now

	ml.tokens += elapsed * float64(ml.rate)
	if ml.tokens > float64(ml.capacity) {
		ml.tokens = float64(ml.capacity)
	}

	if ml.tokens >= 1.0 {
		ml.tokens -= 1.0
		return true
	}
	return false
}
