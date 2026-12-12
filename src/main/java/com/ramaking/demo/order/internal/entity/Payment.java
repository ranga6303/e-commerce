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
    public long getAmountInPaise() { return amountInPaise; }
    public PaymentStatus getStatus() { return status; }

    public void setRazorpayOrderId(String razorpayOrderId) { this.razorpayOrderId = razorpayOrderId; }

    public void capture(String paymentId, String eventId) {
        this.razorpayPaymentId = paymentId;
        this.razorpayEventId = eventId;
        this.status = PaymentStatus.CAPTURED;
    }

    public void markFailed(String eventId) {
        this.razorpayEventId = eventId;
        this.status = PaymentStatus.FAILED;
    }
}
