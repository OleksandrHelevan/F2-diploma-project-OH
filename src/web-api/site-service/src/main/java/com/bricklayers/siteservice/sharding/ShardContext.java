package com.bricklayers.siteservice.sharding;

public final class ShardContext {

    private static final ThreadLocal<Integer> CURRENT = new ThreadLocal<>();

    private ShardContext() {
    }

    public static Integer current() {
        return CURRENT.get();
    }

    static void set(int shard) {
        CURRENT.set(shard);
    }

    static void clear() {
        CURRENT.remove();
    }
}
