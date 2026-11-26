package com.bricklayers.userservice.grpc;

import com.bricklayers.grpc.users.GetUserReply;
import com.bricklayers.grpc.users.GetUserRequest;
import com.bricklayers.grpc.users.UserDirectoryGrpc;
import com.bricklayers.userservice.dto.UserDto;
import com.bricklayers.userservice.entity.Role;
import com.bricklayers.userservice.exception.UserNotFoundException;
import com.bricklayers.userservice.service.UserService;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.MetadataUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UserDirectoryGrpcServiceTest {
    private static final Metadata.Key<String> AUTHORIZATION =
            Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);

    private final UserService userService = mock(UserService.class);
    private final JwtDecoder decoder = mock(JwtDecoder.class);
    private final UUID callerId = UUID.randomUUID();
    private final UUID targetId = UUID.randomUUID();
    private Server server;
    private ManagedChannel channel;

    @BeforeEach
    void start() throws Exception {
        Jwt jwt = new Jwt("good", Instant.now(), Instant.now().plusSeconds(60), Map.of("alg", "none"),
                Map.of("sub", "kc-caller"));
        when(decoder.decode("good")).thenReturn(jwt);
        when(decoder.decode("bad")).thenThrow(new BadJwtException("expired"));
        when(userService.getByKeycloakId("kc-caller")).thenReturn(dto(callerId, "caller"));
        when(userService.getColleague(any(), any())).thenThrow(new UserNotFoundException("user.not.found", "x"));
        doReturn(dto(targetId, "ivan")).when(userService).getColleague(callerId, targetId);

        String name = InProcessServerBuilder.generateName();
        server = InProcessServerBuilder.forName(name).directExecutor()
                .addService(ServerInterceptors.intercept(new UserDirectoryGrpcService(userService),
                        new BearerTokenServerInterceptor(decoder)))
                .build().start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();
    }

    @AfterEach
    void stop() {
        channel.shutdownNow();
        server.shutdownNow();
    }

    @Test
    void returnsTheColleagueForAValidToken() {
        GetUserReply reply = stub("Bearer good").getUser(request(targetId.toString()));

        assertThat(reply.getId()).isEqualTo(targetId.toString());
        assertThat(reply.getUsername()).isEqualTo("ivan");
        assertThat(reply.getEmail()).isEqualTo("ivan@example.com");
        assertThat(reply.getRole()).isEqualTo("FOREMAN");
        assertThat(reply.getActive()).isTrue();
        assertThat(reply.getCompanyId()).isNotEmpty();
    }

    @Test
    void rejectsMissingMalformedAndInvalidTokens() {
        assertThat(codeOf(() -> stub(null).getUser(request(targetId.toString())))).isEqualTo(Status.Code.UNAUTHENTICATED);
        assertThat(codeOf(() -> stub("Basic abc").getUser(request(targetId.toString())))).isEqualTo(Status.Code.UNAUTHENTICATED);
        assertThat(codeOf(() -> stub("Bearer bad").getUser(request(targetId.toString())))).isEqualTo(Status.Code.UNAUTHENTICATED);
    }

    @Test
    void unknownUserIsNotFound() {
        assertThat(codeOf(() -> stub("Bearer good").getUser(request(UUID.randomUUID().toString()))))
                .isEqualTo(Status.Code.NOT_FOUND);
    }

    @Test
    void malformedIdIsInvalidArgument() {
        assertThat(codeOf(() -> stub("Bearer good").getUser(request("not-a-uuid"))))
                .isEqualTo(Status.Code.INVALID_ARGUMENT);
    }

    @Test
    void unexpectedFailureIsInternalWithoutLeakingDetails() {
        when(userService.getColleague(callerId, targetId)).thenThrow(new IllegalStateException("db password is hunter2"));

        assertThatThrownBy(() -> stub("Bearer good").getUser(request(targetId.toString())))
                .isInstanceOfSatisfying(StatusRuntimeException.class, failure -> {
                    assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.INTERNAL);
                    assertThat(failure.getStatus().getDescription()).doesNotContain("hunter2");
                });
    }

    private UserDirectoryGrpc.UserDirectoryBlockingStub stub(String authorization) {
        UserDirectoryGrpc.UserDirectoryBlockingStub stub = UserDirectoryGrpc.newBlockingStub(channel);
        if (authorization == null) {
            return stub;
        }
        Metadata headers = new Metadata();
        headers.put(AUTHORIZATION, authorization);
        return stub.withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
    }

    private static GetUserRequest request(String id) {
        return GetUserRequest.newBuilder().setUserId(id).build();
    }

    private static Status.Code codeOf(Runnable call) {
        try {
            call.run();
            return Status.Code.OK;
        } catch (StatusRuntimeException failure) {
            return failure.getStatus().getCode();
        }
    }

    private static UserDto dto(UUID id, String username) {
        return new UserDto(id, username, username + "@example.com", "Ivan", "Petrenko", Role.FOREMAN,
                UUID.randomUUID(), true, null, null);
    }
}
