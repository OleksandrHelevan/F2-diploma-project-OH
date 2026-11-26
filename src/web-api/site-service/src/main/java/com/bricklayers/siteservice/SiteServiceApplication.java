package com.bricklayers.siteservice;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableFeignClients
public class SiteServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(SiteServiceApplication.class, args);
    }
}
