package com.bricklayers.siteservice.client.grpc;

import com.bricklayers.siteservice.client.UserLookup;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration
@ConditionalOnProperty(name = "users.client", havingValue = "grpc")
public class GrpcClientConfig {
    @Bean(destroyMethod = "shutdown")
    ManagedChannel userDirectoryChannel(@Value("${users.grpc.target}") String target) {
        return ManagedChannelBuilder.forTarget(target)
                .usePlaintext()
                .defaultLoadBalancingPolicy("round_robin")
                .build();
    }

    @Bean
    @Qualifier(UserLookup.TRANSPORT)
    UserLookup grpcUserLookup(ManagedChannel userDirectoryChannel,
                              @Value("${users.timeout.read:2s}") Duration deadline) {
        return new GrpcUserLookup(userDirectoryChannel, deadline);
    }
}
