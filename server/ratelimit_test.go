package main

import (
	"fmt"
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

func TestStrangersCannotLockOutAKnownAddress(t *testing.T) {
	limiter := NewRateLimiter(16, maxNewConnsPerMinute, time.Minute)
	limiter.MarkKnown("9.9.9.9")
	limiter.MarkKnown("8.8.8.8")
	allowed := 0
	for i := 0; i < 40; i++ {
		for j := 0; j < 20; j++ {
			if limiter.TryAcquirePreAuth(fmt.Sprintf("1.1.1.%d", i)) {
				allowed++
				limiter.ReleasePreAuth()
			}
		}
	}
	if allowed != maxNewConnsPerMinute {
		t.Fatalf("strangers got %d connections, want %d", allowed, maxNewConnsPerMinute)
	}
	if limiter.TryAcquirePreAuth("7.7.7.7") {
		t.Fatal("the global limit must still stop strangers")
	}
	for i := 0; i < sharedAddressConnLimit; i++ {
		if !limiter.TryAcquirePreAuth("9.9.9.9") {
			t.Fatalf("known address was locked out at connection %d", i+1)
		}
	}
	if limiter.TryAcquirePreAuth("9.9.9.9") {
		t.Fatal("a known address must keep its own limit")
	}
	limiter.knownAddresses["8.8.8.8"] = time.Now().Add(-knownAddressTTL)
	if limiter.TryAcquirePreAuth("8.8.8.8") {
		t.Fatal("an old address must stop being known")
	}
}

func TestKnownAddressSkipsTheConcurrentStrangerLimit(t *testing.T) {
	limiter := NewRateLimiter(16, 1000, time.Minute)
	limiter.MarkKnown("9.9.9.9")
	for i := 0; i < limiter.maxPreAuth; i++ {
		if !limiter.TryAcquirePreAuth(fmt.Sprintf("1.1.1.%d", i)) {
			t.Fatal("limit reached early")
		}
	}
	if limiter.TryAcquirePreAuth("7.7.7.7") {
		t.Fatal("concurrent stranger limit is missing")
	}
	if !limiter.TryAcquirePreAuth("9.9.9.9") {
		t.Fatal("known address was locked out")
	}
}

func TestKnownAddressesAreBoundedAndIPv6IsGrouped(t *testing.T) {
	limiter := NewRateLimiter(16, 1000, time.Minute)
	for i := 0; i < maxKnownAddresses+50; i++ {
		limiter.MarkKnown(fmt.Sprintf("10.0.%d.%d", i/256, i%256))
	}
	if len(limiter.knownAddresses) != maxKnownAddresses {
		t.Fatalf("stored %d addresses", len(limiter.knownAddresses))
	}
	for in, want := range map[string]string{
		"2001:db8:1:2:aaaa::1": "2001:db8:1:2::/64",
		"2001:db8:1:2:bbbb::9": "2001:db8:1:2::/64",
		"2001:db8:1:3::1":      "2001:db8:1:3::/64",
		"::ffff:1.2.3.4":       "1.2.3.4",
		"1.2.3.4":              "1.2.3.4",
		"not an address":       "not an address",
	} {
		if got := addressBucket(in); got != want {
			t.Errorf("addressBucket(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestPhonesOnOneNetworkCanWaitForApprovalTogether(t *testing.T) {
	allowed := func(known bool, addresses ...string) int {
		limiter := NewRateLimiter(16, maxNewConnsPerMinute, time.Minute)
		if known {
			limiter.MarkKnown(addresses[0])
		}
		count := 0
		for i := 0; i < 100; i++ {
			if limiter.TryAcquirePreAuth(addresses[i%len(addresses)]) {
				count++
				limiter.ReleasePreAuth()
			}
		}
		return count
	}
	if n := allowed(false, "2001:db8:1:2::a", "2001:db8:1:2::b"); n != sharedAddressConnLimit {
		t.Errorf("an IPv6 network got %d connections", n)
	}
	if n := allowed(true, "1.2.3.4"); n != sharedAddressConnLimit {
		t.Errorf("a known address got %d connections", n)
	}
	if n := allowed(false, "1.2.3.4"); n != addressConnLimit {
		t.Errorf("an unknown address got %d connections", n)
	}
}
