package com.bricklayers.siteservice.sharding;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;
import java.util.function.Supplier;

@Component
public class ShardExecutor {

    private final ShardRegistry registry;
    private final ExecutorService fanOut = Executors.newVirtualThreadPerTaskExecutor();

    public ShardExecutor(ShardRegistry registry) {
        this.registry = registry;
    }

    public <T> T write(int shard, Supplier<T> action) {
        return run(shard, true, action);
    }

    public <T> T read(int shard, Supplier<T> action) {
        return run(shard, false, action);
    }

    public <T> List<T> scatterGather(int[] shards, IntFunction<T> query) {
        List<Future<T>> futures = new ArrayList<>();
        for (int shard : shards) {
            futures.add(fanOut.submit(() -> read(shard, () -> query.apply(shard))));
        }
        List<T> results = new ArrayList<>();
        for (Future<T> future : futures) {
            try {
                results.add(future.get());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for shards", interrupted);
            } catch (ExecutionException failure) {
                throw new IllegalStateException("A shard failed: " + failure.getCause(), failure.getCause());
            }
        }
        return results;
    }

    private <T> T run(int shard, boolean write, Supplier<T> action) {
        Integer previous = ShardContext.current();
        ShardContext.set(shard);
        registry.count(shard, write);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                ShardContext.clear();
            } else {
                ShardContext.set(previous);
            }
        }
    }
}
