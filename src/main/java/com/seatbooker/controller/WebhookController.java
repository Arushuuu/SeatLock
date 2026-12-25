package com.seatbooker.controller;

import com.seatbooker.dto.BookingDtos.PaymentWebhookRequest;
import com.seatbooker.dto.BookingDtos.WebhookResponse;
import com.seatbooker.service.WebhookReconciliationService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/webhooks")
public class WebhookController {

    private final WebhookReconciliationService reconciliationService;

    public WebhookController(WebhookReconciliationService reconciliationService) {
        this.reconciliationService = reconciliationService;
    }

    @PostMapping("/payments")
    public WebhookResponse handlePaymentWebhook(@Valid @RequestBody PaymentWebhookRequest request) {
        return reconciliationService.handlePaymentWebhook(request);
    }
}
