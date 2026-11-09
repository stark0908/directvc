package main

import (
	"testing"
	"time"
)

func TestRateLimiterPrunesExpiredIPsOnRejectedRequest(t *testing.T) {
	limiter := NewRateLimiter(10, 1, time.Minute)
	now := time.Now()
	limiter.perIPTimestamps["stale"] = []time.Time{now.Add(-2 * time.Minute)}
	limiter.perIPTimestamps["active"] = []time.Time{now}
	limiter.newConnTimestamps = []time.Time{now}
	if limiter.TryAcquirePreAuth("new") {
		t.Fatal("expected global limit to reject request")
	}
	if _, ok := limiter.perIPTimestamps["stale"]; ok {
		t.Fatal("expired IP was not pruned")
	}
	if _, ok := limiter.perIPTimestamps["active"]; !ok {
		t.Fatal("active IP was pruned")
	}
	if _, ok := limiter.perIPTimestamps["new"]; ok {
		t.Fatal("rejected request left an empty IP entry")
	}
}
