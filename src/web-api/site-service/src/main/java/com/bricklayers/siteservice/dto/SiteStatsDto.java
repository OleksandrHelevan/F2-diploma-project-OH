package com.bricklayers.siteservice.dto;

import java.util.Map;

public record SiteStatsDto(long total, Map<String, Long> byStatus, Map<Integer, Long> perShard, int shardsQueried) {
}
