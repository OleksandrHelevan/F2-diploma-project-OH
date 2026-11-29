package com.bricklayers.siteservice.scheduling;

import com.bricklayers.siteservice.sharding.ShardRegistry;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Lab 10, task 3: ShedLock keeps its locks in the {@code shedlock} table of the control shard (shard-a),
 * which every site-service replica shares. Lock times use the database clock, so replica clock skew does not matter.
 */
@Configuration
@EnableSchedulerLock(defaultLockAtMostFor = "PT2M")
public class SchedulerLockConfig {

    @Bean
    LockProvider lockProvider(ShardRegistry registry) {
        return new JdbcTemplateLockProvider(JdbcTemplateLockProvider.Configuration.builder()
                .withJdbcTemplate(registry.jdbc(0))
                .usingDbTime()
                .build());
    }
}
