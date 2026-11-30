package com.server.security;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * The signed-in person for one request.
 * <p>
 * {@code shopId} and {@code role} are set only on firm routes, after
 * {@link JwtAuthFilter} has checked the selected firm: the firm this request
 * works in, and the person's role in it. On account routes both are null.
 */
@Getter
@AllArgsConstructor
public class UserPrincipal {
    private Long userId;
    private Long shopId;
    private String role;
    /** Owns at least one firm (any status). */
    private boolean owner;
}
