package com.ramaking.demo.order.internal.entity;

import com.ramaking.demo.common.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

@Entity
@Table(name = "financial_reconciliation_audit")
public class FinancialReconciliationAudit extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "payment_id", nullable = false)
    private Payment payment;

    @Column(name = "idempotency_key", nullable = false, length = 100)
    private String idempotencyKey;

    @Column(name = "operator_id", nullable = false, length = 200)
    private String operatorId;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String reason;

    @Column(nullable = false, length = 60)
    private String action;

    @Enumerated(EnumType.STRING)
    @Column(name = "previous_status", nullable = false, length = 40)
    private PaymentStatus previousStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "resulting_status", nullable = false, length = 40)
    private PaymentStatus resultingStatus;

    @Column(name = "gateway_order_id", length = 100)
    private String gatewayOrderId;

    protected FinancialReconciliationAudit() {
    }

    public FinancialReconciliationAudit(Payment payment, String idempotencyKey, String operatorId,
                                        String reason, String action, PaymentStatus previousStatus,
                                        PaymentStatus resultingStatus, String gatewayOrderId) {
        this.payment = payment;
        this.idempotencyKey = idempotencyKey;
        this.operatorId = operatorId;
        this.reason = reason;
        this.action = action;
        this.previousStatus = previousStatus;
        this.resultingStatus = resultingStatus;
        this.gatewayOrderId = gatewayOrderId;
    }

    public Payment getPayment() { return payment; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public String getOperatorId() { return operatorId; }
    public String getReason() { return reason; }
    public String getAction() { return action; }
    public PaymentStatus getPreviousStatus() { return previousStatus; }
    public PaymentStatus getResultingStatus() { return resultingStatus; }
    public String getGatewayOrderId() { return gatewayOrderId; }
}
