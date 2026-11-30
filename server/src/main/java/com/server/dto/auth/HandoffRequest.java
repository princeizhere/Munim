package com.server.dto.auth;

import lombok.Data;

/** {@code POST /auth/handoff}: the address to sign in on, {@code host[:port]}. */
@Data
public class HandoffRequest {
    private String target;
}
