package com.ramaking.demo.catalog;

import com.ramaking.demo.TestcontainersConfig;
import com.ramaking.demo.catalog.internal.entity.Product;
import com.ramaking.demo.catalog.internal.repository.ProductRepository;
import com.ramaking.demo.common.config.RedisCacheConfig;
import com.ramaking.demo.customer.internal.repository.CustomerRepository;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class ProductCatalogIT {

    @Autowired MockMvc mockMvc;
    @Autowired ProductRepository productRepository;
    @Autowired CustomerRepository customerRepository;
    @Autowired OrderRepository orderRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired StringRedisTemplate redis;
    @SpyBean ProductRepository productRepositorySpy;

    private final List<Product> products = new ArrayList<>();

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> { TestcontainersConfig.MYSQL.start(); return TestcontainersConfig.MYSQL.getJdbcUrl(); });
        registry.add("spring.datasource.username", () -> TestcontainersConfig.MYSQL.getUsername());
        registry.add("spring.datasource.password", () -> TestcontainersConfig.MYSQL.getPassword());
        registry.add("spring.data.redis.host", () -> { TestcontainersConfig.REDIS.start(); return TestcontainersConfig.REDIS.getHost(); });
        registry.add("spring.data.redis.port", () -> TestcontainersConfig.REDIS.getFirstMappedPort());
    }

    @BeforeEach
    void arrange() {
        com.ramaking.demo.TestDatabaseCleaner.clean(jdbcTemplate);
        redis.delete(redis.keys("products::*"));
        reset(productRepositorySpy);
        products.clear();
        for (int i = 0; i < 5; i++) {
            Product product = new Product("Product " + i, "Description", 100L + i, 10, true);
            product.setId(UUID.randomUUID());
            products.add(productRepository.save(product));
        }
        Product inactive = new Product("Inactive", "Description", 500L, 1, false);
        inactive.setId(UUID.randomUUID());
        products.add(productRepository.save(inactive));
        productRepository.flush();
    }

    @Test
    void publicListingSupportsFirstIntermediateFinalAndEmptyCursorPages() throws Exception {
        String first = mockMvc.perform(get("/api/v1/products").param("limit", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.hasNext").value(true)).andReturn().getResponse().getContentAsString();
        String cursor = com.fasterxml.jackson.databind.json.JsonMapper.builder().build()
                .readTree(first).get("nextCursor").asText();
        String second = mockMvc.perform(get("/api/v1/products").param("limit", "2").param("cursor", cursor))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.hasNext").value(true)).andReturn().getResponse().getContentAsString();
        String cursor2 = com.fasterxml.jackson.databind.json.JsonMapper.builder().build()
                .readTree(second).get("nextCursor").asText();
        mockMvc.perform(get("/api/v1/products").param("limit", "2").param("cursor", cursor2))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.hasNext").value(false));
        String emptyCursor = com.ramaking.demo.common.web.KeysetCursor.encode(
                java.time.Instant.EPOCH, UUID.randomUUID());
        mockMvc.perform(get("/api/v1/products").param("cursor", emptyCursor))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    void listingRejectsInvalidCursorAndClampsPageSize() throws Exception {
        mockMvc.perform(get("/api/v1/products").param("cursor", "bad-cursor"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
        mockMvc.perform(get("/api/v1/products").param("limit", "0"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
        mockMvc.perform(get("/api/v1/products").param("limit", "1000"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(5));
    }

    @Test
    void inactiveAndMissingDetailsReturnNotFoundAndCatalogIsPublic() throws Exception {
        Product inactive = products.getLast();
        mockMvc.perform(get("/api/v1/products/" + inactive.getId()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mockMvc.perform(get("/api/v1/products/" + UUID.randomUUID()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mockMvc.perform(get("/api/v1/products")).andExpect(status().isOk());
    }

    @Test
    void detailIsCachedWithConfiguredTtlAndDirectDatabaseChangesAppearAfterExpiration() throws Exception {
        Product product = products.getFirst();
        String key = "products::" + product.getId();
        mockMvc.perform(get("/api/v1/products/" + product.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.priceInPaise").value(100));
        assertThat(redis.hasKey(key)).isTrue();
        Long ttl = redis.getExpire(key, TimeUnit.SECONDS);
        assertThat(ttl).isBetween(1L, RedisCacheConfig.DEFAULT_TTL.getSeconds());

        jdbcTemplate.update("UPDATE products SET price_in_paise = 9999 WHERE id = UUID_TO_BIN(?)", product.getId().toString());
        mockMvc.perform(get("/api/v1/products/" + product.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.priceInPaise").value(100));

        redis.expire(key, Duration.ofSeconds(1));
        await(() -> !redis.hasKey(key));
        mockMvc.perform(get("/api/v1/products/" + product.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.priceInPaise").value(9999));
    }

    @Test
    void repeatedDetailReadsUseRedisCache() throws Exception {
        Product product = products.getFirst();
        mockMvc.perform(get("/api/v1/products/" + product.getId())).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/products/" + product.getId())).andExpect(status().isOk());
        verify(productRepositorySpy, times(1)).findActiveById(product.getId());
    }

    private void await(java.util.function.BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }
}
