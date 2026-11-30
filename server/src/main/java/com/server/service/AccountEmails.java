package com.server.service;

import com.server.dto.access.LoginLinkResponse;
import com.server.util.BusinessZone;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;
import software.amazon.awssdk.services.sesv2.model.MessageRejectedException;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * The email a new owner gets when the Munim team sets up their account (15 Nov 2026; redesigned 20 Nov
 * 2026): "Set your password to start using Munim", with their one-time link. Nobody at Munim sets an
 * owner's password (owner, 20 Nov 2026), so there's no other kind. Setting it signs them in.
 * Sent after the account is saved, so a failed email never undoes the set-up: the result goes
 * back on the link ({@code emailedTo} or {@code emailError}) and the console still shows the link
 * to copy or send on WhatsApp. With email off, nothing is set and the console works as before.
 * An address SES can't reach (EmailBounces) isn't emailed: the console says so instead.
 * <p>
 * Also the Contact us form's 6-digit code ({@link #sendCode}, 22 Nov 2026), in the same layout.
 */
@Slf4j
@Service
public class AccountEmails {

    private static final DateTimeFormatter UNTIL =
            DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a", Locale.ENGLISH).withZone(BusinessZone.ZONE);

    private final EmailService email;
    private final EmailBounces bounces;
    private final String siteUrl;
    /** The WhatsApp number for help (the site's support number, client/src/lib/contact.ts), digits only. */
    private final String helpWhatsApp;

    public AccountEmails(EmailService email, EmailBounces bounces,
                         @Value("${app.email.site-url:}") String siteUrl,
                         @Value("${app.hosts.base-domain:}") String baseDomain,
                         @Value("${app.email.help-whatsapp:917898229856}") String helpWhatsApp) {
        this.email = email;
        this.bounces = bounces;
        this.helpWhatsApp = helpWhatsApp == null ? "" : helpWhatsApp.replaceAll("\\D", "");
        String domain = baseDomain == null ? "" : baseDomain.trim();
        String site = siteUrl == null ? "" : siteUrl.trim();
        if (site.isEmpty() && !domain.isEmpty()) site = "https://" + domain;
        this.siteUrl = site.replaceAll("/+$", "");
    }

    /** Emails the owner about their new account, and notes on {@code link} how it went. */
    public void accountReady(LoginLinkResponse link) {
        if (link == null || !email.enabled()) return;
        if (siteUrl.isEmpty()) {
            link.setEmailError("Munim's web address isn't set (EMAIL_SITE_URL)");
            return;
        }
        String to = link.getEmail();
        // Every new owner gets a one-time link (owner, 20 Nov 2026); none, nothing to send.
        if (to == null || to.isBlank() || link.getToken() == null) return;
        // SES would drop it without a word (owner, 22 Nov 2026): say so, so the link goes on WhatsApp instead.
        if (bounces.unreachable(to)) {
            link.setEmailError("emails to this address bounce (the mailbox doesn't exist or refused our email)");
            return;
        }
        try {
            Message m = invite(link);
            email.send(to, m.subject(), m.text(), m.html());
            link.setEmailedTo(to);
        } catch (MessageRejectedException e) {
            log.warn("Account email to user {} refused by SES: {}", link.getUserId(), e.getMessage());
            link.setEmailError("the email service refused it");
        } catch (RuntimeException e) {
            log.warn("Account email to user {} failed: {}", link.getUserId(), e.toString());
            link.setEmailError("the email service couldn't be reached");
        }
    }

    private record Message(String subject, String text, String html) {}

    /**
     * The Contact us form's 6-digit code (owner, 22 Nov 2026), with the code in the subject so it shows
     * in the phone's notification. Throws when SES refuses it or can't be reached.
     */
    public void sendCode(String to, String code) {
        if (siteUrl.isEmpty()) throw new IllegalStateException("Munim's web address isn't set (EMAIL_SITE_URL)");
        String site = stripScheme(siteUrl);
        String subject = code + " is your Munim code";
        String text = "Your Munim code is " + code + "\n\n"
                + "Type it in the Contact us form on " + site + " to confirm your email. It works for 10 minutes.\n\n"
                + "Didn't ask for this? Someone may have typed your email by mistake. You can ignore this email.\n\n"
                + "— Munim\n(This is an automatic email; replies aren't read.)";
        String html = page(code + " is your code. It works for 10 minutes.",
                null,
                "Your Munim code",
                "Type this code in the Contact us form on " + link(siteUrl, site) + " to confirm your email.",
                "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"margin:28px 0 12px\"><tr>"
                        + "<td style=\"background:#f7f5f1;border:1px solid #e7e3da;border-radius:12px;padding:14px 26px;font-size:32px;"
                        + "line-height:40px;font-weight:800;letter-spacing:8px;color:" + INK + ";font-family:" + FONT + "\">" + esc(code)
                        + "</td></tr></table>"
                        + note("It works for <b style=\"color:#29261b\">10 minutes</b>. Never share it with anyone who calls you."),
                "Didn't ask for this? Someone may have typed your email by mistake. You can ignore this email.",
                "You're getting this email because this address was typed into the Contact us form on " + esc(site) + ".");
        email.send(to, subject, text, html);
    }

    /**
     * "Set your password" (owner, 20 Nov 2026): what to do in three steps. Setting the password signs
     * them in at once (SetPasswordPage), and later sign-ins work from munim.example.com, so no firm address.
     */
    private Message invite(LoginLinkResponse link) {
        String url = siteUrl + "/set-password#token=" + URLEncoder.encode(link.getToken(), StandardCharsets.UTF_8);
        String until = link.getExpiresAt() != null ? UNTIL.format(Instant.parse(link.getExpiresAt()))
                .replace("AM", "am").replace("PM", "pm") : null;
        String shop = shopName(link);
        String opens = shop != null ? shop : "your firm";
        String subject = "Set your password to start using Munim";
        String site = stripScheme(siteUrl);

        StringBuilder text = new StringBuilder()
                .append("Namaste ").append(firstName(link)).append(",\n\n")
                .append("Your Munim account").append(firmPart(link)).append(" is ready. Set a password and you're in:\n\n")
                .append(url).append("\n")
                .append("(works once").append(until != null ? ", until " + until : "").append(")\n\n")
                .append("What to do:\n")
                .append("1. Open the link above and choose a password.\n")
                .append("2. That's it: you're signed in straight away and ").append(opens).append(" opens.\n")
                .append("3. Next time, sign in at ").append(site).append(" with ").append(link.getEmail()).append(" and your password.\n\n")
                .append("Link not working or expired? Message us on WhatsApp for a new one: ").append(helpUrl()).append("\n\n")
                .append("Didn't expect this email? You can ignore it; nothing happens until a password is set.\n\n")
                .append("— Munim\n(This is an automatic email; replies aren't read.)");

        String html = page(
                "Set your password and you're in" + (shop != null ? " at " + shop : "") + ". The link works once.",
                shop,
                "Set your password to start using Munim",
                "Namaste " + esc(firstName(link)) + ", your Munim account" + esc(firmPart(link)) + " is ready. Set a password and you're in.",
                button(url, "Set my password")
                        + note("This link works once" + (until != null ? ", until <b style=\"color:#29261b\">" + esc(until) + "</b>" : "") + ".")
                        + heading("What to do")
                        + steps(
                                "Tap <b>Set my password</b> above and choose a password.",
                                "That's it: you're <b>signed in straight away</b> and " + esc(opens) + " opens.",
                                "Next time, sign in at " + link(siteUrl + "/login", site) + " with <b>" + esc(link.getEmail()) + "</b> and your password.")
                        + panel("<b style=\"color:#29261b\">Link not working or expired?</b> " + link(helpUrl(), "Message us on WhatsApp")
                                + " and we'll send a new one.")
                        + fallback(url),
                "Didn't expect this email? You can ignore it; nothing happens until a password is set.",
                "You're getting this email because a Munim account was set up for this address.");
        return new Message(subject, text.toString(), html);
    }

    private static String shopName(LoginLinkResponse link) {
        String s = link.getShopName();
        return s == null || s.isBlank() ? null : s.trim();
    }

    private String helpUrl() {
        return "https://wa.me/" + helpWhatsApp;
    }

    private static String firstName(LoginLinkResponse link) {
        String n = link.getName() == null ? "" : link.getName().trim();
        return n.isEmpty() ? "there" : n.split("\\s+")[0];
    }

    private static String firmPart(LoginLinkResponse link) {
        String s = link.getShopName();
        return s == null || s.isBlank() ? "" : " for " + s.trim();
    }

    private static String stripScheme(String url) {
        return url.replaceFirst("^https?://", "");
    }

    private static String esc(String s) {
        return s == null ? "" : HtmlUtils.htmlEscape(s);
    }

    // ---- Layout (20 Nov 2026), in the way big companies' account emails are built: tables and inline
    // styles only (Gmail, Outlook and phone mail apps), a 600px column on a grey page, the logo above a
    // white card, one heading, one button (rounded in Outlook too, through VML), muted notes, and a
    // footer with who sent it and why. A hidden preview line for the inbox; light colours only.

    private static final String FONT = "-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,'Helvetica Neue',Arial,sans-serif";
    private static final String INK = "#29261b";
    private static final String MUTED = "#6b6459";
    private static final String ACCENT = "#d97757";

    private static String link(String url, String label) {
        return "<a href=\"" + esc(url) + "\" style=\"color:" + ACCENT + ";font-weight:600;text-decoration:none\">" + esc(label) + "</a>";
    }

    private static String button(String url, String label) {
        String u = esc(url);
        String l = esc(label);
        return "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"margin:28px 0 12px\"><tr><td>"
                + "<!--[if mso]><v:roundrect xmlns:v=\"urn:schemas-microsoft-com:vml\" xmlns:w=\"urn:schemas-microsoft-com:office:word\" href=\""
                + u + "\" style=\"height:48px;v-text-anchor:middle;width:220px\" arcsize=\"18%\" stroke=\"f\" fillcolor=\"" + ACCENT + "\">"
                + "<w:anchorlock/><center style=\"color:#ffffff;font-family:Arial,sans-serif;font-size:16px;font-weight:bold\">" + l
                + "</center></v:roundrect><![endif]-->"
                + "<!--[if !mso]><!--><a href=\"" + u + "\" class=\"btn\" style=\"display:inline-block;background:" + ACCENT + ";color:#ffffff;"
                + "font-family:" + FONT + ";font-size:16px;font-weight:600;line-height:48px;text-align:center;text-decoration:none;"
                + "padding:0 32px;border-radius:9px;-webkit-text-size-adjust:none\">" + l + "</a><!--<![endif]-->"
                + "</td></tr></table>";
    }

    private static String note(String html) {
        return "<p style=\"margin:0 0 8px;font-size:13px;line-height:20px;color:" + MUTED + "\">" + html + "</p>";
    }

    private static String heading(String text) {
        return "<p style=\"margin:28px 0 12px;font-size:12px;line-height:16px;font-weight:700;letter-spacing:0.06em;"
                + "text-transform:uppercase;color:" + INK + "\">" + esc(text) + "</p>";
    }

    private static String steps(String... items) {
        StringBuilder b = new StringBuilder("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\">");
        for (int i = 0; i < items.length; i++) {
            b.append("<tr><td width=\"34\" valign=\"top\" style=\"padding:0 0 14px\">")
                    .append("<div style=\"width:24px;height:24px;line-height:24px;border-radius:12px;background:#f6dfd2;color:").append(ACCENT)
                    .append(";font-size:12px;font-weight:700;text-align:center\">").append(i + 1).append("</div></td>")
                    .append("<td valign=\"top\" style=\"padding:2px 0 14px;font-size:15px;line-height:22px;color:").append(INK).append("\">")
                    .append(items[i]).append("</td></tr>");
        }
        return b.append("</table>").toString();
    }

    private static String panel(String html) {
        return "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"margin:20px 0 0\">"
                + "<tr><td style=\"background:#f7f5f1;border-radius:10px;padding:14px 16px;font-size:13px;line-height:20px;color:" + MUTED + "\">"
                + html + "</td></tr></table>";
    }

    /** The button's address in plain text, for a mail app that doesn't show buttons. */
    private static String fallback(String url) {
        return "<p style=\"margin:20px 0 0;font-size:12px;line-height:18px;color:#9a9284\">If the button doesn't work, copy this link into "
                + "your browser:<br><a href=\"" + esc(url) + "\" style=\"color:#9a9284;word-break:break-all\">" + esc(url) + "</a></p>";
    }

    /**
     * The whole email: a hidden inbox preview line, Munim's logo, a card with the firm's name (when
     * there is one), the heading, the opening line and the content, a closing line, and the footer.
     */
    private String page(String preview, String eyebrow, String title, String intro, String content, String closing, String why) {
        String logo = siteUrl + "/apple-touch-icon.png";
        return "<!doctype html><html lang=\"en\" xmlns:v=\"urn:schemas-microsoft-com:vml\"><head>"
                + "<meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"x-apple-disable-message-reformatting\"><meta name=\"color-scheme\" content=\"light\">"
                + "<meta name=\"supported-color-schemes\" content=\"light\"><title>" + esc(title) + "</title>"
                + "<style>@media (max-width:620px){.card{padding:28px 22px!important}.btn{display:block!important}"
                + ".h1{font-size:22px!important;line-height:30px!important}}</style></head>"
                + "<body style=\"margin:0;padding:0;background:#f3f1ec;-webkit-text-size-adjust:100%\">"
                + "<div style=\"display:none;max-height:0;overflow:hidden;opacity:0;color:#f3f1ec;font-size:1px;line-height:1px\">"
                + esc(preview) + "&#8199;&#65279;&#847;&#8199;&#65279;&#847;&#8199;&#65279;&#847;&#8199;&#65279;&#847;</div>"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"background:#f3f1ec\">"
                + "<tr><td align=\"center\" style=\"padding:32px 12px 40px\">"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"max-width:600px;font-family:" + FONT + "\">"
                // Logo
                + "<tr><td style=\"padding:0 4px 20px\"><table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>"
                + "<td><img src=\"" + esc(logo) + "\" width=\"36\" height=\"36\" alt=\"\" style=\"display:block;border:0;border-radius:9px\"></td>"
                + "<td style=\"padding-left:10px;font-size:20px;line-height:36px;font-weight:800;color:" + INK + "\">Munim</td>"
                + "</tr></table></td></tr>"
                // Card
                + "<tr><td class=\"card\" style=\"background:#ffffff;border:1px solid #e7e3da;border-radius:14px;padding:40px\">"
                + (eyebrow != null ? "<p style=\"margin:0 0 8px;font-size:12px;line-height:16px;font-weight:700;letter-spacing:0.06em;"
                        + "text-transform:uppercase;color:" + ACCENT + "\">" + esc(eyebrow) + "</p>" : "")
                + "<h1 class=\"h1\" style=\"margin:0 0 12px;font-size:24px;line-height:32px;font-weight:800;color:" + INK + "\">" + esc(title) + "</h1>"
                + "<p style=\"margin:0;font-size:16px;line-height:24px;color:#4a4637\">" + intro + "</p>"
                + content
                + "<p style=\"margin:28px 0 0;padding-top:20px;border-top:1px solid #ece9e2;font-size:13px;line-height:20px;color:" + MUTED + "\">"
                + esc(closing) + "</p>"
                + "</td></tr>"
                // Footer
                + "<tr><td align=\"center\" style=\"padding:24px 16px 0;font-size:12px;line-height:18px;color:#9a9284\">"
                + why + "<br>"
                + "This is an automatic email; replies aren't read. Need help? " + link(helpUrl(), "WhatsApp us") + ".<br><br>"
                + "<b style=\"color:#797562\">Munim</b> · Voice billing for wholesale traders · Bengaluru, India<br>"
                + "<a href=\"" + esc(siteUrl) + "\" style=\"color:#9a9284;text-decoration:underline\">" + esc(stripScheme(siteUrl)) + "</a>"
                + "</td></tr>"
                + "</table></td></tr></table></body></html>";
    }
}
