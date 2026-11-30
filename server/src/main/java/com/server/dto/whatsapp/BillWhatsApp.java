package com.server.dto.whatsapp;

import java.util.List;

/**
 * A bill's WhatsApp from the firm's number, for its panel (everyone who can see the bill).
 *
 * @param state      NOT_SET_UP (Munim's server has no WhatsApp keys), NOT_CONNECTED, CONNECTED or NEEDS_RECONNECT
 * @param test       the firm is on Meta's test number
 * @param canSend    "Send on WhatsApp" works for this bill now
 * @param cannotSend why not, in plain words (the panel then offers the trader's own WhatsApp)
 * @param stopped    the customer replied STOP: nothing goes to them from the firm's number until they reply START
 * @param to         the customer's number, "+91 98765 43210", or null
 * @param windowOpen the customer messaged the firm in the last 24 hours (the PDF goes in their chat)
 * @param autoSend   the firm sends bills automatically when saved
 * @param messages   every send of this bill, newest first
 * (No "Send my bills" QR code: bills don't print it, owner 22 Nov 2026; Settings → WhatsApp shows it.)
 */
public record BillWhatsApp(String state, boolean test, boolean canSend, String cannotSend, boolean stopped, String to,
                           boolean windowOpen, boolean autoSend, List<Message> messages) {

    /**
     * @param kind   DOCUMENT (in the chat) or TEMPLATE (the bill template), null until decided
     * @param status QUEUED, SENDING, SENT, DELIVERED, READ or FAILED
     * @param error  why it failed (or why it's waiting to be tried again), in plain words
     * @param by     who sent it by hand; null when automatic
     */
    public record Message(Long id, String kind, String trigger, boolean auto, String status, String to, String error,
                          Integer errorCode, String createdAt, String sentAt, String deliveredAt, String readAt,
                          String failedAt, String nextAttemptAt, String by, String pricingType) {}
}
