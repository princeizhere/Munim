package com.server.controller;

import com.server.dto.supplier.SupplierPaymentRequest;
import com.server.dto.supplier.SupplierPaymentResponse;
import com.server.dto.supplier.SupplierRequest;
import com.server.dto.supplier.SupplierResponse;
import com.server.dto.supplier.SupplierSummary;
import com.server.security.UserPrincipal;
import com.server.service.SupplierService;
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
@RequestMapping("/api/v1/suppliers")
@RequiredArgsConstructor
public class SupplierController {

    private final SupplierService supplierService;

    /**
     * A page of the firm's suppliers, A to Z (at most 100 a page); {@code q} finds a name, company,
     * GSTIN or phone; {@code companies} (comma-separated or repeated) keeps it to suppliers of any of
     * them. The Suppliers page and every supplier picker.
     */
    @GetMapping
    public ResponseEntity<Page<SupplierResponse>> getAll(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) List<String> companies) {
        return ResponseEntity.ok(supplierService.list(principal.getShopId(), q, companies, Paging.of(page, size)));
    }

    /** Every company the firm's suppliers have (bought from them, linked, or typed): the Company filter's choices. */
    @GetMapping("/companies")
    public ResponseEntity<List<String>> companies(@AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(supplierService.companies(principal.getShopId()));
    }

    /** The Suppliers page's figures over every supplier of the firm. */
    @GetMapping("/summary")
    public ResponseEntity<SupplierSummary> getSummary(@AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(supplierService.summary(principal.getShopId()));
    }

    @GetMapping("/{id}")
    public ResponseEntity<SupplierResponse> getById(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        return ResponseEntity.ok(supplierService.getById(principal.getShopId(), id));
    }

    @PostMapping
    public ResponseEntity<SupplierResponse> create(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody SupplierRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(supplierService.create(principal.getShopId(), request));
    }

    @PutMapping("/{id}")
    public ResponseEntity<SupplierResponse> update(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @Valid @RequestBody SupplierRequest request) {
        return ResponseEntity.ok(supplierService.update(principal.getShopId(), id, request));
    }

    /** Deletes a supplier the firm never bought from or paid (Owner only, SecurityConfig). */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal UserPrincipal principal, @PathVariable Long id) {
        supplierService.delete(principal.getShopId(), id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/payments")
    public ResponseEntity<List<SupplierPaymentResponse>> getPaymentHistory(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        return ResponseEntity.ok(supplierService.getPaymentHistory(principal.getShopId(), id));
    }

    /** Answers the supplier as the Suppliers page lists them (new due, last payment), for its row to change in place. */
    @PostMapping("/{id}/payments")
    public ResponseEntity<SupplierResponse> recordPayment(
            @PathVariable Long id,
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody SupplierPaymentRequest request) {
        return ResponseEntity.ok(supplierService.recordPayment(principal.getShopId(), id, principal.getUserId(), request));
    }
}
