package com.server.dto.auth;

import lombok.AllArgsConstructor;
import lombok.Data;

/** A one-time sign-in code for another address, valid for a minute. */
@Data
@AllArgsConstructor
public class HandoffResponse {
    private String code;
}
