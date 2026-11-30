package com.server.dto.firm;

/**
 * Whether a web address can be used, for the admin console's live check while it's typed.
 *
 * @param name    the normalized name checked
 * @param problem why it can't be used, or null
 */
public record SubdomainCheck(String name, boolean available, String problem) {}
