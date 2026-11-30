package com.server.security;

/**
 * Published in-process, after commit, when a firm's web address was given, changed
 * or released, or anything else about a firm changed ({@link AccessEvents#shopChanged}),
 * so this server's host lookups drop what they cached. Other servers hear of it through
 * the access NOTIFY ({@code s:<shopId>}) sent with every such change.
 */
public record FirmHostsChangedEvent() {}
