package com.server.dto.people;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * Someone who works for the owner, with the firms they may open: all of them for the owner, the
 * ones the caller manages for a Manager.
 */
@Data
@AllArgsConstructor
@Builder
public class PersonResponse {
    private Long id;
    private String name;
    private String email;
    private String phone;
    private String avatarUrl;
    @JsonProperty("isActive")
    private boolean isActive;
    private String createdAt;
    private List<Firm> firms;
    /**
     * Seen by a Manager: they also work in a firm the Manager doesn't manage (not listed in
     * {@link #firms}), so their sign-in, password and photo are the Owner's to change.
     */
    private boolean worksElsewhere;

    @Data
    @AllArgsConstructor
    @Builder
    public static class Firm {
        private Long shopId;
        private String shopName;
        /** OWNER (another owner), a built-in role, or CUSTOM. */
        private String role;
        /** With CUSTOM: which own role, and its name. */
        private Long customRoleId;
        private String roleName;
    }
}
