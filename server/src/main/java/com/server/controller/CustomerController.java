package com.server.controller;

import com.server.dto.customer.CustomerBillHistoryResponse;
import com.server.dto.customer.CustomerBillResponse;
import com.server.dto.customer.CustomerPaymentRequest;
import com.server.dto.customer.CustomerPaymentResponse;
import com.server.dto.customer.CustomerRequest;
import com.server.dto.customer.CustomerResponse;
import com.server.dto.customer.CustomerSummary;
import com.server.exception.BadRequestException;
import com.server.security.UserPrincipal;
import com.server.service.CustomerService;
import com.server.util.Paging;
import com.server.util.Picks;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.List;

@RestController
@RequestMapping("/api/v1/customers")
@RequiredArgsConstructor
public class CustomerController {

    private final CustomerService customerService;

    /**
     * A page of the firm's customers, A to Z (at most 100 a page); {@code q} finds a name, city or
     * phone, {@code cities} keeps any of those cities ({@code city}: one, as before). The Customers page,
     * Take Order and the customer pickers.
     */
    @GetMapping
    public ResponseEntity<Page<CustomerResponse>> getAll(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String city,
            @RequestParam(required = false) List<String> cities) {
        return ResponseEntity.ok(customerService.list(principal.getShopId(), q, Picks.texts(Picks.one(city), cities),
                Paging.of(page, size)));
    }

    /** The Customers page's figures over the customers {@code q} finds (every customer with none). */
    @GetMapping("/summary")
    public ResponseEntity<CustomerSummary> getSummary(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(required = false) String q) {
        return ResponseEntity.ok(customerService.summary(principal.getShopId(), q));
    }

    /** The City filter's cities: those of the customers {@code q} finds. */
    @GetMapping("/cities")
    public ResponseEntity<List<String>> getCities(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(required = false) String q) {
        return ResponseEntity.ok(customerService.cities(principal.getShopId(), q));
    }

    /** A customer picker before anything is typed: the most recently billed customers, then A to Z. */
    @GetMapping("/recent")
    public ResponseEntity<List<CustomerResponse>> getRecent(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(defaultValue = "30") int size) {
        return ResponseEntity.ok(customerService.recent(principal.getShopId(), size));
    }

    @GetMapping("/{id}")
    public ResponseEntity<CustomerResponse> getById(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        return ResponseEntity.ok(customerService.getById(principal.getShopId(), id));
    }

    @PostMapping
    public ResponseEntity<CustomerResponse> create(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody CustomerRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(customerService.create(principal.getShopId(), request));
    }

    @PutMapping("/{id}")
    public ResponseEntity<CustomerResponse> update(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @Valid @RequestBody CustomerRequest request) {
        return ResponseEntity.ok(customerService.update(principal.getShopId(), id, request));
    }

    /** Bill History: the customer's bill totals and months. Needs BILLS_VIEW as well (SecurityConfig). */
    @GetMapping("/{id}/bills")
    public ResponseEntity<CustomerBillHistoryResponse> getBillHistory(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        return ResponseEntity.ok(customerService.getBillHistory(principal.getShopId(), id));
    }

    /** Bill History: the customer's bills made in one month ({@code 2026-10}), newest first. */
    @GetMapping("/{id}/bills/{month}")
    public ResponseEntity<List<CustomerBillResponse>> getBillsIn(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @PathVariable String month) {
        YearMonth ym;
        try {
            ym = YearMonth.parse(month);
        } catch (DateTimeParseException e) {
            throw new BadRequestException("Give the month as 2026-10");
        }
        return ResponseEntity.ok(customerService.getBillsIn(principal.getShopId(), id, ym));
    }

    @GetMapping("/{id}/payments")
    public ResponseEntity<List<CustomerPaymentResponse>> getPaymentHistory(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        return ResponseEntity.ok(customerService.getPaymentHistory(principal.getShopId(), id));
    }

    /** Lump sum (oldest first) or bill by bill (one bill or opening due): see CustomerService.recordPayment. */
    @PostMapping("/{id}/payments")
    public ResponseEntity<CustomerPaymentResponse> recordPayment(
            @PathVariable Long id,
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody CustomerPaymentRequest request) {
        return ResponseEntity.ok(customerService.recordPayment(principal.getShopId(), id, principal.getUserId(), request));
    }
}
