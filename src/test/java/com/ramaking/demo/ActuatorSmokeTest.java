package com.ramaking.demo;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import com.ramaking.demo.common.security.JwtTokenProvider;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.hamcrest.Matchers.containsString;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class ActuatorSmokeTest {

    @Autowired MockMvc mockMvc;
    @Autowired JwtTokenProvider jwtTokenProvider;

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> {
            TestcontainersConfig.MYSQL.start();
            return TestcontainersConfig.MYSQL.getJdbcUrl();
        });
        registry.add("spring.datasource.username", () -> TestcontainersConfig.MYSQL.getUsername());
        registry.add("spring.datasource.password", () -> TestcontainersConfig.MYSQL.getPassword());
        registry.add("spring.data.redis.host", () -> {
            TestcontainersConfig.REDIS.start();
            return TestcontainersConfig.REDIS.getHost();
        });
        registry.add("spring.data.redis.port", () -> TestcontainersConfig.REDIS.getFirstMappedPort());
    }

    @Test
    @WithMockUser
    void healthAndPrometheusAreAvailable() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("UP")));
        mockMvc.perform(get("/actuator/prometheus").header("X-Operational-Token", "test-operational-token"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("jvm_memory")));
    }

    @Test
    void operationalMetricsRequireAuthentication() throws Exception {
        mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @Transactional
    void customerJwtCannotAccessOperationalMetrics(@Autowired JdbcTemplate jdbc) throws Exception {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO customers (id,name,email,password_hash,email_verified) "
                + "VALUES (UUID_TO_BIN(?),'Test',?,'unused',TRUE)", id.toString(), id + "@example.test");
        mockMvc.perform(get("/actuator/prometheus")
                        .header("Authorization", TestSessions.bearer(jdbc, jwtTokenProvider, id)))
                .andExpect(status().isForbidden());
    }

    @Test
    void prometheusBearerTokenIsAcceptedWithoutAcceptingCustomerJwtAsOperationalToken() throws Exception {
        mockMvc.perform(get("/actuator/prometheus")
                        .header("Authorization", "Bearer test-operational-token"))
                .andExpect(status().isOk());
    }
}
