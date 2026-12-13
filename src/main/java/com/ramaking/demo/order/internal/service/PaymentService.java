package com.ramaking.demo.order.internal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ramaking.demo.catalog.api.StockService;
import com.ramaking.demo.common.exception.BadRequestException;
import com.ramaking.demo.common.exception.ResourceNotFoundException;
import com.ramaking.demo.common.exception.UnauthorizedException;
import com.ramaking.demo.integration.razorpay.PaymentGateway;
import com.ramaking.demo.order.api.OrderPaidEvent;
import com.ramaking.demo.order.internal.entity.Order;
import com.ramaking.demo.order.internal.entity.OrderItem;
import com.ramaking.demo.order.internal.entity.Payment;
import com.ramaking.demo.order.internal.entity.PaymentStatus;
import com.ramaking.demo.order.internal.repository.ProcessedWebhookEventRepository;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.nio.ByteBuffer;
import java.time.Instant;

@Service
public class PaymentService {

    private final ObjectMapper objectMapper;
    private final PaymentGateway paymentGateway;
    private final PaymentRepository paymentRepository;
    private final OrderRepository orderRepository;
    private final StockService stockService;
    private final ApplicationEventPublisher eventPublisher;
    private final ProcessedWebhookEventRepository webhookEventRepository;

    public PaymentService(ObjectMapper objectMapper,
                          PaymentGateway paymentGateway,
                          PaymentRepository paymentRepository,
                          OrderRepository orderRepository,
                          StockService stockService,
                          ApplicationEventPublisher eventPublisher,
                          ProcessedWebhookEventRepository webhookEventRepository) {
        this.objectMapper = objectMapper;
        this.paymentGateway = paymentGateway;
        this.paymentRepository = paymentRepository;
        this.orderRepository = orderRepository;
        this.stockService = stockService;
        this.eventPublisher = eventPublisher;
        this.webhookEventRepository = webhookEventRepository;
    }

    @Transactional
    public void handleWebhook(byte[] rawBody, String signature, String eventId) {
        if (!paymentGateway.verifyWebhookSignature(rawBody, signature)) {
            throw new UnauthorizedException("Invalid Razorpay webhook signature");
        }
        if (eventId == null || eventId.isBlank()) {
            throw new BadRequestException("MISSING_EVENT_ID", "x-razorpay-event-id header is required");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (IOException ex) {
            throw new BadRequestException("INVALID_WEBHOOK", "Webhook body is invalid JSON");
        }
        String event = text(root, "event");
        JsonNode entity = root.path("payload").path("payment").path("entity");
        String gatewayOrderId = text(entity, "order_id");
        String gatewayPaymentId = text(entity, "id");
        long amount = entity.path("amount").asLong(-1L);
        if (isBlank(gatewayOrderId) || isBlank(gatewayPaymentId) || isBlank(event) || amount <= 0) {
            throw new BadRequestException("INVALID_WEBHOOK", "Webhook payment payload is incomplete");
        }

        UUID orderId = paymentRepository.findOrderIdByRazorpayOrderId(gatewayOrderId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found"));
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
        Payment payment = paymentRepository.findByOrderIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found"));
        UUID eventRecordId = UUID.randomUUID();
        if (webhookEventRepository.registerIfNew(uuidBytes(eventRecordId), "RAZORPAY", eventId,
                uuidBytes(payment.getId()), event, Instant.now()) == 0) {
            return;
        }
        if ("payment.captured".equals(event)) {
            if (amount != payment.getAmountInPaise()) {
                throw new BadRequestException("PAYMENT_AMOUNT_MISMATCH", "Payment amount does not match the order");
            }
            if (order.getStatus() == com.ramaking.demo.order.internal.entity.OrderStatus.PENDING_PAYMENT) {
                payment.capture(gatewayPaymentId, eventId);
                order.markPaid();
                paymentRepository.save(payment);
                orderRepository.save(order);
                eventPublisher.publishEvent(new OrderPaidEvent(order.getId(), order.getCustomerId(),
                        order.getTotalInPaise(), java.time.Instant.now(), order.getItems().stream()
                        .filter(item -> item.getCartItemId() != null && item.getCartItemVersion() != null)
                        .map(item -> new OrderPaidEvent.CartItemSnapshot(item.getCartItemId(),
                                item.getCartItemVersion(), item.getQuantity()))
                        .toList()));
                webhookEventRepository.markProcessed(eventRecordId, Instant.now(), "CAPTURED");
            } else if (order.getStatus() == com.ramaking.demo.order.internal.entity.OrderStatus.CANCELLED) {
                payment.captureAfterCancellation(gatewayPaymentId, eventId);
                paymentRepository.save(payment);
                webhookEventRepository.markProcessed(eventRecordId, Instant.now(), "CAPTURED_REQUIRES_RECONCILIATION");
            } else if (order.getStatus() == com.ramaking.demo.order.internal.entity.OrderStatus.PAID) {
                payment.capture(gatewayPaymentId, eventId);
                paymentRepository.save(payment);
                webhookEventRepository.markProcessed(eventRecordId, Instant.now(), "CAPTURED");
            } else {
                payment.captureAfterCancellation(gatewayPaymentId, eventId);
                paymentRepository.save(payment);
                webhookEventRepository.markProcessed(eventRecordId, Instant.now(), "CAPTURED_REQUIRES_RECONCILIATION");
            }
        } else if ("payment.failed".equals(event)) {
            if (order.getStatus() == com.ramaking.demo.order.internal.entity.OrderStatus.PENDING_PAYMENT
                    && payment.getStatus() == PaymentStatus.CREATED) {
                payment.markFailed(eventId);
                order.cancel();
                stockService.releaseStock(quantities(order));
                paymentRepository.save(payment);
                orderRepository.save(order);
                webhookEventRepository.markProcessed(eventRecordId, Instant.now(), "FAILED");
            } else {
                webhookEventRepository.markProcessed(eventRecordId, Instant.now(), "IGNORED_TERMINAL_STATE");
            }
        } else {
            webhookEventRepository.markProcessed(eventRecordId, Instant.now(), "IGNORED_UNSUPPORTED_EVENT");
        }
    }

    private static byte[] uuidBytes(UUID value) {
        ByteBuffer buffer = ByteBuffer.allocate(16);
        buffer.putLong(value.getMostSignificantBits());
        buffer.putLong(value.getLeastSignificantBits());
        return buffer.array();
    }

    private static Map<UUID, Integer> quantities(Order order) {
        Map<UUID, Integer> quantities = new LinkedHashMap<>();
        for (OrderItem item : order.getItems()) {
            quantities.merge(item.getProductId(), item.getQuantity(), Integer::sum);
        }
        return quantities;
    }

    private static String text(JsonNode node, String name) {
        JsonNode value = node.get(name);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
