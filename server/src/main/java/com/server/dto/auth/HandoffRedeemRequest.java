package com.server.dto.auth;

import lombok.Data;

/** {@code POST /auth/handoff/redeem}: the code from {@code POST /auth/handoff}. */
@Data
public class HandoffRedeemRequest {
    private String code;
}
