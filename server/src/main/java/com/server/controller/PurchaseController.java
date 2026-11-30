package com.server.controller;

import com.server.dto.purchase.CreatePurchaseRequest;
import com.server.dto.purchase.PurchaseResponse;
import com.server.dto.purchase.PurchaseSummary;
import com.server.model.Purchase;
import com.server.security.UserPrincipal;
import com.server.service.PurchaseService;
import com.server.util.Paging;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/purchases")
@RequiredArgsConstructor
public class PurchaseController {

    private final PurchaseService purchaseService;

    @PostMapping
    public ResponseEntity<PurchaseResponse> create(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody CreatePurchaseRequest request) {
        // A line may make a new product: that is catalogue work, the Owner's and a Manager's (PRODUCTS_MANAGE).
        var auth = SecurityContextHolder.getContext().getAuthentication();
        boolean canAddProducts = auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "PRODUCTS_MANAGE".equals(a.getAuthority()));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(purchaseService.create(principal.getShopId(), principal.getUserId(), request, canAddProducts));
    }

    /**
     * Newest first, a page at a time; {@code q} finds a purchase number, supplier invoice, supplier
     * or product, {@code supplierId} one supplier's, {@code status} those of that status (RECEIVED,
     * CANCELLED), {@code productId} those with that product.
     */
    @GetMapping
    public ResponseEntity<Page<PurchaseResponse>> getAll(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Long supplierId,
            @RequestParam(required = false) Purchase.Status status,
            @RequestParam(required = false) Long productId) {
        return ResponseEntity.ok(purchaseService.getAll(principal.getShopId(), q, supplierId, status, productId, Paging.of(page, size)));
    }

    /** The Purchases page's figures over every purchase: this month's spend, what is still owed. */
    @GetMapping("/summary")
    public ResponseEntity<PurchaseSummary> getSummary(@AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(purchaseService.summary(principal.getShopId()));
    }

    @GetMapping("/{id}")
    public ResponseEntity<PurchaseResponse> getById(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        return ResponseEntity.ok(purchaseService.getById(principal.getShopId(), id));
    }

    @PatchMapping("/{id}/cancel")
    public ResponseEntity<PurchaseResponse> cancel(
            @PathVariable Long id,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(purchaseService.cancel(principal.getShopId(), id, principal.getUserId()));
    }
}
