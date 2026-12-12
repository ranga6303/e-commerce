package com.ramaking.demo.order.internal.controller;

import com.ramaking.demo.common.web.CursorPage;
import com.ramaking.demo.order.api.OrderDto;
import com.ramaking.demo.order.internal.service.OrderService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @GetMapping
    CursorPage<OrderDto> list(@AuthenticationPrincipal UUID customerId,
                              @RequestParam(required = false) String cursor,
                              @RequestParam(required = false) Integer limit) {
        return orderService.findOrders(customerId, cursor, limit);
    }
}
