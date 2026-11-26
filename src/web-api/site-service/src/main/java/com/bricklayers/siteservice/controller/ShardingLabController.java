package com.bricklayers.siteservice.controller;

import com.bricklayers.siteservice.sharding.ShardRegistry;
import com.bricklayers.siteservice.sharding.ShardRouter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/lab")
@ConditionalOnProperty(name = "app.lab.endpoints", havingValue = "true")
@PreAuthorize("hasRole('SUPERADMIN')")
@SecurityRequirement(name = "keycloak", scopes = {"openid", "profile", "email"})
public class ShardingLabController {

    public record GenerateRequest(int count, Integer companies, Double hotCompanyShare, Long seed) {
    }

    private static final String INSERT = """
            INSERT INTO construction_site (id, name, address, status, company_id, bucket, foreman_id, foreman_name,
                                           foreman_email, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, 'Gen Foreman', 'gen@load.test', ?, ?)
            """;
    private static final String[] STATUSES = {"PLANNED", "IN_PROGRESS", "IN_PROGRESS", "SUSPENDED", "COMPLETED"};

    private final ShardRegistry registry;
    private final ShardRouter router;

    public ShardingLabController(ShardRegistry registry, ShardRouter router) {
        this.registry = registry;
        this.router = router;
    }

    public static UUID tenant(int index) {
        return UUID.nameUUIDFromBytes(("tenant-" + index).getBytes());
    }

    @PostMapping("/sites/generate")
    public Map<String, Object> generate(@RequestBody GenerateRequest request) {
        int companies = request.companies() == null ? 50 : Math.max(request.companies(), 1);
        double hot = request.hotCompanyShare() == null ? 0 : Math.min(Math.max(request.hotCompanyShare(), 0), 1);
        Random random = new Random(request.seed() == null ? 42 : request.seed());
        List<List<Object[]>> perShard = new ArrayList<>();
        for (int i = 0; i < registry.size(); i++) {
            perShard.add(new ArrayList<>());
        }
        Instant started = Instant.now();
        for (int n = 0; n < request.count(); n++) {
            int tenantIndex = random.nextDouble() < hot || companies == 1 ? 0 : 1 + random.nextInt(companies - 1);
            UUID company = tenant(tenantIndex);
            UUID id = router.newSiteId(company);
            Timestamp created = Timestamp.from(Instant.now().minusSeconds(random.nextInt(86_400 * 90)));
            perShard.get(router.shardOfSite(id)).add(new Object[]{id, "Site " + n, "Address " + n,
                    STATUSES[random.nextInt(STATUSES.length)], company, ShardRouter.bucketOfSite(id), UUID.randomUUID(),
                    created, created});
        }
        for (int shard = 0; shard < registry.size(); shard++) {
            registry.jdbc(shard).batchUpdate(INSERT, perShard.get(shard), 1000, (ps, row) -> {
                for (int i = 0; i < row.length; i++) {
                    ps.setObject(i + 1, row[i]);
                }
            });
        }
        for (int shard = 0; shard < registry.size(); shard++) {
            registry.jdbc(shard).execute("ANALYZE construction_site");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("generated", request.count());
        result.put("elapsedMs", Duration.between(started, Instant.now()).toMillis());
        result.put("hotCompanyShare", hot);
        result.put("distribution", distribution());
        return result;
    }

    @GetMapping("/sharding")
    public Map<String, Object> sharding() {
        return distribution();
    }

    @PostMapping("/sharding/reset-counters")
    public Map<String, String> resetCounters() {
        registry.resetCounters();
        return Map.of("status", "reset");
    }

    @DeleteMapping("/sites")
    public Map<String, String> clear() {
        for (int shard = 0; shard < registry.size(); shard++) {
            registry.jdbc(shard).update("DELETE FROM construction_site");
            registry.jdbc(shard).update("DELETE FROM outbox_event");
        }
        registry.resetCounters();
        return Map.of("status", "cleared");
    }

    @GetMapping("/sharding/reshard-plan")
    public Map<String, Object> reshardPlan(@RequestParam int toShards) {
        long[] perBucket = new long[ShardRouter.BUCKETS];
        for (int shard = 0; shard < registry.size(); shard++) {
            registry.jdbc(shard).query("SELECT bucket, count(*) FROM construction_site GROUP BY bucket",
                    rs -> {
                        perBucket[rs.getInt(1)] += rs.getLong(2);
                    });
        }
        long total = 0;
        for (long count : perBucket) {
            total += count;
        }
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("fromShards", registry.size());
        plan.put("toShards", toShards);
        plan.put("totalRows", total);
        for (ShardRouter.Mapping mapping : ShardRouter.Mapping.values()) {
            ShardRouter before = new ShardRouter(router.key(), mapping, registry.size());
            ShardRouter after = new ShardRouter(router.key(), mapping, toShards);
            long movedRows = 0;
            int movedBuckets = 0;
            for (int bucket = 0; bucket < ShardRouter.BUCKETS; bucket++) {
                if (before.shardOfBucket(bucket) != after.shardOfBucket(bucket)) {
                    movedBuckets++;
                    movedRows += perBucket[bucket];
                }
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("movedBucketsPct", round(100.0 * movedBuckets / ShardRouter.BUCKETS));
            entry.put("movedRows", movedRows);
            entry.put("movedRowsPct", total == 0 ? 0 : round(100.0 * movedRows / total));
            plan.put(mapping.name().toLowerCase(), entry);
        }
        return plan;
    }

    private Map<String, Object> distribution() {
        long totalRows = 0;
        long totalWrites = 0;
        long[] rows = new long[registry.size()];
        for (int shard = 0; shard < registry.size(); shard++) {
            Long count = registry.jdbc(shard).queryForObject("SELECT count(*) FROM construction_site", Long.class);
            rows[shard] = count == null ? 0 : count;
            totalRows += rows[shard];
            totalWrites += registry.writes(shard);
        }
        List<Map<String, Object>> shards = new ArrayList<>();
        for (int shard = 0; shard < registry.size(); shard++) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("shard", registry.name(shard));
            entry.put("rows", rows[shard]);
            entry.put("rowsPct", totalRows == 0 ? 0 : round(100.0 * rows[shard] / totalRows));
            entry.put("writes", registry.writes(shard));
            entry.put("writesPct", totalWrites == 0 ? 0 : round(100.0 * registry.writes(shard) / totalWrites));
            entry.put("reads", registry.reads(shard));
            shards.add(entry);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("key", router.key());
        result.put("mapping", router.mapping());
        result.put("shardCount", router.shardCount());
        result.put("totalRows", totalRows);
        result.put("shards", shards);
        return result;
    }

    private static double round(double value) {
        return Math.round(value * 100) / 100.0;
    }
}
