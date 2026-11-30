package com.server.service;

import com.server.model.Customer;
import com.server.model.Shop;
import com.server.model.WhatsAppConnection;
import com.server.model.WhatsAppContact;
import com.server.repository.ShopRepository;
import com.server.repository.WhatsAppConnectionRepository;
import com.server.repository.WhatsAppContactRepository;
import com.server.repository.WhatsAppOptOutRepository;
import com.server.whatsapp.WhatsAppSettings;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * What the WhatsApp services share: a firm's connected number and the token to call Meta with,
 * whether the firm may send (running, plan not ended), customers' numbers as Meta wants them, and
 * the 24-hour customer service window (Meta has no API for it: Munim keeps the time each customer
 * last messaged the firm's number, from the webhook).
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class WhatsAppAccounts {

    /** The window lasts 24 hours from the customer's last message; 10 minutes are kept back so a PDF never races its end. */
    public static final Duration WINDOW = Duration.ofHours(24).minusMinutes(10);

    private final WhatsAppSettings settings;
    private final WhatsAppConnectionRepository connections;
    private final WhatsAppContactRepository contacts;
    private final WhatsAppOptOutRepository optOuts;
    private final ShopRepository shopRepository;

    /**
     * The firm's number when it can send now: connected, and its mode still set up on this server
     * (live keys for its own number; the test number's keys, and the same test number, in test mode).
     */
    public Optional<WhatsAppConnection> connected(Long shopId) {
        if (!settings.enabled()) return Optional.empty();
        return connections.findByShopId(shopId).filter(WhatsAppConnection::isConnected).filter(this::usable);
    }

    /** The firm's row unless disconnected (connected, or waiting to be reconnected). */
    public Optional<WhatsAppConnection> current(Long shopId) {
        return connections.findByShopId(shopId).filter(c -> c.getStatus() != WhatsAppConnection.Status.DISCONNECTED);
    }

    /** Its mode is set up on this server now. */
    public boolean usable(WhatsAppConnection c) {
        if (c.getMode() == WhatsAppConnection.Mode.TEST) {
            return settings.testEnabled() && settings.testPhoneNumberId().equals(c.getPhoneNumberId());
        }
        return settings.liveEnabled();
    }

    /** The token to call Meta with for this number: the firm's business token, or the test number's. Null when none can be read. */
    public String token(WhatsAppConnection c) {
        if (c.getMode() == WhatsAppConnection.Mode.TEST) return settings.testToken();
        return settings.decrypt(c.getTokenEnc());
    }

    /** The firm is running. */
    public boolean firmOpen(Long shopId) {
        Shop shop = shopRepository.findById(shopId).orElse(null);
        return shop != null && shop.getStatus() == Shop.Status.ACTIVE;
    }

    /**
     * An Indian mobile number as Meta wants it: "+91" and the 10 digits. Without the plus, Meta puts
     * the business number's country code in front, which can reach the wrong person. Null for
     * anything that isn't an Indian mobile.
     */
    public static String e164(String phone) {
        String wa = WhatsAppService.waNumber(phone);
        return wa == null ? null : "+" + wa;
    }

    /** "+919876543210" → "+91 98765 43210", for people to read. */
    public static String pretty(String e164) {
        if (e164 == null || !e164.matches("\\+91\\d{10}")) return e164;
        return "+91 " + e164.substring(3, 8) + " " + e164.substring(8);
    }

    /**
     * The customer replied STOP, or their mobile did (to this firm, from any customer it was on, or
     * before they were added): nothing goes to them from the firm's number until a START.
     */
    public boolean stopped(Long shopId, Customer customer) {
        if (customer == null) return false;
        if (customer.getWhatsappStoppedAt() != null) return true;
        String wa = WhatsAppService.waNumber(customer.getPhone());
        return wa != null && optOuts.existsByShopIdAndWaNumber(shopId, wa);
    }

    /** The customer as a contact of this number: by their mobile, else by Meta's user id. */
    public Optional<WhatsAppContact> contact(WhatsAppConnection c, Customer customer) {
        String wa = customer != null ? WhatsAppService.waNumber(customer.getPhone()) : null;
        if (wa != null) {
            Optional<WhatsAppContact> byNumber = contacts.findByPhoneNumberIdAndContactKey(c.getPhoneNumberId(), wa);
            if (byNumber.isPresent()) return byNumber;
        }
        if (customer != null && customer.getWhatsappUserId() != null) {
            return contacts.findFirstByPhoneNumberIdAndUserId(c.getPhoneNumberId(), customer.getWhatsappUserId());
        }
        return Optional.empty();
    }

    /** The customer messaged the firm's number less than 24 hours ago (less the margin): a PDF can go free-form. */
    public boolean windowOpen(WhatsAppConnection c, Customer customer) {
        return contact(c, customer).map(WhatsAppContact::getLastInboundAt)
                .filter(at -> at.isAfter(Instant.now().minus(WINDOW)))
                .isPresent();
    }
}
