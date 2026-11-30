package com.server.security;

/**
 * Published (in-process) after the cache applied an access announcement, so
 * long-lived connections such as the voice socket can re-check themselves.
 *
 * @param payload {@code u:<userId>}, {@code s:<shopId>}, {@code all}, or {@code x:<sid>} for a
 *                session ended by signing out (see SessionRevocations)
 */
public record AccessChangedEvent(String payload) {}
