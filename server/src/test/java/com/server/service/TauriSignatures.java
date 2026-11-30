package com.server.service;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Update signatures in the form Tauri's signer writes them (its {@code .sig} file: base64 of minisign's
 * four lines), with made-up bytes. The server only checks the form; the real signer and the app's own
 * check are tried end to end outside the tests (a throwaway key, never in the repo).
 */
public final class TauriSignatures {

    /**
     * A real {@code .sig} file, as {@code cargo tauri signer sign} (tauri-cli 2.11.1) wrote it for a test file
     * with a throwaway key: no version in its trusted comment.
     */
    public static final String REAL = "dW50cnVzdGVkIGNvbW1lbnQ6IHNpZ25hdHVyZSBmcm9tIHRhdXJpIHNlY3JldCBrZXkKUlVSYlJqaHpUbzNFNENpYkpYRVBnZmFjQllrZWNYTmJ4Y2xzcms5RWw2NUhNL25UaUg2Z0xsSnAxUzFjSElJR3AxSG1iRW4wbG1ZT3ppZnFrVTA3Q01pK2NPQ1MrdXFlc2dBPQp0cnVzdGVkIGNvbW1lbnQ6IHRpbWVzdGFtcDoxNzkzNjA3NDE5CWZpbGU6R2FsbGEuYXBwLnRhci5nego5cFRJRVZPTFQzajdIeS9QcnI2UTFQejR3dExCWStRV3RtcXhJbjlnTUdKZ0NrN1pCcDF6cnB2OURGUFI1V2NpdEVVTDZXcTQwMmRmcDJCSHU1VGtDdz09Cg==";

    private TauriSignatures() {}

    /** A signature for {@code file}, as the signer writes it; with {@code version:} in it when {@code version} isn't null (newer signers). */
    public static String of(String file, String version) {
        return lines("timestamp:1793607419\tfile:" + file + (version != null ? "\tversion:" + version : ""));
    }

    /** A signature whose trusted comment (after {@code "trusted comment: "}) is {@code trustedComment}. */
    public static String lines(String trustedComment) {
        return encode("untrusted comment: signature from tauri secret key\n" + b64(bytes(74, "ED")) + "\ntrusted comment: "
                + trustedComment + "\n" + b64(bytes(64, "")) + "\n");
    }

    /** Base64 of {@code text}, as the .sig file holds minisign's text. */
    public static String encode(String text) {
        return b64(text.getBytes(StandardCharsets.UTF_8));
    }

    public static String b64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    /** {@code n} random bytes, the first ones {@code start}. */
    public static byte[] bytes(int n, String start) {
        byte[] b = new byte[n];
        ThreadLocalRandom.current().nextBytes(b);
        byte[] s = start.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(s, 0, b, 0, s.length);
        return b;
    }
}
