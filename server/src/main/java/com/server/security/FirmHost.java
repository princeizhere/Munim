package com.server.security;

/**
 * A request's host, classified by {@link FirmHostResolver}.
 *
 * @param subdomain the label ({@code giriraj-agency}), for FIRM; otherwise null
 * @param shopId    the firm, for FIRM; otherwise null
 */
public record FirmHost(HostKind kind, String subdomain, Long shopId) {

    public boolean isFirm() {
        return kind == HostKind.FIRM;
    }

    static FirmHost of(HostKind kind) {
        return new FirmHost(kind, null, null);
    }
}
