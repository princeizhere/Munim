package com.server.controller;

import com.server.dto.auth.UpdateShopRequest;
import com.server.dto.auth.UserResponse;
import com.server.security.UserPrincipal;
import com.server.service.AuthService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * The selected firm's own details (name, address, phone, GSTIN, and for its bills the terms,
 * round-off and billing without stock) — a firm route,
 * so it only ever changes the firm the request was checked against. Its Owner
 * only: the OWNER role and SETTINGS_MANAGE (also in SecurityConfig).
 */
@RestController
@RequestMapping("/api/v1/shop")
@RequiredArgsConstructor
public class ShopController {

    private final AuthService authService;

    @PreAuthorize("hasRole('OWNER') and hasAuthority('SETTINGS_MANAGE')")
    @PutMapping
    public UserResponse update(@AuthenticationPrincipal UserPrincipal principal,
                               @Valid @RequestBody UpdateShopRequest request) {
        authService.updateShop(principal.getShopId(), request);
        return authService.getProfile(principal.getUserId(), principal.getShopId());
    }
}
