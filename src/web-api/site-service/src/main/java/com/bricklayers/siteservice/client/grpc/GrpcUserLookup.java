package com.bricklayers.siteservice.client.grpc;

import com.bricklayers.grpc.users.GetUserReply;
import com.bricklayers.grpc.users.GetUserRequest;
import com.bricklayers.grpc.users.UserDirectoryGrpc;
import com.bricklayers.siteservice.client.RemoteUser;
import com.bricklayers.siteservice.client.UserDirectoryRejectedException;
import com.bricklayers.siteservice.client.UserDirectoryUnavailableException;
import com.bricklayers.siteservice.client.UserLookup;
import com.bricklayers.siteservice.client.UserNotFoundException;
import io.grpc.Channel;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public class GrpcUserLookup implements UserLookup {
    private static final Metadata.Key<String> AUTHORIZATION =
            Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);

    private final UserDirectoryGrpc.UserDirectoryBlockingStub stub;
    private final Duration deadline;

    public GrpcUserLookup(Channel channel, Duration deadline) {
        this.stub = UserDirectoryGrpc.newBlockingStub(channel);
        this.deadline = deadline;
    }

    @Override
    public RemoteUser find(UUID userId, String accessToken) {
        Metadata headers = new Metadata();
        headers.put(AUTHORIZATION, "Bearer " + accessToken);
        try {
            GetUserReply reply = stub
                    .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
                    .withDeadlineAfter(deadline.toMillis(), TimeUnit.MILLISECONDS)
                    .getUser(GetUserRequest.newBuilder().setUserId(userId.toString()).build());
            return toRemoteUser(reply);
        } catch (StatusRuntimeException failure) {
            Status.Code code = failure.getStatus().getCode();
            if (code == Status.Code.NOT_FOUND) {
                throw new UserNotFoundException(userId);
            }
            if (code == Status.Code.UNAUTHENTICATED || code == Status.Code.PERMISSION_DENIED
                    || code == Status.Code.INVALID_ARGUMENT) {
                throw new UserDirectoryRejectedException("gRPC", failure);
            }
            throw new UserDirectoryUnavailableException("gRPC", failure);
        }
    }

    static RemoteUser toRemoteUser(GetUserReply reply) {
        return new RemoteUser(
                UUID.fromString(reply.getId()),
                reply.getUsername(),
                reply.getEmail(),
                blankToNull(reply.getFirstName()),
                blankToNull(reply.getLastName()),
                reply.getRole(),
                reply.getCompanyId().isEmpty() ? null : UUID.fromString(reply.getCompanyId()),
                reply.getActive());
    }

    private static String blankToNull(String value) {
        return value.isEmpty() ? null : value;
    }
}
