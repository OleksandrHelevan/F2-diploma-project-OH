package com.bricklayers.siteservice.sharding;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ShardRouterTest {

    private static final UUID COMPANY = UUID.nameUUIDFromBytes("tenant-1".getBytes());

    @Test
    void siteIdCarriesTheBucketAndIsValidUuidV4() {
        ShardRouter router = new ShardRouter(ShardRouter.Key.COMPANY, ShardRouter.Mapping.CONSISTENT, 2);
        for (int i = 0; i < 200; i++) {
            UUID id = router.newSiteId(UUID.randomUUID());
            assertThat(id.version()).isEqualTo(4);
            assertThat(id.variant()).isEqualTo(2);
            assertThat(ShardRouter.bucketOfSite(id)).isBetween(0, ShardRouter.BUCKETS - 1);
        }
    }

    @Test
    void companyKeyKeepsATenantOnOneShardAndRoutingIsDeterministic() {
        ShardRouter router = new ShardRouter(ShardRouter.Key.COMPANY, ShardRouter.Mapping.CONSISTENT, 2);
        Set<Integer> shards = new HashSet<>();
        for (int i = 0; i < 500; i++) {
            UUID id = router.newSiteId(COMPANY);
            shards.add(router.shardOfSite(id));
            assertThat(router.shardOfSite(id)).isEqualTo(router.shardsOfCompany(COMPANY)[0]);
        }
        assertThat(shards).hasSize(1);
        assertThat(new ShardRouter(ShardRouter.Key.COMPANY, ShardRouter.Mapping.CONSISTENT, 2).shardsOfCompany(COMPANY))
                .isEqualTo(router.shardsOfCompany(COMPANY));
    }

    @Test
    void compositeKeySpreadsOneHotTenantOverAllShards() {
        ShardRouter router = new ShardRouter(ShardRouter.Key.COMPOSITE, ShardRouter.Mapping.CONSISTENT, 2);
        int[] perShard = new int[2];
        for (int i = 0; i < 10_000; i++) {
            perShard[router.shardOfSite(router.newSiteId(COMPANY))]++;
        }
        assertThat(perShard[0]).isBetween(3500, 6500);
        assertThat(perShard[1]).isBetween(3500, 6500);
        assertThat(router.shardsOfCompany(COMPANY)).containsExactly(0, 1);
    }

    @Test
    void naiveModuloMovesTwoThirdsOfTheDataWhenGoingFromTwoToThreeShards() {
        ShardRouter two = new ShardRouter(ShardRouter.Key.COMPANY, ShardRouter.Mapping.MODULO, 2);
        ShardRouter three = new ShardRouter(ShardRouter.Key.COMPANY, ShardRouter.Mapping.MODULO, 3);
        ShardRouter four = new ShardRouter(ShardRouter.Key.COMPANY, ShardRouter.Mapping.MODULO, 4);

        assertThat(two.movedFractionTo(three)).isBetween(0.60, 0.72);
        assertThat(three.movedFractionTo(four)).isBetween(0.70, 0.80);
    }

    @Test
    void consistentHashingMovesRoughlyOneOverNAndOnlyToTheNewShard() {
        ShardRouter two = new ShardRouter(ShardRouter.Key.COMPANY, ShardRouter.Mapping.CONSISTENT, 2);
        ShardRouter three = new ShardRouter(ShardRouter.Key.COMPANY, ShardRouter.Mapping.CONSISTENT, 3);
        ShardRouter four = new ShardRouter(ShardRouter.Key.COMPANY, ShardRouter.Mapping.CONSISTENT, 4);

        assertThat(two.movedFractionTo(three)).isBetween(0.20, 0.45);
        assertThat(three.movedFractionTo(four)).isBetween(0.12, 0.35);
        for (int bucket = 0; bucket < ShardRouter.BUCKETS; bucket++) {
            if (two.shardOfBucket(bucket) != three.shardOfBucket(bucket)) {
                assertThat(three.shardOfBucket(bucket)).isEqualTo(2);
            }
        }
    }

    @Test
    void bothMappingsBalanceBucketsAcrossShards() {
        for (ShardRouter.Mapping mapping : ShardRouter.Mapping.values()) {
            ShardRouter router = new ShardRouter(ShardRouter.Key.COMPANY, mapping, 2);
            int onFirst = 0;
            for (int bucket = 0; bucket < ShardRouter.BUCKETS; bucket++) {
                if (router.shardOfBucket(bucket) == 0) {
                    onFirst++;
                }
            }
            assertThat(onFirst).as(mapping.name()).isBetween(80, 176);
        }
    }

    @Test
    void singleShardRoutesEverythingToShardZero() {
        ShardRouter router = new ShardRouter(ShardRouter.Key.COMPOSITE, ShardRouter.Mapping.CONSISTENT, 1);
        for (int i = 0; i < 100; i++) {
            assertThat(router.shardOfSite(router.newSiteId(UUID.randomUUID()))).isZero();
        }
    }
}
