package com.server.service;

import com.server.dto.firm.SubdomainCheck;
import com.server.exception.BadRequestException;
import com.server.model.Shop;
import com.server.repository.ShopRepository;
import com.server.security.AccessEvents;
import com.server.security.FirmHostsChangedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Firms' web addresses: which names are free, and setting a firm's.
 * <ul>
 *   <li>Only the Munim team sets one (owner's decision, 30 Oct 2026), typed in the admin
 *       console: when setting up a firm there, or later on the firm's page for a firm that
 *       has none yet. Owners never choose one; a firm they add has none until Munim sets it,
 *       and it can't be opened on an address of its own till then.</li>
 *   <li>Once set, nobody changes it: not the owner (since 29 Oct 2026), not the platform
 *       admin (since 30 Oct 2026).</li>
 *   <li>A firm removed before it ever started gives its name up at once. One that ran keeps it
 *       when removed, so its old links never open a new firm with the same name, until the firm
 *       is deleted 90 days later ({@link FirmClearing}).</li>
 * </ul>
 * The unique index on {@code shops.subdomain} is the backstop when two requests take one
 * name at the same moment. Never depends on the host resolver (which reads through
 * {@link SubdomainLookup}), so there are no bean cycles.
 */
@Service
@RequiredArgsConstructor
public class SubdomainService {

    private final ShopRepository shopRepository;
    private final AccessEvents accessEvents;
    private final ApplicationEventPublisher events;

    // ──────────────────────────────────────────────────────────── Checking ──

    /**
     * Why a normalized name can't be used, or null when it can. {@code shopId} is the
     * firm that wants it (its own name counts as free), or null for a new firm.
     */
    public String problemFor(String name, Long shopId) {
        String problem = SubdomainRules.formatProblem(name);
        if (problem != null) return problem;
        boolean taken = shopId == null ? shopRepository.existsBySubdomain(name)
                : shopRepository.existsBySubdomainAndIdNot(name, shopId);
        if (taken) return "\"" + name + "\" is already used by another firm. Try another.";
        return null;
    }

    /** The admin console's live check while a name is typed: whether it can be used. */
    @Transactional(readOnly = true)
    public SubdomainCheck check(String raw, Long shopId) {
        String name = SubdomainRules.normalize(raw);
        if (name.isEmpty()) return new SubdomainCheck("", false, "Enter a web address");
        String problem = problemFor(name, shopId);
        return new SubdomainCheck(name, problem == null, problem);
    }

    // ─────────────────────────────────────────────────────────── New firms ──

    /**
     * The web address the Munim team typed for a firm it's setting up, normalized: 400 when it
     * can't be used. Blank: none yet (it can be set later on the firm's page).
     */
    public String forNewFirm(String requested) {
        String name = SubdomainRules.normalize(requested);
        if (name.isEmpty()) return null;
        String problem = problemFor(name, null);
        if (problem != null) throw new BadRequestException(problem);
        return name;
    }

    /**
     * Saves a new firm with the web address it was given. If another request took the
     * same name a moment earlier, the unique index refuses this one.
     */
    public Shop saveNewFirm(Shop shop) {
        try {
            return shopRepository.saveAndFlush(shop);
        } catch (DataIntegrityViolationException e) {
            throw justTaken(shop.getSubdomain());
        }
    }

    // ───────────────────────────────────────────────── Firms without one ──

    /**
     * The Munim team gives a firm that has no web address yet its address (the caller holds the
     * firm's lock). From then on the firm opens there, and the address never changes.
     */
    @Transactional
    public void setFirst(Shop shop, String requested) {
        if (shop.getStatus() == Shop.Status.CLOSED) {
            throw new BadRequestException("This firm was removed.");
        }
        if (shop.getSubdomain() != null) {
            throw new BadRequestException("This firm already has a web address. A firm's web address can't be changed.");
        }
        String name = SubdomainRules.normalize(requested);
        String problem = problemFor(name, shop.getId());
        if (problem != null) throw new BadRequestException(problem);
        shop.setSubdomain(name);
        try {
            shopRepository.saveAndFlush(shop);
        } catch (DataIntegrityViolationException e) {
            throw justTaken(name);
        }
        // Every server forgets any "no firm at this address" it cached for the name.
        accessEvents.shopChanged(shop.getId());
        hostsChanged();
    }

    /** A firm removed before it ever started gives its name up at once: nobody used it. */
    public void release(Shop shop) {
        shop.setSubdomain(null);
        shopRepository.save(shop);
        hostsChanged();
    }

    /**
     * Tells this server's host lookups that names changed, once the change commits
     * (straight away outside a transaction). Other servers hear of it through the
     * {@code accessEvents.shopChanged} NOTIFY that callers send with it.
     */
    public void hostsChanged() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    events.publishEvent(new FirmHostsChangedEvent());
                }
            });
        } else {
            events.publishEvent(new FirmHostsChangedEvent());
        }
    }

    // ───────────────────────────────────────────────────────────── Helpers ──

    private static BadRequestException justTaken(String name) {
        return new BadRequestException("The web address \"" + name + "\" was just taken. Try another.");
    }
}
