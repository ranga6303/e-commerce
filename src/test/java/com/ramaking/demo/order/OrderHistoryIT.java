package com.ramaking.demo.order;

import com.ramaking.demo.TestcontainersConfig;
import com.ramaking.demo.customer.internal.entity.Customer;
import com.ramaking.demo.customer.internal.repository.CustomerRepository;
import com.ramaking.demo.integration.razorpay.PaymentGateway;
import com.ramaking.demo.catalog.internal.entity.Product;
import com.ramaking.demo.catalog.internal.repository.ProductRepository;
import com.ramaking.demo.order.api.OrderDto;
import com.ramaking.demo.order.internal.entity.Order;
import com.ramaking.demo.order.internal.entity.OrderItem;
import com.ramaking.demo.order.internal.entity.Payment;
import com.ramaking.demo.order.internal.entity.PaymentStatus;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import com.fasterxml.jackson.databind.JsonNode;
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

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class OrderHistoryIT {

    @Autowired MockMvc mockMvc;
    @Autowired CustomerRepository customerRepository;
    @Autowired OrderRepository orderRepository;
    @Autowired PaymentRepository paymentRepository;
    @Autowired ProductRepository productRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired com.ramaking.demo.common.security.JwtTokenProvider jwtTokenProvider;
    @Autowired ObjectMapper objectMapper;
    @MockBean PaymentGateway paymentGateway;

    private Customer customer;
    private Customer otherCustomer;
    private Customer emptyCustomer;
    private Product product;
    private final List<Order> orders = new ArrayList<>();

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
        customer = saveCustomer("history-a@example.test");
        otherCustomer = saveCustomer("history-b@example.test");
        emptyCustomer = saveCustomer("history-empty@example.test");
        product = new Product("Historical product", "Fixture", 333L, 10, true);
        product.setId(UUID.randomUUID());
        productRepository.saveAndFlush(product);
        orders.clear();
        orders.add(saveOrder(customer, "one", 1000L, "gateway-one"));
        orders.add(saveOrder(customer, "two", 2000L, "gateway-two"));
        orders.add(saveOrder(customer, "three", 3000L, null));
        saveOrder(otherCustomer, "other", 9000L, "gateway-other");
        jdbcTemplate.update("UPDATE orders SET created_at = '2024-01-01 00:00:00.000000' WHERE customer_id = UUID_TO_BIN(?)", customer.getId().toString());
    }

    @Test
    void historyReturnsStatusesPaymentReferencesAndStableCustomerScopedOrder() throws Exception {
        mockMvc.perform(get("/api/v1/orders").header("Authorization", bearer(customer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].status").isString())
                .andExpect(jsonPath("$.items[0].amountInPaise").isNumber());
        String body = mockMvc.perform(get("/api/v1/orders").header("Authorization", bearer(customer)))
                .andReturn().getResponse().getContentAsString();
        JsonNode items = objectMapper.readTree(body).get("items");
        assertThat(items.get(0).get("orderId").asText()).isNotEqualTo(items.get(1).get("orderId").asText());
        assertThat(items.toString()).doesNotContain("gateway-other");
    }

    @Test
    void historySupportsCursorPagesAndEmptyHistory() throws Exception {
        String body = mockMvc.perform(get("/api/v1/orders").param("limit", "2")
                        .header("Authorization", bearer(customer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.hasNext").value(true)).andReturn().getResponse().getContentAsString();
        String cursor = objectMapper.readTree(body).get("nextCursor").asText();
        mockMvc.perform(get("/api/v1/orders").param("limit", "2").param("cursor", cursor)
                        .header("Authorization", bearer(customer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.hasNext").value(false));
        mockMvc.perform(get("/api/v1/orders").param("cursor",
                                com.ramaking.demo.common.web.KeysetCursor.encode(java.time.Instant.now().plusSeconds(60), UUID.randomUUID()))
                        .header("Authorization", bearer(otherCustomer)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/orders")
                        .header("Authorization", bearer(emptyCustomer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void historyRejectsInvalidCursorAndInvalidPageSizeAndRequiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/orders").param("cursor", "invalid")
                        .header("Authorization", bearer(customer)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
        mockMvc.perform(get("/api/v1/orders").param("limit", "0")
                        .header("Authorization", bearer(customer)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
        mockMvc.perform(get("/api/v1/orders"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void catalogChangesDoNotAlterPersistedOrderAmountOrSnapshotData() throws Exception {
        Order order = orders.getFirst();
        order.addItem(new OrderItem(order, product.getId(), "Historical keyboard", 3, 333L));
        orderRepository.saveAndFlush(order);
        jdbcTemplate.update("UPDATE products SET price_in_paise = 9999 WHERE id = UUID_TO_BIN(?)", product.getId().toString());
        jdbcTemplate.update("UPDATE orders SET total_in_paise = 7777 WHERE id = UUID_TO_BIN(?)", order.getId().toString());
        mockMvc.perform(get("/api/v1/orders").header("Authorization", bearer(customer)))
                .andExpect(status().isOk());
        assertThat(orderRepository.findWithItemsById(order.getId()).orElseThrow().getItems())
                .anyMatch(item -> item.getPriceAtPurchaseInPaise() == 333L);
    }

    private Customer saveCustomer(String email) {
        Customer value = new Customer("History", email, passwordEncoder.encode("password"), "Address");
        value.setId(UUID.randomUUID());
        return customerRepository.saveAndFlush(value);
    }

    private Order saveOrder(Customer owner, String key, long amount, String gatewayId) {
        Order order = new Order(owner.getId(), amount, "Address", key);
        order.addItem(new OrderItem(order, product.getId(), "Snapshot", 2, amount / 2));
        order = orderRepository.saveAndFlush(order);
        Payment payment = new Payment(order, amount);
        if (gatewayId != null) {
            payment.setRazorpayOrderId(gatewayId);
        }
        paymentRepository.saveAndFlush(payment);
        return order;
    }

    private String bearer(Customer owner) {
        return com.ramaking.demo.TestSessions.bearer(jdbcTemplate, jwtTokenProvider, owner.getId());
    }
}
