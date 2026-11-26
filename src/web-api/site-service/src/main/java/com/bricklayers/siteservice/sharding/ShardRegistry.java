package com.bricklayers.siteservice.sharding;

import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

public class ShardRegistry {

    private final List<String> names;
    private final List<DataSource> dataSources;
    private final List<JdbcTemplate> templates;
    private final AtomicLong[] writes;
    private final AtomicLong[] reads;

    public ShardRegistry(List<String> names, List<DataSource> dataSources) {
        this.names = List.copyOf(names);
        this.dataSources = List.copyOf(dataSources);
        this.templates = dataSources.stream().map(JdbcTemplate::new).toList();
        this.writes = new AtomicLong[names.size()];
        this.reads = new AtomicLong[names.size()];
        for (int i = 0; i < names.size(); i++) {
            writes[i] = new AtomicLong();
            reads[i] = new AtomicLong();
        }
    }

    public int size() {
        return names.size();
    }

    public String name(int shard) {
        return names.get(shard);
    }

    public DataSource dataSource(int shard) {
        return dataSources.get(shard);
    }

    public JdbcTemplate jdbc(int shard) {
        return templates.get(shard);
    }

    public void count(int shard, boolean write) {
        (write ? writes : reads)[shard].incrementAndGet();
    }

    public long writes(int shard) {
        return writes[shard].get();
    }

    public long reads(int shard) {
        return reads[shard].get();
    }

    public void resetCounters() {
        for (int i = 0; i < names.size(); i++) {
            writes[i].set(0);
            reads[i].set(0);
        }
    }
}
