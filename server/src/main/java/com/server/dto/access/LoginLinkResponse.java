package com.server.dto.access;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;

/**
 * A one-time link for an owner to choose their password. Only the token is
 * returned; the console builds the full link on its own address.
 */
@Data
@AllArgsConstructor
@Builder
public class LoginLinkResponse {
    private Long userId;
    private String name;
    private String email;
    private String phone;
    private String token;
    private String expiresAt;
    /** The firm it was made for, when there is one. */
    private Long shopId;
    private String shopName;
    /** That firm's web address label, to share with the owner. */
    private String shopSubdomain;
    /** The address the account email went to (AccountEmails); null when none was sent. */
    private String emailedTo;
    /** Why the account email couldn't be sent; null when it was, or when email is off. */
    private String emailError;
}
