package com.bricklayers.siteservice.client;

import com.bricklayers.siteservice.client.feign.FeignUserLookup;
import com.bricklayers.siteservice.client.feign.UserFeignClient;
import com.bricklayers.siteservice.client.grpc.GrpcClientConfig;
import com.bricklayers.siteservice.client.grpc.GrpcUserLookup;
import com.bricklayers.siteservice.client.http.HttpInterfaceClientConfig;
import com.bricklayers.siteservice.client.http.HttpInterfaceUserLookup;
import org.junit.jupiter.api.Test;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class UserLookupSelectionTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
            .withUserConfiguration(HttpInterfaceClientConfig.class, GrpcClientConfig.class, FeignUserLookup.class)
            .withBean(UserFeignClient.class, () -> mock(UserFeignClient.class))
            .withPropertyValues("users.rest.url=http://localhost:1", "users.grpc.target=localhost:1");

    @Test
    void httpIsTheDefault() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(UserLookup.class);
            assertThat(context.getBean(UserLookup.class)).isInstanceOf(HttpInterfaceUserLookup.class);
        });
    }

    @Test
    void feign() {
        runner.withPropertyValues("users.client=feign").run(context -> {
            assertThat(context).hasSingleBean(UserLookup.class);
            assertThat(context.getBean(UserLookup.class)).isInstanceOf(FeignUserLookup.class);
        });
    }

    @Test
    void grpc() {
        runner.withPropertyValues("users.client=grpc").run(context -> {
            assertThat(context).hasSingleBean(UserLookup.class);
            assertThat(context.getBean(UserLookup.class)).isInstanceOf(GrpcUserLookup.class);
        });
    }

    @Test
    void unknownValueGivesNoBean() {
        runner.withPropertyValues("users.client=carrier-pigeon").run(context ->
                assertThat(context).doesNotHaveBean(UserLookup.class));
    }
}
