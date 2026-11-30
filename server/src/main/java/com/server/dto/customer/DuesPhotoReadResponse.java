package com.server.dto.customer;

import java.math.BigDecimal;
import java.util.List;

/**
 * What Import Dues read from the photos, nothing saved yet: every line, matched to a customer of
 * the firm where that was certain (by mobile, or by name), with close spellings as suggestions
 * where it wasn't. The review screen shows these before anything is saved.
 */
public record DuesPhotoReadResponse(List<Photo> photos, List<Line> lines) {

    /** One photo: how many lines came from it, or why it couldn't be read. */
    public record Photo(int index, String name, int lines, String error) {}

    /**
     * Line {@code line} (from 1) of photo {@code photo} (from 0). {@code writtenRef} is the bill
     * number written on the paper (a note: Munim numbers each opening due itself). {@code readable}
     * is false when the model couldn't make out a name and an amount; {@code text} then holds what
     * it saw. {@code matchedBy} is MOBILE or NAME, or null when no customer was certain
     * ({@code suggestions} may still offer some); the matched customer's name and phone come with it
     * (the review screen never reads the firm's whole customer list). {@code alreadyThere}: an earlier import saved
     * this bill already, as opening due {@code alreadyAs} (its number), for {@code alreadyAmount}
     * (another amount than this line's when the same written bill was read another way).
     * {@code markedPaid}: the paper shows it paid (a tick, "जमा"), in full or in part: never ready
     * to save, the owner checks what is still owed first. {@code own}: the firm's own Customers columns
     * written on the line, by column key, each a value that fits its column (owner, 22 Nov 2026); empty for none.
     */
    public record Line(int photo, int line, String name, String nameInEnglish, String mobile, String writtenRef, String date,
                       String dateText, BigDecimal amount, boolean readable, String text, Long customerId,
                       String customerName, String customerPhone, String matchedBy, boolean alreadyThere, String alreadyAs,
                       BigDecimal alreadyAmount, List<Suggestion> suggestions, boolean markedPaid,
                       java.util.Map<String, String> own) {}

    public record Suggestion(Long id, String name, String phone, String city) {}
}
