package com.server.security;

/** What a request's host is, under the configured base domain (see {@link FirmHostResolver}). */
public enum HostKind {
    /** No base domain configured: one host, the firm chosen per tab (as before). */
    OFF,
    /** The base domain itself: the marketing site, and the sign-in for everyone ({@code /login}). */
    APEX,
    /** {@code www.}: the marketing site too (its sign-in is the base address's). */
    WWW,
    /** {@code app.}: the firm chooser and the person's own pages (Staff). */
    APP,
    /** {@code admin.}: the platform admin console. */
    ADMIN,
    /** {@code api.}: a split API host; answers like the app host. */
    API,
    /** A firm's own web address. */
    FIRM,
    /** Under the base domain but no firm there: unknown, reserved, or more than one label deep. */
    UNKNOWN,
    /** Outside the base domain (an IP, localhost, a load balancer's name): one host, as before. */
    FOREIGN
}
