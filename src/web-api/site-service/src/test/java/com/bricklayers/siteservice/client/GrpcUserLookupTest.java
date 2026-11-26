package com.bricklayers.siteservice.client;

import com.bricklayers.grpc.users.GetUserReply;
import com.bricklayers.grpc.users.GetUserRequest;
import com.bricklayers.grpc.users.UserDirectoryGrpc;
import com.bricklayers.siteservice.client.grpc.GrpcUserLookup;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GrpcUserLookupTest {
    private final UUID id = UUID.randomUUID();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private volatile Behaviour behaviour = Behaviour.OK;
    private Server server;
    private ManagedChannel channel;
    private GrpcUserLookup lookup;

    enum Behaviour { OK, NOT_FOUND, UNAVAILABLE, SLOW, NO_COMPANY }

    @BeforeEach
    void start() throws Exception {
        UserDirectoryGrpc.UserDirectoryImplBase service = new UserDirectoryGrpc.UserDirectoryImplBase() {
            @Override
            public void getUser(GetUserRequest request, StreamObserver<GetUserReply> out) {
                switch (behaviour) {
                    case NOT_FOUND -> out.onError(Status.NOT_FOUND.asRuntimeException());
                    case UNAVAILABLE -> out.onError(Status.UNAVAILABLE.asRuntimeException());
                    case SLOW -> {  }
                    default -> {
                        GetUserReply.Builder reply = GetUserReply.newBuilder().setId(request.getUserId())
                                .setUsername("ivan").setEmail("ivan@example.com").setFirstName("Ivan")
                                .setRole("FOREMAN").setActive(true);
                        if (behaviour == Behaviour.OK) {
                            reply.setLastName("Petrenko").setCompanyId(UUID.nameUUIDFromBytes("c".getBytes()).toString());
                        }
                        out.onNext(reply.build());
                        out.onCompleted();
                    }
                }
            }
        };
        ServerInterceptor capture = new ServerInterceptor() {
            @Override
            public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers,
                                                                        ServerCallHandler<ReqT, RespT> next) {
                authorization.set(headers.get(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)));
                return next.startCall(call, headers);
            }
        };
        String name = InProcessServerBuilder.generateName();
        server = InProcessServerBuilder.forName(name).directExecutor()
                .addService(ServerInterceptors.intercept(service, capture)).build().start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();
        lookup = new GrpcUserLookup(channel, Duration.ofMillis(300));
    }

    @AfterEach
    void stop() {
        channel.shutdownNow();
        server.shutdownNow();
    }

    @Test
    void mapsTheReplyAndSendsTheBearerTokenAsMetadata() {
        RemoteUser user = lookup.find(id, "abc.def");

        assertThat(user.id()).isEqualTo(id);
        assertThat(user.email()).isEqualTo("ivan@example.com");
        assertThat(user.displayName()).isEqualTo("Ivan Petrenko");
        assertThat(user.role()).isEqualTo("FOREMAN");
        assertThat(user.active()).isTrue();
        assertThat(user.companyId()).isNotNull();
        assertThat(authorization.get()).isEqualTo("Bearer abc.def");
    }

    @Test
    void absentStringFieldsBecomeNull() {
        behaviour = Behaviour.NO_COMPANY;

        RemoteUser user = lookup.find(id, "t");

        assertThat(user.lastName()).isNull();
        assertThat(user.companyId()).isNull();
        assertThat(user.displayName()).isEqualTo("Ivan");
    }

    @Test
    void notFoundStatusBecomesUserNotFound() {
        behaviour = Behaviour.NOT_FOUND;

        assertThatThrownBy(() -> lookup.find(id, "t")).isInstanceOf(UserNotFoundException.class);
    }

    @Test
    void otherStatusesBecomeUnavailable() {
        behaviour = Behaviour.UNAVAILABLE;

        assertThatThrownBy(() -> lookup.find(id, "t")).isInstanceOf(UserDirectoryUnavailableException.class)
                .hasMessageContaining("gRPC");
    }

    @Test
    void aSlowServerHitsTheDeadlineInsteadOfBlockingTheCaller() {
        behaviour = Behaviour.SLOW;
        long started = System.nanoTime();

        assertThatThrownBy(() -> lookup.find(id, "t")).isInstanceOf(UserDirectoryUnavailableException.class)
                .hasMessageContaining("DEADLINE_EXCEEDED");

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
    }
}
