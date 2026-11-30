package com.server.dto.access;

import lombok.AllArgsConstructor;
import lombok.Data;

/** Whether a password link still works, and for whom (shown on the page). */
@Data
@AllArgsConstructor
public class LinkCheckResponse {
    private boolean valid;
    private String name;
    private String email;
    /** INVITE | RESET */
    private String purpose;
}
