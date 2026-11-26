package com.bricklayers.userservice.grpc;

import com.bricklayers.grpc.users.GetUserReply;
import com.bricklayers.grpc.users.GetUserRequest;
import com.bricklayers.grpc.users.UserDirectoryGrpc;
import com.bricklayers.userservice.dto.UserDto;
import com.bricklayers.userservice.exception.UserNotFoundException;
import com.bricklayers.userservice.service.UserService;
import io.grpc.Status;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

@Slf4j
@RequiredArgsConstructor
public class UserDirectoryGrpcService extends UserDirectoryGrpc.UserDirectoryImplBase {
    private final UserService userService;

    @Override
    public void getUser(GetUserRequest request, StreamObserver<GetUserReply> out) {
        Jwt jwt = BearerTokenServerInterceptor.JWT.get();
        if (jwt == null) {
            out.onError(Status.UNAUTHENTICATED.withDescription("No authenticated caller").asRuntimeException());
            return;
        }
        UUID target;
        try {
            target = UUID.fromString(request.getUserId());
        } catch (IllegalArgumentException malformed) {
            out.onError(Status.INVALID_ARGUMENT.withDescription("user_id must be a UUID").asRuntimeException());
            return;
        }
        if (out instanceof ServerCallStreamObserver<GetUserReply> call && call.isCancelled()) {
            return;
        }
        try {
            UUID caller = userService.getByKeycloakId(jwt.getSubject()).id();
            UserDto user = userService.getColleague(caller, target);
            out.onNext(toReply(user));
            out.onCompleted();
        } catch (UserNotFoundException notFound) {
            out.onError(Status.NOT_FOUND.withDescription("No such user").asRuntimeException());
        } catch (RuntimeException failure) {
            log.error("gRPC GetUser failed for {}", request.getUserId(), failure);
            out.onError(Status.INTERNAL.withDescription("Lookup failed").asRuntimeException());
        }
    }

    static GetUserReply toReply(UserDto user) {
        GetUserReply.Builder reply = GetUserReply.newBuilder()
                .setId(user.id().toString())
                .setUsername(user.username())
                .setEmail(user.email())
                .setRole(user.role().name())
                .setActive(user.active());
        if (user.firstName() != null) {
            reply.setFirstName(user.firstName());
        }
        if (user.lastName() != null) {
            reply.setLastName(user.lastName());
        }
        if (user.companyId() != null) {
            reply.setCompanyId(user.companyId().toString());
        }
        return reply.build();
    }
}
