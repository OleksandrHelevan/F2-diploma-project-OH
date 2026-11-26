package com.bricklayers.userservice.cache;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class CacheStats {

    final AtomicLong hits = new AtomicLong();
    final AtomicLong misses = new AtomicLong();
    final AtomicLong dbLoads = new AtomicLong();
    final AtomicLong coalesced = new AtomicLong();
    final AtomicLong lockAcquired = new AtomicLong();
    final AtomicLong lockWaits = new AtomicLong();
    final AtomicLong lockTimeouts = new AtomicLong();
    final AtomicLong staleServed = new AtomicLong();
    final AtomicLong refreshes = new AtomicLong();
    final AtomicLong negativeHits = new AtomicLong();
    final AtomicLong negativeStored = new AtomicLong();
    final AtomicLong bypass = new AtomicLong();

    public Map<String, Long> snapshot() {
        Map<String, Long> snapshot = new LinkedHashMap<>();
        snapshot.put("hits", hits.get());
        snapshot.put("misses", misses.get());
        snapshot.put("dbLoads", dbLoads.get());
        snapshot.put("coalesced", coalesced.get());
        snapshot.put("lockAcquired", lockAcquired.get());
        snapshot.put("lockWaits", lockWaits.get());
        snapshot.put("lockTimeouts", lockTimeouts.get());
        snapshot.put("staleServed", staleServed.get());
        snapshot.put("refreshes", refreshes.get());
        snapshot.put("negativeHits", negativeHits.get());
        snapshot.put("negativeStored", negativeStored.get());
        snapshot.put("bypass", bypass.get());
        return snapshot;
    }

    public void reset() {
        for (AtomicLong counter : new AtomicLong[]{hits, misses, dbLoads, coalesced, lockAcquired, lockWaits,
                lockTimeouts, staleServed, refreshes, negativeHits, negativeStored, bypass}) {
            counter.set(0);
        }
    }
}
