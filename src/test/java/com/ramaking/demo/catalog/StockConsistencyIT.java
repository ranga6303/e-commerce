package com.ramaking.demo.catalog;

import com.ramaking.demo.TestcontainersConfig;
import com.ramaking.demo.catalog.api.StockService;
import com.ramaking.demo.catalog.internal.entity.Product;
import com.ramaking.demo.catalog.internal.repository.ProductRepository;
import com.ramaking.demo.common.exception.InsufficientStockException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class StockConsistencyIT {

    @Autowired ProductRepository productRepository;
    @Autowired StockService stockService;
    @Autowired JdbcTemplate jdbcTemplate;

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

    @BeforeEach
    void clean() {
        com.ramaking.demo.TestDatabaseCleaner.clean(jdbcTemplate);
    }

    @Test
    void exactReservationSucceedsAndExcessReservationDoesNotPartiallyCommit() {
        Product first = save("first", 2, true);
        Product second = save("second", 1, true);

        stockService.reserveStock(Map.of(first.getId(), 2));
        assertThat(productRepository.findById(first.getId()).orElseThrow().getStockQuantity()).isZero();

        assertThatThrownBy(() -> stockService.reserveStock(Map.of(second.getId(), 2)))
                .isInstanceOf(InsufficientStockException.class);
        assertThat(productRepository.findById(second.getId()).orElseThrow().getStockQuantity()).isEqualTo(1);
    }

    @Test
    void zeroStockAndInactiveProductsCannotBeReserved() {
        Product zero = save("zero", 0, true);
        Product inactive = save("inactive", 3, false);

        assertThatThrownBy(() -> stockService.reserveStock(Map.of(zero.getId(), 1)))
                .isInstanceOf(InsufficientStockException.class);
        assertThatThrownBy(() -> stockService.reserveStock(Map.of(inactive.getId(), 1)))
                .isInstanceOf(InsufficientStockException.class);
    }

    @Test
    void multiProductFailureRollsBackEarlierReservation() {
        Product first = save("first", 2, true);
        Product second = save("second", 1, true);
        Map<UUID, Integer> quantities = new LinkedHashMap<>();
        quantities.put(first.getId(), 2);
        quantities.put(second.getId(), 2);

        assertThatThrownBy(() -> stockService.reserveStock(quantities))
                .isInstanceOf(InsufficientStockException.class);
        assertThat(productRepository.findById(first.getId()).orElseThrow().getStockQuantity()).isEqualTo(2);
        assertThat(productRepository.findById(second.getId()).orElseThrow().getStockQuantity()).isEqualTo(1);
    }

    @Test
    void releaseRestoresReservedQuantityExactlyForOneCompensationCall() {
        Product product = save("release", 1, true);
        stockService.reserveStock(Map.of(product.getId(), 1));
        stockService.releaseStock(Map.of(product.getId(), 1));
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStockQuantity()).isEqualTo(1);
    }

    private Product save(String title, int stock, boolean active) {
        Product product = new Product(title, "Fixture", 100L, stock, active);
        product.setId(UUID.randomUUID());
        return productRepository.saveAndFlush(product);
    }
}
