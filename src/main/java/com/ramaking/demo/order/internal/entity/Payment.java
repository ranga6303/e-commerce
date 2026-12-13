package com.ramaking.demo.order.internal.entity;

import com.ramaking.demo.common.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.OneToOne;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "payments")
public class Payment extends BaseEntity {

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false, unique = true)
    private Order order;

    @Column(name = "razorpay_order_id", unique = true, length = 100)
    private String razorpayOrderId;

    @Column(name = "razorpay_payment_id", unique = true, length = 100)
    private String razorpayPaymentId;

    @Column(name = "razorpay_event_id", unique = true, length = 100)
    private String razorpayEventId;

    @Column(name = "gateway_receipt", length = 40)
    private String gatewayReceipt;

    @Column(name = "gateway_operation_started_at")
    private Instant gatewayOperationStartedAt;

    @Column(name = "gateway_reconciliation_deadline")
    private Instant gatewayReconciliationDeadline;

    @Column(name = "amount_in_paise", nullable = false)
    private long amountInPaise;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PaymentStatus status;

    protected Payment() {
    }

    public Payment(Order order, long amountInPaise) {
        this.order = order;
        this.amountInPaise = amountInPaise;
        this.status = PaymentStatus.CREATED;
    }

    public Order getOrder() { return order; }
    public String getRazorpayOrderId() { return razorpayOrderId; }
    public String getRazorpayPaymentId() { return razorpayPaymentId; }
    public String getRazorpayEventId() { return razorpayEventId; }
    public String getGatewayReceipt() { return gatewayReceipt; }
    public Instant getGatewayOperationStartedAt() { return gatewayOperationStartedAt; }
    public Instant getGatewayReconciliationDeadline() { return gatewayReconciliationDeadline; }
    public long getAmountInPaise() { return amountInPaise; }
    public PaymentStatus getStatus() { return status; }

    public void setRazorpayOrderId(String razorpayOrderId) { this.razorpayOrderId = razorpayOrderId; }

    public void beginGatewayOrderCreation(String receipt, Instant startedAt, Instant reconciliationDeadline) {
        this.gatewayReceipt = receipt;
        this.gatewayOperationStartedAt = startedAt;
        this.gatewayReconciliationDeadline = reconciliationDeadline;
        this.status = PaymentStatus.GATEWAY_ORDER_PENDING;
    }

    public void markGatewayOrderAmbiguous() {
        this.status = PaymentStatus.GATEWAY_ORDER_REQUIRES_RECONCILIATION;
    }

    public void markGatewayOrderManualReview() {
        this.status = PaymentStatus.GATEWAY_ORDER_MANUAL_REVIEW;
    }

    public void markCompensationRequired() {
        this.status = PaymentStatus.COMPENSATION_REQUIRES_RECONCILIATION;
    }

    public void resolveGatewayOrder(String gatewayOrderId) {
        this.razorpayOrderId = gatewayOrderId;
        this.status = PaymentStatus.CREATED;
        this.gatewayOperationStartedAt = null;
        this.gatewayReconciliationDeadline = null;
    }

    public void capture(String paymentId, String eventId) {
        this.razorpayPaymentId = paymentId;
        this.razorpayEventId = eventId;
        this.status = PaymentStatus.CAPTURED;
    }

    public void captureAfterCancellation(String paymentId, String eventId) {
        this.razorpayPaymentId = paymentId;
        this.razorpayEventId = eventId;
        this.status = PaymentStatus.CAPTURED_REQUIRES_RECONCILIATION;
    }

    public void markFailed(String eventId) {
        this.razorpayEventId = eventId;
        this.status = PaymentStatus.FAILED;
    }
}
