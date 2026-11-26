package com.bricklayers.siteservice.service;

import com.bricklayers.common.events.SiteEvent;
import com.bricklayers.common.events.SiteEventType;
import com.bricklayers.siteservice.client.RemoteUser;
import com.bricklayers.siteservice.client.UserLookup;
import com.bricklayers.siteservice.domain.ConstructionSite;
import com.bricklayers.siteservice.domain.SiteRepository;
import com.bricklayers.siteservice.domain.SiteStatus;
import com.bricklayers.siteservice.dto.CreateSiteRequest;
import com.bricklayers.siteservice.dto.SiteStatsDto;
import com.bricklayers.siteservice.events.SiteEventRecorder;
import com.bricklayers.siteservice.sharding.ShardExecutor;
import com.bricklayers.siteservice.sharding.ShardRouter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

@Slf4j
@Service
public class SiteService {

    static final String FOREMAN_ROLE = "FOREMAN";

    private final SiteRepository sites;
    private final SiteEventRecorder events;
    private final UserLookup users;
    private final TransactionTemplate transaction;
    private final ShardRouter router;
    private final ShardExecutor shards;

    public SiteService(SiteRepository sites, SiteEventRecorder events, UserLookup users,
                       PlatformTransactionManager transactionManager, ShardRouter router, ShardExecutor shards) {
        this.sites = sites;
        this.events = events;
        this.users = users;
        this.transaction = new TransactionTemplate(transactionManager);
        this.router = router;
        this.shards = shards;
        log.info("user-service is called through {}", users.getClass().getSimpleName());
    }

    public ConstructionSite register(CreateSiteRequest request, String accessToken) {
        RemoteUser foreman = resolveForeman(request.foremanId(), accessToken);
        UUID id = router.newSiteId(foreman.companyId());
        int shard = router.shardOfSite(id);
        return shards.write(shard, () -> transaction.execute(status -> {
            ConstructionSite site = sites.save(ConstructionSite.builder()
                    .id(id)
                    .bucket(ShardRouter.bucketOfSite(id))
                    .name(request.name().trim())
                    .address(request.address().trim())
                    .status(SiteStatus.PLANNED)
                    .companyId(foreman.companyId())
                    .foremanId(foreman.id())
                    .foremanName(foreman.displayName())
                    .foremanEmail(foreman.email())
                    .build());
            events.record(event(SiteEventType.SITE_REGISTERED, site, null, null));
            return site;
        }));
    }

    public ConstructionSite changeStatus(UUID siteId, SiteStatus target) {
        return shards.write(router.shardOfSite(siteId), () -> transaction.execute(status -> {
            ConstructionSite site = load(siteId);
            SiteStatus previous = site.getStatus();
            if (!previous.canMoveTo(target)) {
                throw new InvalidStatusTransitionException(previous, target);
            }
            site.setStatus(target);
            sites.save(site);
            events.record(event(SiteEventType.SITE_STATUS_CHANGED, site, previous, null));
            return site;
        }));
    }

    public ConstructionSite reassignForeman(UUID siteId, UUID newForemanId, String accessToken) {
        RemoteUser foreman = resolveForeman(newForemanId, accessToken);
        return shards.write(router.shardOfSite(siteId), () -> transaction.execute(status -> {
            ConstructionSite site = load(siteId);
            if (site.getStatus() == SiteStatus.COMPLETED) {
                throw new InvalidStatusTransitionException(SiteStatus.COMPLETED, SiteStatus.COMPLETED);
            }
            String previousForeman = site.getForemanName();
            site.setForemanId(foreman.id());
            site.setForemanName(foreman.displayName());
            site.setForemanEmail(foreman.email());
            sites.save(site);
            events.record(event(SiteEventType.FOREMAN_REASSIGNED, site, null, previousForeman));
            return site;
        }));
    }

    public ConstructionSite get(UUID siteId) {
        return shards.read(router.shardOfSite(siteId), () -> load(siteId));
    }

    public List<ConstructionSite> list(UUID companyId, int limit) {
        int[] targets = companyId == null ? router.allShards() : router.shardsOfCompany(companyId);
        List<List<ConstructionSite>> perShard = shards.scatterGather(targets, shard ->
                companyId == null
                        ? sites.findAllByOrderByCreatedAtDesc(PageRequest.of(0, limit))
                        : sites.findByCompanyIdOrderByCreatedAtDesc(companyId, PageRequest.of(0, limit)));
        return perShard.stream().flatMap(List::stream)
                .sorted(Comparator.comparing(ConstructionSite::getCreatedAt).reversed())
                .limit(limit)
                .toList();
    }

    public SiteStatsDto stats() {
        int[] all = router.allShards();
        List<List<Object[]>> perShard = shards.scatterGather(all, shard -> sites.countByStatus());
        Map<String, Long> byStatus = new TreeMap<>();
        Map<Integer, Long> perShardTotals = new TreeMap<>();
        long total = 0;
        for (int i = 0; i < perShard.size(); i++) {
            long shardTotal = 0;
            for (Object[] row : perShard.get(i)) {
                long count = ((Number) row[1]).longValue();
                byStatus.merge(String.valueOf(row[0]), count, Long::sum);
                shardTotal += count;
            }
            perShardTotals.put(all[i], shardTotal);
            total += shardTotal;
        }
        return new SiteStatsDto(total, byStatus, perShardTotals, all.length);
    }

    private ConstructionSite load(UUID siteId) {
        return sites.findById(siteId).orElseThrow(() -> new SiteNotFoundException(siteId));
    }

    private RemoteUser resolveForeman(UUID userId, String accessToken) {
        RemoteUser user = users.find(userId, accessToken);
        if (!user.active()) {
            throw new ForemanRejectedException("User " + userId + " is not active");
        }
        if (!FOREMAN_ROLE.equals(user.role())) {
            throw new ForemanRejectedException("User " + userId + " has role " + user.role() + ", not " + FOREMAN_ROLE);
        }
        return user;
    }

    private static SiteEvent event(SiteEventType type, ConstructionSite site, SiteStatus previousStatus,
                                   String previousForemanName) {
        return new SiteEvent(UUID.randomUUID(), type, Instant.now(), site.getId(), site.getName(), site.getAddress(),
                site.getStatus().name(), previousStatus == null ? null : previousStatus.name(),
                site.getForemanName(), site.getForemanEmail(), previousForemanName);
    }
}
