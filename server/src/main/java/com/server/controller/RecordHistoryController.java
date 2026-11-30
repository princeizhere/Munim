package com.server.controller;

import com.server.dto.activity.RecordHistory;
import com.server.security.UserPrincipal;
import com.server.service.CustomerService;
import com.server.service.PeopleService;
import com.server.service.ProductService;
import com.server.service.SupplierService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Who did what to a product, customer, supplier or staff member: who added it, who changed it
 * last, and every change, shown on the record itself (as a bill shows its own history). Kept
 * apart from {@code GET /{id}}, which billing calls for every line it adds.
 * <p>
 * Each path sits under its record's own rules (SecurityConfig): PRODUCTS_VIEW, CUSTOMERS_VIEW,
 * SUPPLIERS_VIEW in the selected firm; a staff member's for their owner, or a Manager of a firm
 * they work in (STAFF_MANAGE), with that Manager's firms' entries only.
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class RecordHistoryController {

    private final ProductService productService;
    private final CustomerService customerService;
    private final SupplierService supplierService;
    private final PeopleService peopleService;

    @GetMapping("/products/{id}/history")
    public RecordHistory product(@AuthenticationPrincipal UserPrincipal principal, @PathVariable Long id) {
        return productService.getHistory(principal.getShopId(), id);
    }

    @GetMapping("/customers/{id}/history")
    public RecordHistory customer(@AuthenticationPrincipal UserPrincipal principal, @PathVariable Long id) {
        return customerService.getHistory(principal.getShopId(), id);
    }

    @GetMapping("/suppliers/{id}/history")
    public RecordHistory supplier(@AuthenticationPrincipal UserPrincipal principal, @PathVariable Long id) {
        return supplierService.getHistory(principal.getShopId(), id);
    }

    /** Across the owner's firms; another owner's person is "not found". */
    @GetMapping("/people/{id}/history")
    public RecordHistory person(@AuthenticationPrincipal UserPrincipal principal, @PathVariable Long id) {
        return peopleService.history(principal.getUserId(), id);
    }
}
