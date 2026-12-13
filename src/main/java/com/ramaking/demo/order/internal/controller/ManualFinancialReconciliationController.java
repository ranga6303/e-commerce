package com.ramaking.demo.order.internal.controller;

import com.ramaking.demo.order.internal.service.ManualFinancialReconciliationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/internal/operations/payments")
public class ManualFinancialReconciliationController {

    private final ManualFinancialReconciliationService service;

    public ManualFinancialReconciliationController(ManualFinancialReconciliationService service) {
        this.service = service;
    }

    @PostMapping("/{paymentId}/gateway-order")
    ResponseEntity<Result> attach(@PathVariable UUID paymentId,
                                  @RequestHeader("X-Operator-Identity") String operatorId,
                                  @RequestHeader("X-Reconciliation-Idempotency-Key") String idempotencyKey,
                                  @Valid @RequestBody Request request) {
        var audit = service.attachVerifiedGatewayOrder(paymentId, operatorId, request.reason(), idempotencyKey);
        return ResponseEntity.ok(new Result(audit.getAction(), audit.getPreviousStatus().name(),
                audit.getResultingStatus().name(), audit.getGatewayOrderId(), audit.getOperatorId(),
                audit.getCreatedAt()));
    }

    public record Request(@NotBlank @Size(max = 2000) String reason) { }
    public record Result(String action, String previousStatus, String resultingStatus, String gatewayOrderId,
                         String operatorId, java.time.Instant recordedAt) { }
}
