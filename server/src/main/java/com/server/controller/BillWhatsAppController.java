package com.server.controller;

import com.server.dto.whatsapp.BillWhatsApp;
import com.server.security.UserPrincipal;
import com.server.service.WhatsAppConnectService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * A bill's WhatsApp from the firm's own number, in its panel. Whoever can see bills sees it
 * (BILLS_VIEW, SecurityConfig's rule for /bills/**); only those who make or change bills send it
 * from the firm's number (each send is a message the firm may pay for).
 * Another firm's bill is 404.
 */
@RestController
@RequestMapping("/api/v1/bills/{id}/whatsapp")
@RequiredArgsConstructor
public class BillWhatsAppController {

    private final WhatsAppConnectService service;

    /** Each send of the bill (sent · delivered · read, or why it failed), whether it can be sent now, and the firm's QR code for prints. */
    @GetMapping
    public ResponseEntity<BillWhatsApp> get(@AuthenticationPrincipal UserPrincipal principal, @PathVariable Long id) {
        return ResponseEntity.ok(service.forBill(principal.getShopId(), id));
    }

    /** Send (or send again) from the firm's number now; refused in plain words when it can't go. */
    @PostMapping("/deliver")
    @PreAuthorize("hasAnyAuthority('BILLING_CREATE', 'BILLS_MANAGE')")
    public ResponseEntity<BillWhatsApp> deliver(@AuthenticationPrincipal UserPrincipal principal, @PathVariable Long id) {
        return ResponseEntity.ok(service.sendNow(principal.getShopId(), id));
    }
}
