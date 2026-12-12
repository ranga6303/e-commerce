package com.ramaking.demo.order.internal.controller;

import com.ramaking.demo.order.internal.service.PaymentService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/webhooks/razorpay")
public class RazorpayWebhookController {

    private final PaymentService paymentService;

    public RazorpayWebhookController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping
    ResponseEntity<Void> receive(@RequestBody byte[] rawBody,
                                 @RequestHeader("X-Razorpay-Signature") String signature,
                                 @RequestHeader("x-razorpay-event-id") String eventId) {
        paymentService.handleWebhook(rawBody, signature, eventId);
        return ResponseEntity.ok().build();
    }
}
