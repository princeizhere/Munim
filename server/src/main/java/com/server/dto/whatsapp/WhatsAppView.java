package com.server.dto.whatsapp;

/**
 * Settings → WhatsApp (Owner), and the firm's WhatsApp card in the admin console.
 *
 * @param available     WhatsApp sending is set up on this server (live keys or Meta's test number)
 * @param liveAvailable owners can connect their own number (Embedded Signup)
 * @param testAvailable Meta's test number can be used (by one firm at a time)
 * @param testUsedBy    the test number is taken by another firm: "another firm" for an owner (never its name),
 *                      the firm's name in the admin console; null when it's free
 * @param webhooks      webhooks are set up: without them no delivery status or customer message arrives
 * @param signup        what the browser's Facebook SDK opens Embedded Signup with; null when live is off
 * @param connection    the firm's number, or null when none is connected
 * @param usage         this month's messages (India time)
 */
public record WhatsAppView(boolean available, boolean liveAvailable, boolean testAvailable, String testUsedBy,
                           boolean webhooks, Signup signup, Connection connection, Usage usage) {

    public record Signup(String appId, String configId, String graphVersion, String solutionId) {}

    /**
     * @param mode       LIVE (the firm's own number) or TEST (Meta's test number)
     * @param status     CONNECTED or NEEDS_RECONNECT
     * @param limit      Meta's messaging limit in words ("250 customers a day"), or null when not known
     * @param verified   whether the limit is past the unverified 250 (verifying the business raises it)
     * @param qrImage    the "Send my bills" QR code as a data: URL, or null
     * @param pin        the number's two-step verification PIN Munim set (own number only; Owner only)
     */
    public record Connection(String mode, String status, String displayNumber, String verifiedName, String qualityRating,
                             String numberStatus, String nameStatus, String limit, boolean verified, boolean coexistence,
                             String templateName, String templateStatus, String templateCategory, String templateReason,
                             String qrLink, String qrImage, boolean autoSend, String pausedUntil, String pausedReason,
                             String problem, String connectedAt, String connectedByName, String pin) {}

    /**
     * @param freeForm         PDFs sent in the customer's chat (inside the 24-hour window)
     * @param template         bills sent with the bill template (charged by Meta)
     * @param failed           sends that failed
     * @param delivered        delivered or read
     * @param charged          Meta's status said "regular" (charged)
     * @param freeFormOnNumber free-form messages from this number this month: Meta's first 1,000 a month are free
     */
    public record Usage(long freeForm, long template, long failed, long delivered, long charged, long freeFormOnNumber) {}
}
