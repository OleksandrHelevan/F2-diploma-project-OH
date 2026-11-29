package com.bricklayers.siteservice.client.http;

import com.bricklayers.siteservice.client.UserLookup;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
@ConditionalOnProperty(name = "users.client", havingValue = "http", matchIfMissing = true)
public class HttpInterfaceClientConfig {
    @Bean
    public UserDirectoryHttpApi userDirectoryHttpApi(@Value("${users.rest.url}") String baseUrl,
                                              @Value("${users.timeout.connect:1s}") Duration connectTimeout,
                                              @Value("${users.timeout.read:2s}") Duration readTimeout) {
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(readTimeout);
        RestClient restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
        return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(restClient)).build()
                .createClient(UserDirectoryHttpApi.class);
    }

    @Bean
    @Qualifier(UserLookup.TRANSPORT)
    UserLookup httpInterfaceUserLookup(UserDirectoryHttpApi api) {
        return new HttpInterfaceUserLookup(api);
    }
}
