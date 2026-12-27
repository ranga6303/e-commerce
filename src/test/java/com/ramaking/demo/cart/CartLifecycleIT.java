package com.ramaking.demo.cart;

import com.ramaking.demo.TestcontainersConfig;
import com.ramaking.demo.cart.internal.entity.ShoppingCart;
import com.ramaking.demo.cart.internal.repository.ShoppingCartRepository;
import com.ramaking.demo.catalog.internal.entity.Product;
import com.ramaking.demo.catalog.internal.repository.ProductRepository;
import com.ramaking.demo.common.security.JwtTokenProvider;
import com.ramaking.demo.customer.internal.entity.Customer;
import com.ramaking.demo.customer.internal.repository.CustomerRepository;
import com.ramaking.demo.integration.razorpay.PaymentGateway;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class CartLifecycleIT {

    @Autowired MockMvc mockMvc;
    @Autowired CustomerRepository customerRepository;
    @Autowired ProductRepository productRepository;
    @Autowired ShoppingCartRepository cartRepository;
    @Autowired OrderRepository orderRepository;
    @Autowired PaymentRepository paymentRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JwtTokenProvider jwtTokenProvider;
    @Autowired ObjectMapper objectMapper;
    @MockBean PaymentGateway paymentGateway;

    private Customer customer;
    private Customer otherCustomer;
    private Product product;
    private Product secondProduct;
    private Product inactive;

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
        customer = saveCustomer("cart-a@example.test");
        otherCustomer = saveCustomer("cart-b@example.test");
        product = saveProduct("Keyboard", 1000L, true);
        secondProduct = saveProduct("Mouse", 500L, true);
        inactive = saveProduct("Inactive", 700L, false);
    }

    @Test
    void emptyCartCanBeCreatedAndAdditivePostAccumulatesQuantities() throws Exception {
        mockMvc.perform(get("/api/v1/cart").header("Authorization", bearer(customer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.totalInPaise").value(0));
        mockMvc.perform(post("/api/v1/cart/items").header("Authorization", bearer(customer))
                        .contentType(APPLICATION_JSON).content(item(product, 2)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].quantity").value(2))
                .andExpect(jsonPath("$.totalInPaise").value(2000));
        mockMvc.perform(post("/api/v1/cart/items").header("Authorization", bearer(customer))
                        .contentType(APPLICATION_JSON).content(item(product, 3)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].quantity").value(5));
        mockMvc.perform(post("/api/v1/cart/items").header("Authorization", bearer(customer))
                        .contentType(APPLICATION_JSON).content(item(secondProduct, 2)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.totalInPaise").value(6000));
    }

    @Test
    void putReplacesQuantityAndIsIdempotentForIncreaseAndDecrease() throws Exception {
        add(product, 2);
        mockMvc.perform(put("/api/v1/cart/items/" + product.getId()).header("Authorization", bearer(customer))
                        .contentType(APPLICATION_JSON).content("{\"quantity\":5}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].quantity").value(5));
        mockMvc.perform(put("/api/v1/cart/items/" + product.getId()).header("Authorization", bearer(customer))
                        .contentType(APPLICATION_JSON).content("{\"quantity\":5}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].quantity").value(5));
        mockMvc.perform(put("/api/v1/cart/items/" + product.getId()).header("Authorization", bearer(customer))
                        .contentType(APPLICATION_JSON).content("{\"quantity\":1}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].quantity").value(1));
    }

    @Test
    void invalidQuantitiesMissingItemsAndInactiveProductsUseProblemDetails() throws Exception {
        mockMvc.perform(post("/api/v1/cart/items").header("Authorization", bearer(customer))
                        .contentType(APPLICATION_JSON).content(item(product, 0)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mockMvc.perform(put("/api/v1/cart/items/" + product.getId()).header("Authorization", bearer(customer))
                        .contentType(APPLICATION_JSON).content("{\"quantity\":0}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mockMvc.perform(put("/api/v1/cart/items/" + product.getId()).header("Authorization", bearer(customer))
                        .contentType(APPLICATION_JSON).content("{\"quantity\":1}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mockMvc.perform(post("/api/v1/cart/items").header("Authorization", bearer(customer))
                        .contentType(APPLICATION_JSON).content(item(inactive, 1)))
                .andExpect(status().isNotFound());
    }

    @Test
    void removeIsSafeForExistingAndNonexistentItemsAndPriceChangesUseLiveCatalogSemantics() throws Exception {
        add(product, 2);
        jdbcTemplate.update("UPDATE products SET price_in_paise = 2500 WHERE id = UUID_TO_BIN(?)", product.getId().toString());
        mockMvc.perform(get("/api/v1/cart").header("Authorization", bearer(customer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].unitPriceInPaise").value(2500))
                .andExpect(jsonPath("$.totalInPaise").value(5000));
        mockMvc.perform(delete("/api/v1/cart/items/" + product.getId()).header("Authorization", bearer(customer)))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/v1/cart/items/" + UUID.randomUUID()).header("Authorization", bearer(customer)))
                .andExpect(status().isNoContent());
        assertThat(cartRepository.findByCustomerId(customer.getId()).orElseThrow().getItems()).isEmpty();
    }

    @Test
    void customersAreIsolatedAndCartRequiresAuthentication() throws Exception {
        add(product, 3);
        mockMvc.perform(get("/api/v1/cart").header("Authorization", bearer(otherCustomer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mockMvc.perform(get("/api/v1/cart")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    private void add(Product product, int quantity) throws Exception {
        mockMvc.perform(post("/api/v1/cart/items").header("Authorization", bearer(customer))
                        .contentType(APPLICATION_JSON).content(item(product, quantity)))
                .andExpect(status().isOk());
    }

    private Customer saveCustomer(String email) {
        Customer value = new Customer("Cart", email, passwordEncoder.encode("password"), "Address");
        value.setId(UUID.randomUUID());
        return customerRepository.saveAndFlush(value);
    }

    private Product saveProduct(String title, long price, boolean active) {
        Product value = new Product(title, "Fixture", price, 10, active);
        value.setId(UUID.randomUUID());
        return productRepository.saveAndFlush(value);
    }

    private String bearer(Customer value) {
        return com.ramaking.demo.TestSessions.bearer(jdbcTemplate, jwtTokenProvider, value.getId());
    }

    private String item(Product value, int quantity) {
        return "{\"productId\":\"" + value.getId() + "\",\"quantity\":" + quantity + "}";
    }
}
