package com.server.whatsapp;

import java.time.Duration;
import java.util.List;

/**
 * Meta's error codes in a trader's words, and what Munim does about each one: try again later,
 * switch to the bill template, pause the firm's sending, or give up and offer the old ways (send
 * from the trader's own WhatsApp, or print). From Meta's error-code page and
 * docs/research_notes/WhatsApp Cloud API implementation plan.
 */
public final class WhatsAppErrors {

    private WhatsAppErrors() {
    }

    /** What to do after a refused send. */
    public enum Next {
        /** Give up: the bill is shared by hand or printed. */
        GIVE_UP,
        /** Meta was busy or didn't answer: try again after {@link #retryDelay}. */
        RETRY,
        /** The 24-hour window had closed: send the bill template instead, at once. */
        USE_TEMPLATE
    }

    /**
     * How long sending stays paused for the firm after an account-level refusal, or null when it
     * doesn't pause. Only Meta's own codes pause: no answer, or one without a code, never does.
     */
    public static Duration pauseFor(int code) {
        return switch (code) {
            case 190, 0, 3, 10, 131005, 133010, 131045 -> Duration.ofDays(30); // until reconnected
            case 131042 -> Duration.ofHours(12);                              // payment method
            case 131031, 368, 130497 -> Duration.ofHours(24);                 // account restricted
            case 131048, 131064 -> Duration.ofHours(6);                       // quality / limit
            default -> code >= 200 && code <= 299 ? Duration.ofDays(30) : null;
        };
    }

    /** Whether the refusal means the connection itself is broken: the owner must reconnect. */
    public static boolean needsReconnect(int code) {
        return code == 190 || code == 0 || code == 3 || code == 10 || code == 131005 || code == 133010 || code == 131045
                || (code >= 200 && code <= 299);
    }

    public static Next next(int code) {
        return switch (code) {
            case 131047 -> Next.USE_TEMPLATE;
            case WhatsAppException.NO_ANSWER, 1, 2, 4, 80007, 130429, 131000, 131016, 131056, 131057, 133004 -> Next.RETRY;
            default -> Next.GIVE_UP;
        };
    }

    /**
     * How long before try {@code attempt} + 1 (attempt 1 was the first). Pair limit (131056, one
     * message every 6 s to a person): 4^x seconds, as Meta advises. Busy: 30 s, 2 min, 10 min.
     */
    public static Duration retryDelay(int code, int attempt) {
        if (code == 131056) return Duration.ofSeconds((long) Math.pow(4, Math.min(attempt + 1, 5)));
        List<Duration> steps = List.of(Duration.ofSeconds(30), Duration.ofMinutes(2), Duration.ofMinutes(10));
        return steps.get(Math.min(attempt - 1, steps.size() - 1));
    }

    /** Tries in all before giving up on a busy or silent Meta. */
    public static final int MAX_ATTEMPTS = 4;

    /** The refusal in plain words for the trader. */
    public static String plain(WhatsAppException e) {
        return plain(e.code());
    }

    /**
     * Munim's own words for Meta's code. Meta's own message is never shown or stored for the page
     * (owner, 12 Nov 2026): it can name accounts, ids and internals, so it stays in the log (GraphClient).
     */
    public static String plain(int code) {
        return switch (code) {
            case WhatsAppException.NO_ANSWER, 1, 2, 131000, 131016, 133004 ->
                    "WhatsApp didn't answer. Munim tries again in a few minutes.";
            case 4, 80007, 130429 -> "WhatsApp is busy right now. Munim tries again in a few minutes.";
            case 131056 -> "Too many messages to this customer in a short time. Munim tries again in a minute.";
            case 131057 -> "Your WhatsApp account is under maintenance. Munim tries again in a few minutes.";
            case 131026 -> "This customer can't get WhatsApp messages: the number isn't on WhatsApp, or their app is old "
                    + "or hasn't accepted WhatsApp's terms. Send it from your own WhatsApp or print it.";
            case 131047 -> "More than 24 hours since the customer last messaged you, so the bill went with the bill template.";
            case 131049 -> "WhatsApp held this message back for now. Try again tomorrow, or send it from your own WhatsApp.";
            case 131050 -> "This customer has stopped messages from businesses on WhatsApp.";
            case 130403 -> "You have blocked this customer on WhatsApp. Unblock them to send bills.";
            case 131042 -> "WhatsApp needs a payment method for your number. Add one in Meta: WhatsApp Manager → Payment settings "
                    + "(choose INR), then send again.";
            case 131048 -> "WhatsApp has limited your number because customers blocked or reported it. Check its quality in "
                    + "WhatsApp Manager. Bills can still be sent from your own WhatsApp.";
            case 131064 -> "WhatsApp has limited how many customers your number can message today. Send this one from your "
                    + "own WhatsApp, or try again tomorrow.";
            case 131031, 368, 130497 -> "Meta has restricted your WhatsApp account. Check Account quality in WhatsApp Manager.";
            case 132001 -> "The bill template isn't approved by Meta yet. It usually takes a few minutes, at most 24 hours.";
            case 132000, 132012, 132018, 132005, 131008, 131009, 100 ->
                    "WhatsApp didn't accept the bill's details (Munim's side). Send it from your own WhatsApp for now.";
            case 132007 -> "Meta refused the bill template's wording. The Munim team will fix it.";
            case 132015 -> "WhatsApp has paused the bill template for a few hours. Send this one from your own WhatsApp.";
            case 132016 -> "WhatsApp has switched the bill template off. The Munim team will make a new one.";
            case 133010, 131045 -> "Your WhatsApp number isn't registered for sending. Reconnect it in Settings → WhatsApp.";
            case 190 -> "Munim's access to your WhatsApp number has ended. Reconnect it in Settings → WhatsApp.";
            case 0, 3, 10, 131005 -> "Munim no longer has permission to send from your number. Reconnect it in Settings → WhatsApp.";
            case WhatsAppException.NOT_SET_UP ->
                    "WhatsApp isn't fully set up on Munim's server. The Munim team will fix it; send this one from your own WhatsApp.";
            case 131030 -> "In test mode WhatsApp sends only to the numbers added as recipients in Meta's app dashboard "
                    + "(up to 5). Add this customer's number there, or use your own.";
            case 131021 -> "This customer's number is your own WhatsApp number.";
            case 131051 -> "WhatsApp doesn't take this kind of message.";
            case 131053 -> "WhatsApp couldn't take the bill's PDF. Try again.";
            case 133005 -> "That two-step verification PIN is wrong. Type the 6-digit PIN set on this number and connect again.";
            case 133006 -> "The number has to be verified first. Finish verifying it in WhatsApp Manager, then connect again.";
            case 133008, 133009 -> "Too many PIN tries. Wait a while, then connect again.";
            case 133015 -> "This number was deleted a moment ago. Wait 5 minutes and connect again.";
            case 133016 -> "This number has been registered too many times (10 in 72 hours). Wait 3 days, then connect again.";
            case 2388019 -> "The WhatsApp account has too many templates. Delete unused ones in WhatsApp Manager.";
            default -> {
                if (code >= 200 && code <= 299) {
                    yield "Munim no longer has permission to send from your number. Reconnect it in Settings → WhatsApp.";
                }
                yield "WhatsApp couldn't do this" + (code > 0 ? " (code " + code + ")" : "")
                        + ". Try again later, or send it from your own WhatsApp.";
            }
        };
    }
}
