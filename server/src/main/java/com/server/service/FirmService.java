package com.server.service;

import com.server.dto.firm.FirmDetailsRequest;
import com.server.exception.BadRequestException;
import com.server.model.ActivityAction;
import com.server.model.Shop;
import com.server.model.User;
import com.server.repository.ShopRepository;
import com.server.repository.UserRepository;
import com.server.security.AccessEvents;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;


/**
 * A new firm, made when someone signs up: added straight away, running at once with everything in
 * it (no plan, payment or approval). Each new firm gets its web address from its name
 * ({@link #addressFor}), so it opens at its own address where firms have one.
 */
@Service
@RequiredArgsConstructor
public class FirmService {

    /** At most this many firms per owner: enough for a trader's shops, and a stop for a script. */
    static final int MAX_FIRMS = 10;

    private final ShopRepository shopRepository;
    private final UserRepository userRepository;
    private final SubdomainService subdomainService;
    private final StockService stockService;
    private final ActivityService activity;
    private final AccessEvents accessEvents;

    @Transactional
    public Shop addFirm(Long ownerId, FirmDetailsRequest req) {
        User owner = userRepository.findByIdForUpdate(ownerId)
                .orElseThrow(() -> new BadRequestException("Your account wasn't found. Sign in again."));
        if (shopRepository.findOpenListByOwnerId(ownerId).size() >= MAX_FIRMS) {
            throw new BadRequestException("You can have at most " + MAX_FIRMS + " firms.");
        }
        Shop shop = subdomainService.saveNewFirm(Shop.builder()
                .name(req.getName().trim())
                .phone(blankToNull(req.getPhone()))
                .address(blankToNull(req.getAddress()))
                .gstNumber(blankToNull(req.getGstNumber()))
                .subdomain(addressFor(req.getName()))
                .owner(owner)
                .status(Shop.Status.ACTIVE)
                .build());
        stockService.defaultWarehouse(shop.getId());
        activity.record(shop.getId(), ActivityAction.FIRM_ADDED, "SHOP", shop.getId(), shop.getName());
        accessEvents.userChanged(ownerId);   // the owner's firm list changed
        return shop;
    }

    /**
     * A free web address from the firm's name: "Giriraj Agency" is giriraj-agency, then giriraj-agency-2
     * and on when taken; "firm" when the name gives too little (another script, say).
     */
    String addressFor(String firmName) {
        String base = SubdomainRules.fromName(firmName);
        if (base.isEmpty() || SubdomainRules.isReserved(base)) base = base.isEmpty() ? "firm" : base + "-firm";
        for (int n = 1; n < 1000; n++) {
            String name = n == 1 ? base : base + "-" + n;
            if (subdomainService.problemFor(name, null) == null) return name;
        }
        throw new BadRequestException("Couldn't find a free web address for this firm. Try another name.");
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }
}
