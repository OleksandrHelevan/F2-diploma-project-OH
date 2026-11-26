package com.bricklayers.userservice.grpc;

import com.bricklayers.userservice.service.UserService;
import io.grpc.Server;
import io.grpc.ServerInterceptors;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.protobuf.services.ProtoReflectionService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
@ConditionalOnProperty(name = "app.grpc.enabled", havingValue = "true")
public class GrpcServerLifecycle implements SmartLifecycle {
    private final Server server;
    private volatile boolean running;

    public GrpcServerLifecycle(UserService userService, JwtDecoder jwtDecoder,
                               @Value("${app.grpc.port:9081}") int port,
                               @Value("${app.grpc.reflection:false}") boolean reflection) {
        NettyServerBuilder builder = NettyServerBuilder.forPort(port)
                .addService(ServerInterceptors.intercept(new UserDirectoryGrpcService(userService),
                        new BearerTokenServerInterceptor(jwtDecoder)));
        if (reflection) {
            builder.addService(ProtoReflectionService.newInstance());
        }
        this.server = builder.build();
    }

    @Override
    public void start() {
        try {
            server.start();
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot start the gRPC server", failure);
        }
        running = true;
        log.info("gRPC server listening on port {}", server.getPort());
    }

    @Override
    public void stop() {
        running = false;
        server.shutdown();
        try {
            if (!server.awaitTermination(5, TimeUnit.SECONDS)) {
                server.shutdownNow();
            }
        } catch (InterruptedException interrupted) {
            server.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
