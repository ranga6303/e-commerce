package com.ramaking.demo;

import com.ramaking.demo.TestcontainersConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class DemoApplicationTests {

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> TestcontainersConfig.MYSQL.getJdbcUrl());
        registry.add("spring.datasource.username", () -> TestcontainersConfig.MYSQL.getUsername());
        registry.add("spring.datasource.password", () -> TestcontainersConfig.MYSQL.getPassword());
        registry.add("spring.data.redis.host", () -> TestcontainersConfig.REDIS.getHost());
        registry.add("spring.data.redis.port", () -> TestcontainersConfig.REDIS.getFirstMappedPort());
    }

    @Test
    void contextLoads() {
    }

}
