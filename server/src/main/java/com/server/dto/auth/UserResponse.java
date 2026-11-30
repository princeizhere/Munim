package com.server.dto.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * The signed-in person ({@code /auth/me}, login, and every profile refresh).
 * <p>
 * Account fields are the same in every tab. {@code selectedFirm} is the firm
 * this answer was made for: the requested one if it can be opened, otherwise
 * the default ({@code selectionRejected} then says so).
 */
@Data
@AllArgsConstructor
@Builder
public class UserResponse {
    private Long id;
    private String name;
    private String email;
    private String phone;
    private String avatarUrl;

    /**
     * PLATFORM_ADMIN for the platform admin; STAFF_MANAGE for anyone who owns a firm or is a Manager in one they can open.
     */
    private List<String> accountPermissions;
    @JsonProperty("isOwner")
    private boolean isOwner;
    private Features features;
    /** Every firm the person can reach (closed ones left out). */
    private List<FirmAccessResponse> firms;
    private SelectedFirm selectedFirm;
    private boolean selectionRejected;
    /** The last firm the person opened (offered first after signing in, and on the app's own host), or null. */
    private Long lastShopId;

    @Data
    @AllArgsConstructor
    @Builder
    public static class SelectedFirm {
        private Long id;
        private String name;
        private String address;
        private String phone;
        private String gstNumber;
        private String logoUrl;
        /** Terms printed at the foot of every bill, or null. */
        private String billTerms;
        /** Bills round to the nearest rupee (Settings; on by default). */
        private boolean roundOffBills;
        /** Bills don't check stock: 0 or less can be billed, and stock may go below 0 (Settings; off by default). */
        private boolean billWithoutStock;
        /** Web address label (giriraj-agency), or null until it has one. */
        private String subdomain;
        private String role;
        /** An own role's name (role CUSTOM); null otherwise. */
        private String roleName;
        /** With OWNER: whether they made the firm (FirmAccessResponse#mainOwner); null otherwise. */
        private Boolean mainOwner;
        private List<String> permissions;
    }

    @Data
    @AllArgsConstructor
    @Builder
    public static class Features {
        /**
         * WhatsApp bills from the firm's own number are set up on this server (live keys or Meta's test
         * number). Off: the app shows nothing about it (no Settings section, no bill or admin card).
         */
        private boolean whatsapp;
    }
}
