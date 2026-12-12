package com.ramaking.demo.order.internal.controller;

import com.ramaking.demo.common.idempotency.IdempotencyKeys;
import com.ramaking.demo.order.api.OrderDto;
import com.ramaking.demo.order.internal.service.OrderService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/checkout")
public class CheckoutController {

    private final OrderService orderService;

    public CheckoutController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    ResponseEntity<OrderDto> checkout(@AuthenticationPrincipal UUID customerId,
                                      @RequestHeader(name = IdempotencyKeys.HEADER) String idempotencyKey,
                                      @Valid @RequestBody CheckoutRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(orderService.initiateCheckout(
                customerId, IdempotencyKeys.validate(idempotencyKey), request.shippingAddress()));
    }

    public record CheckoutRequest(@NotBlank @Size(max = 2000) String shippingAddress) {
    }
}
