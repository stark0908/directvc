package main

import (
	"net/netip"
	"strings"
	"sync"
	"time"
)

const (
	maxNewConnsPerMinute = 300

	// Per address and minute. A phone waiting for approval tries again every 4
	// seconds, so several phones behind one shared address need the higher limit.
	addressConnLimit       = 15
	sharedAddressConnLimit = 60 // IPv6 networks and known addresses

	knownAddressTTL   = 24 * time.Hour
	maxKnownAddresses = 256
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

	// Addresses where an approved phone logged in recently. Strangers using up
	// the global limits cannot keep these out; the per-IP limit still applies.
	knownAddresses map[string]time.Time
}

func NewRateLimiter(maxConcurrent, newConnRateLimit int, window time.Duration) *RateLimiter {
	return &RateLimiter{
		maxConcurrent:    maxConcurrent,
		maxPreAuth:       64,
		newConnRateLimit: newConnRateLimit,
		newConnWindow:    window,
		perIPRateLimit:   addressConnLimit,
		perIPTimestamps:  make(map[string][]time.Time),
		knownAddresses:   make(map[string]time.Time),
	}
}

// addressBucket groups an IPv6 /64, because one household or server owns all of it.
func addressBucket(ip string) string {
	addr, err := netip.ParseAddr(ip)
	if err != nil {
		return ip
	}
	addr = addr.Unmap().WithZone("")
	if addr.Is4() {
		return addr.String()
	}
	prefix, _ := addr.Prefix(64)
	return prefix.String()
}

// MarkKnown records that an approved phone logged in from this address.
func (rl *RateLimiter) MarkKnown(ip string) {
	if ip == "" {
		return
	}
	rl.mu.Lock()
	defer rl.mu.Unlock()

	now := time.Now()
	ip = addressBucket(ip)
	if _, exists := rl.knownAddresses[ip]; !exists && len(rl.knownAddresses) >= maxKnownAddresses {
		oldest := ""
		for key, seen := range rl.knownAddresses {
			if oldest == "" || seen.Before(rl.knownAddresses[oldest]) {
				oldest = key
			}
		}
		delete(rl.knownAddresses, oldest)
	}
	rl.knownAddresses[ip] = now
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
	var known bool
	if len(clientIP) > 0 && clientIP[0] != "" {
		ip = addressBucket(clientIP[0])
		var seen time.Time
		seen, known = rl.knownAddresses[ip]
		if known && now.Sub(seen) >= knownAddressTTL {
			delete(rl.knownAddresses, ip)
			known = false
		}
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
		limit := rl.perIPRateLimit
		if known || strings.HasSuffix(ip, "/64") {
			limit = max(limit, sharedAddressConnLimit)
		}
		if rl.perIPRateLimit > 0 && len(ipValid) >= limit {
			return false
		}
	}

	if !known {
		// Check new connections per minute
		if len(rl.newConnTimestamps) >= rl.newConnRateLimit {
			return false
		}

		// Check unauthenticated concurrent connections
		if rl.maxPreAuth > 0 && rl.currentPreAuth >= rl.maxPreAuth {
			return false
		}
		rl.newConnTimestamps = append(rl.newConnTimestamps, now)
	}

	rl.currentPreAuth++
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

// PromoteToAuthenticated takes one of the connection slots. A phone replacing its
// own connection takes over that slot, so the count may exceed the limit briefly
// while the old connection closes.
func (rl *RateLimiter) PromoteToAuthenticated(replacing bool) bool {
	rl.mu.Lock()
	defer rl.mu.Unlock()

	if !replacing && rl.currentConn >= rl.maxConcurrent {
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
