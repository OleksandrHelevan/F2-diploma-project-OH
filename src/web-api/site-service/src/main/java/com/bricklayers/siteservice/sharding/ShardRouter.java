package com.bricklayers.siteservice.sharding;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public final class ShardRouter {

    public enum Key { COMPANY, COMPOSITE }

    public enum Mapping { MODULO, CONSISTENT }

    public static final int BUCKETS = 256;
    public static final UUID NO_COMPANY = new UUID(0L, 0L);
    private static final int VIRTUAL_NODES = 128;

    private final Key key;
    private final Mapping mapping;
    private final int shardCount;
    private final int[] bucketToShard;

    public ShardRouter(Key key, Mapping mapping, int shardCount) {
        if (shardCount < 1) {
            throw new IllegalArgumentException("At least one shard is required");
        }
        this.key = key;
        this.mapping = mapping;
        this.shardCount = shardCount;
        this.bucketToShard = buildMap(mapping, shardCount);
    }

    public Key key() {
        return key;
    }

    public Mapping mapping() {
        return mapping;
    }

    public int shardCount() {
        return shardCount;
    }

    public int bucketOfCompany(UUID companyId) {
        return bucketOfHash(hash(bytes(companyId == null ? NO_COMPANY : companyId, null)));
    }

    public UUID newSiteId(UUID companyId) {
        UUID safeCompany = companyId == null ? NO_COMPANY : companyId;
        UUID entropy = new UUID(ThreadLocalRandom.current().nextLong(), ThreadLocalRandom.current().nextLong());
        int bucket = key == Key.COMPANY
                ? bucketOfCompany(safeCompany)
                : bucketOfHash(hash(bytes(safeCompany, entropy)));
        long msb = ((long) bucket << 56) | (entropy.getMostSignificantBits() & 0x00FFFFFFFFFFFFFFL);
        msb = (msb & ~0xF000L) | 0x4000L;
        long lsb = (entropy.getLeastSignificantBits() & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;
        return new UUID(msb, lsb);
    }

    public static int bucketOfSite(UUID siteId) {
        return (int) (siteId.getMostSignificantBits() >>> 56);
    }

    public int shardOfBucket(int bucket) {
        return bucketToShard[bucket];
    }

    public int shardOfSite(UUID siteId) {
        return bucketToShard[bucketOfSite(siteId)];
    }

    public int[] shardsOfCompany(UUID companyId) {
        if (key == Key.COMPANY) {
            return new int[]{bucketToShard[bucketOfCompany(companyId)]};
        }
        return allShards();
    }

    public int[] allShards() {
        int[] all = new int[shardCount];
        Arrays.setAll(all, i -> i);
        return all;
    }

    public double movedFractionTo(ShardRouter other) {
        int moved = 0;
        for (int bucket = 0; bucket < BUCKETS; bucket++) {
            if (bucketToShard[bucket] != other.bucketToShard[bucket]) {
                moved++;
            }
        }
        return moved / (double) BUCKETS;
    }

    public int[] bucketMap() {
        return bucketToShard.clone();
    }

    private static int[] buildMap(Mapping mapping, int shardCount) {
        int[] map = new int[BUCKETS];
        if (mapping == Mapping.MODULO) {
            for (int bucket = 0; bucket < BUCKETS; bucket++) {
                map[bucket] = bucket % shardCount;
            }
            return map;
        }
        TreeMap<Long, Integer> ring = new TreeMap<>();
        for (int shard = 0; shard < shardCount; shard++) {
            for (int node = 0; node < VIRTUAL_NODES; node++) {
                ring.put(hash(("shard-" + shard + "#" + node).getBytes(StandardCharsets.UTF_8)), shard);
            }
        }
        for (int bucket = 0; bucket < BUCKETS; bucket++) {
            long point = hash(("bucket-" + bucket).getBytes(StandardCharsets.UTF_8));
            Map.Entry<Long, Integer> owner = ring.ceilingEntry(point);
            map[bucket] = (owner != null ? owner : ring.firstEntry()).getValue();
        }
        return map;
    }

    private static int bucketOfHash(long hash) {
        return (int) Long.remainderUnsigned(hash, BUCKETS);
    }

    private static byte[] bytes(UUID first, UUID second) {
        byte[] out = new byte[second == null ? 16 : 32];
        long[] parts = second == null
                ? new long[]{first.getMostSignificantBits(), first.getLeastSignificantBits()}
                : new long[]{first.getMostSignificantBits(), first.getLeastSignificantBits(),
                second.getMostSignificantBits(), second.getLeastSignificantBits()};
        for (int p = 0; p < parts.length; p++) {
            for (int i = 0; i < 8; i++) {
                out[p * 8 + i] = (byte) (parts[p] >>> (56 - 8 * i));
            }
        }
        return out;
    }

    static long hash(byte[] data) {
        long hash = 0xcbf29ce484222325L;
        for (byte b : data) {
            hash ^= (b & 0xff);
            hash *= 0x100000001b3L;
        }
        hash ^= hash >>> 33;
        hash *= 0xff51afd7ed558ccdL;
        hash ^= hash >>> 33;
        return hash;
    }
}
