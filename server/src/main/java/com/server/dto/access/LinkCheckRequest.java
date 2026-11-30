package com.server.dto.access;

import lombok.Data;

/** A one-time password link's token, to check before asking for the password. */
@Data
public class LinkCheckRequest {
    private String token;
}
