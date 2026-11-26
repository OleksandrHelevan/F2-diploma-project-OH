package com.bricklayers.siteservice.sharding;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties("app.sharding")
public record ShardingProperties(
        ShardRouter.Key key,
        ShardRouter.Mapping mapping,
        int activeShards,
        List<Node> shards
) {

    public ShardingProperties {
        key = key == null ? ShardRouter.Key.COMPANY : key;
        mapping = mapping == null ? ShardRouter.Mapping.CONSISTENT : mapping;
        activeShards = activeShards <= 0 ? 1 : activeShards;
        shards = shards == null ? List.of() : shards;
    }

    public record Node(String name, String url, String username, String password, Integer poolSize) {
        public int pool() {
            return poolSize == null ? 10 : poolSize;
        }
    }

    public List<Node> active() {
        if (activeShards > shards.size()) {
            throw new IllegalStateException("app.sharding.active-shards=" + activeShards
                    + " but only " + shards.size() + " shards are configured");
        }
        return shards.subList(0, activeShards);
    }
}
