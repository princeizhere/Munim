package com.server.dto.auth;

import com.server.dto.host.HostInfoResponse;

/**
 * {@code GET /api/v1/auth/session}: the page's address ({@code GET /public/host}'s answer) and the
 * signed-in person ({@code GET /auth/me}'s answer; null when nobody is signed in), in one answer.
 */
public record SessionResponse(HostInfoResponse host, UserResponse me) {}
