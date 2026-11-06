package main

import (
	"sync"
	"time"
)

type RateLimiter struct {
	mu            sync.Mutex
	maxConcurrent int
	currentConn   int

	newConnRateLimit int
	newConnWindow    time.Duration
	newConnTimestamps []time.Time
}

func NewRateLimiter(maxConcurrent, newConnRateLimit int, window time.Duration) *RateLimiter {
	return &RateLimiter{
		maxConcurrent:    maxConcurrent,
		newConnRateLimit: newConnRateLimit,
		newConnWindow:    window,
	}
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
