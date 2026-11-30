package com.server.controller;

import com.server.dto.inventory.WarehouseRequest;
import com.server.dto.inventory.WarehouseResponse;
import com.server.security.UserPrincipal;
import com.server.service.WarehouseService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Warehouses (godowns). Listing is open to every shop user (billing, purchases and
 * inventory pickers need it); changes are Owner-only: the OWNER role and SETTINGS_MANAGE,
 * here and in SecurityConfig.
 */
@RestController
@RequestMapping("/api/v1/warehouses")
@RequiredArgsConstructor
public class WarehouseController {

    private static final String OWNER_SETTINGS = "hasRole('OWNER') and hasAuthority('SETTINGS_MANAGE')";

    private final WarehouseService warehouseService;

    /** The list alone (one quick read); {@code withTotals} adds how many products each holds (Settings). */
    @GetMapping
    public ResponseEntity<List<WarehouseResponse>> list(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(defaultValue = "false") boolean withTotals) {
        return ResponseEntity.ok(warehouseService.list(principal.getShopId(), withTotals));
    }

    @PreAuthorize(OWNER_SETTINGS)
    @PostMapping
    public ResponseEntity<WarehouseResponse> create(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody WarehouseRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(warehouseService.create(principal.getShopId(), request));
    }

    @PreAuthorize(OWNER_SETTINGS)
    @PutMapping("/{id}")
    public ResponseEntity<WarehouseResponse> update(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @Valid @RequestBody WarehouseRequest request) {
        return ResponseEntity.ok(warehouseService.update(principal.getShopId(), id, request));
    }

    @PreAuthorize(OWNER_SETTINGS)
    @PatchMapping("/{id}/default")
    public ResponseEntity<WarehouseResponse> makeDefault(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        return ResponseEntity.ok(warehouseService.setDefault(principal.getShopId(), id));
    }

    @PreAuthorize(OWNER_SETTINGS)
    @PatchMapping("/{id}/active")
    public ResponseEntity<WarehouseResponse> setActive(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @RequestBody Map<String, Boolean> body) {
        return ResponseEntity.ok(warehouseService.setActive(principal.getShopId(), id, Boolean.TRUE.equals(body.get("active"))));
    }
}
