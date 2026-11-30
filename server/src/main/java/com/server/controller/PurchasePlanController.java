package com.server.controller;

import com.server.dto.purchaseplan.PurchasePlanBulkRequest;
import com.server.dto.purchaseplan.PurchasePlanRequest;
import com.server.dto.purchaseplan.PurchasePlanResponse;
import com.server.model.PurchasePlan;
import com.server.security.UserPrincipal;
import com.server.service.PurchasePlanService;
import com.server.util.Paging;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/purchase-plans")
@RequiredArgsConstructor
public class PurchasePlanController {

    private final PurchasePlanService planService;

    @GetMapping
    public ResponseEntity<List<PurchasePlanResponse>> getAll(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(required = false) String status) {
        PurchasePlan.Status filter = null;
        if (status != null && !status.isBlank()) {
            try {
                filter = PurchasePlan.Status.valueOf(status.toUpperCase());
            } catch (IllegalArgumentException ignored) { /* invalid → no filter */ }
        }
        return ResponseEntity.ok(planService.getAll(principal.getShopId(), filter));
    }

    /** "All Plans": every status, newest first, a page at a time (at most 100), searched on the server. */
    @GetMapping(params = "page")
    public ResponseEntity<Page<PurchasePlanResponse>> getPage(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(required = false) String q,
            @RequestParam int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(planService.page(principal.getShopId(), q, Paging.of(page, size)));
    }

    @PostMapping
    public ResponseEntity<PurchasePlanResponse> create(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody PurchasePlanRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(planService.create(principal.getShopId(), request));
    }

    /** Several plans in one request ("Suggest from Low Stock"); answers with the plans made. */
    @PostMapping("/bulk")
    public ResponseEntity<List<PurchasePlanResponse>> createAll(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody PurchasePlanBulkRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(planService.createAll(principal.getShopId(), request.getPlans()));
    }

    @PutMapping("/{id}")
    public ResponseEntity<PurchasePlanResponse> update(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @Valid @RequestBody PurchasePlanRequest request) {
        return ResponseEntity.ok(planService.update(principal.getShopId(), id, request));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> dismiss(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        planService.dismiss(principal.getShopId(), id);
        return ResponseEntity.noContent().build();
    }
}
