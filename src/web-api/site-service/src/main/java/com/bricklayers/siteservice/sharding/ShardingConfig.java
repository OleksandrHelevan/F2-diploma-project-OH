package com.bricklayers.siteservice.sharding;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import liquibase.integration.spring.SpringLiquibase;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Configuration
@EnableConfigurationProperties(ShardingProperties.class)
public class ShardingConfig {

    private static final String CHANGELOG = "classpath:db/changelog/db.changelog-master.yaml";

    @Bean
    ShardRegistry shardRegistry(ShardingProperties properties) throws Exception {
        List<String> names = new ArrayList<>();
        List<DataSource> sources = new ArrayList<>();
        for (ShardingProperties.Node node : properties.active()) {
            HikariConfig config = new HikariConfig();
            config.setPoolName(node.name());
            config.setJdbcUrl(node.url());
            config.setUsername(node.username());
            config.setPassword(node.password());
            config.setMaximumPoolSize(node.pool());
            config.setConnectionTimeout(3000);
            config.addDataSourceProperty("ApplicationName", "site-service-" + node.name());
            HikariDataSource dataSource = new HikariDataSource(config);
            migrate(dataSource);
            names.add(node.name());
            sources.add(dataSource);
            log.info("Shard {} ready: {}", node.name(), node.url());
        }
        return new ShardRegistry(names, sources);
    }

    @Bean
    ShardRouter shardRouter(ShardingProperties properties, ShardRegistry registry) {
        ShardRouter router = new ShardRouter(properties.key(), properties.mapping(), registry.size());
        log.info("Sharding: key={} mapping={} shards={}", router.key(), router.mapping(), router.shardCount());
        return router;
    }

    @Bean
    @Primary
    DataSource routingDataSource(ShardRegistry registry) {
        AbstractRoutingDataSource routing = new AbstractRoutingDataSource() {
            @Override
            protected Object determineCurrentLookupKey() {
                Integer shard = ShardContext.current();
                return shard == null ? 0 : shard;
            }
        };
        Map<Object, Object> targets = new HashMap<>();
        for (int shard = 0; shard < registry.size(); shard++) {
            targets.put(shard, registry.dataSource(shard));
        }
        routing.setTargetDataSources(targets);
        routing.setDefaultTargetDataSource(registry.dataSource(0));
        routing.afterPropertiesSet();
        return routing;
    }

    private static void migrate(DataSource dataSource) throws Exception {
        SpringLiquibase liquibase = new SpringLiquibase();
        liquibase.setDataSource(dataSource);
        liquibase.setChangeLog(CHANGELOG);
        liquibase.setResourceLoader(new org.springframework.core.io.DefaultResourceLoader());
        liquibase.afterPropertiesSet();
    }
}
