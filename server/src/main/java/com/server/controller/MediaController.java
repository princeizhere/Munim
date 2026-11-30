package com.server.controller;

import com.server.dto.auth.UserResponse;
import com.server.security.JwtAuthFilter;
import com.server.security.UserPrincipal;
import com.server.service.AuthService;
import com.server.service.MediaService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/**
 * Profile photo (any signed-in user, for themselves — an account route) and the
 * selected firm's logo (its Owner only — a firm route). Every call returns the
 * refreshed profile, for the same firm, so the app can update the navbar at once.
 */
@RestController
@RequestMapping("/api/v1/media")
@RequiredArgsConstructor
public class MediaController {

    private final MediaService mediaService;
    private final AuthService authService;
    private final JwtAuthFilter jwtAuthFilter;

    /** The profile comes back for the tab's firm: the address's firm, or the X-Shop-Id one. */
    @PostMapping(value = "/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public UserResponse uploadAvatar(@AuthenticationPrincipal UserPrincipal principal,
                                     HttpServletRequest request,
                                     @RequestParam("file") MultipartFile file) {
        mediaService.setAvatar(principal.getUserId(), file);
        return authService.getProfile(principal.getUserId(), jwtAuthFilter.requestedFirm(request));
    }

    @DeleteMapping("/avatar")
    public UserResponse removeAvatar(@AuthenticationPrincipal UserPrincipal principal,
                                     HttpServletRequest request) {
        mediaService.removeAvatar(principal.getUserId());
        return authService.getProfile(principal.getUserId(), jwtAuthFilter.requestedFirm(request));
    }

    @PreAuthorize("hasRole('OWNER') and hasAuthority('SETTINGS_MANAGE')")
    @PostMapping(value = "/shop-logo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public UserResponse uploadShopLogo(@AuthenticationPrincipal UserPrincipal principal,
                                       @RequestParam("file") MultipartFile file) {
        mediaService.setShopLogo(principal.getShopId(), file);
        return authService.getProfile(principal.getUserId(), principal.getShopId());
    }

    @PreAuthorize("hasRole('OWNER') and hasAuthority('SETTINGS_MANAGE')")
    @DeleteMapping("/shop-logo")
    public UserResponse removeShopLogo(@AuthenticationPrincipal UserPrincipal principal) {
        mediaService.removeShopLogo(principal.getShopId());
        return authService.getProfile(principal.getUserId(), principal.getShopId());
    }
}
