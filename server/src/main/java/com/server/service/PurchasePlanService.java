package com.server.service;

import com.server.dto.purchaseplan.PurchasePlanRequest;
import com.server.dto.purchaseplan.PurchasePlanResponse;
import com.server.exception.BadRequestException;
import com.server.exception.ResourceNotFoundException;
import com.server.model.*;
import com.server.repository.ProductRepository;
import com.server.repository.PurchasePlanRepository;
import com.server.repository.ShopRepository;
import com.server.repository.SupplierRepository;
import com.server.util.Quantities;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PurchasePlanService {

    /** Shown for a plan whose product row is gone altogether (never expected: products are only deactivated). */
    private static final String DELETED_PRODUCT = "Deleted product";

    private final PurchasePlanRepository planRepository;
    private final ProductRepository productRepository;
    private final SupplierRepository supplierRepository;
    private final ShopRepository shopRepository;
    private final ActivityService activity;

    /**
     * "All Plans", a page at a time (a firm's plans pile up: every one ever made, done or dismissed),
     * newest first; {@code q} (any capitals) keeps those whose product, supplier or note has it.
     */
    public Page<PurchasePlanResponse> page(Long shopId, String q, Pageable pageable) {
        String text = q == null ? "" : q.trim().toLowerCase(java.util.Locale.ROOT);
        // Typed % and _ are searched for as themselves.
        Page<PurchasePlan> plans = planRepository.findPage(shopId, text.isEmpty() ? ""
                : "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%", pageable);
        Map<Long, String> names = productNames(plans.getContent());
        Map<Long, String> units = productRepository.unitsIncludingDeleted(names.keySet());
        return plans.map(p -> toResponse(p, names, units));
    }

    public List<PurchasePlanResponse> getAll(Long shopId, PurchasePlan.Status status) {
        List<PurchasePlan> plans = status == null
                ? planRepository.findByShopIdOrderByCreatedAtDesc(shopId)
                : planRepository.findByShopIdAndStatusOrderByCreatedAtDesc(shopId, status);
        Map<Long, String> names = productNames(plans);
        Map<Long, String> units = productRepository.unitsIncludingDeleted(names.keySet());
        return plans.stream().map(p -> toResponse(p, names, units)).toList();
    }

    @Transactional
    public PurchasePlanResponse create(Long shopId, PurchasePlanRequest request) {
        Shop shop = shopRepository.findById(shopId).orElseThrow();
        Product product = productRepository.findByIdAndShopId(request.getProductId(), shopId)
                .orElseThrow(() -> new BadRequestException("Product not found"));

        PurchasePlan.PurchasePlanBuilder builder = PurchasePlan.builder()
                .shop(shop)
                .product(product)
                .quantity(request.getQuantity())
                .notes(request.getNotes())
                .status(PurchasePlan.Status.PENDING);

        if (request.getSupplierId() != null) {
            // Only this shop's: another firm's id gets the same answer as one that doesn't exist.
            Supplier supplier = supplierRepository.findByIdAndShopId(request.getSupplierId(), shopId)
                    .orElseThrow(() -> new BadRequestException("Supplier not found"));
            builder.supplier(supplier);
        }

        PurchasePlan plan = planRepository.save(builder.build());
        activity.record(shopId, ActivityAction.PURCHASE_PLAN_ADDED, "PURCHASE_PLAN", plan.getId(), line(plan, product.getName()),
                ActivityChanges.created(ActivityChanges.purchasePlan(plan, product.getName())));
        return toResponse(plan);
    }

    /**
     * Several plans in one go ("Suggest from Low Stock"), in the order given. A product deleted
     * meanwhile is left out and the rest are saved, as when each was sent on its own. Answers
     * with the plans made.
     */
    @Transactional
    public List<PurchasePlanResponse> createAll(Long shopId, List<PurchasePlanRequest> requests) {
        Shop shop = shopRepository.findById(shopId).orElseThrow();
        Map<Long, Product> products = productRepository.findAllById(requests.stream().map(PurchasePlanRequest::getProductId).toList())
                .stream().filter(p -> shopId.equals(p.getShop().getId()))
                .collect(Collectors.toMap(Product::getId, p -> p));
        Map<Long, Supplier> suppliers = new HashMap<>();
        List<PurchasePlan> plans = new ArrayList<>();
        for (PurchasePlanRequest request : requests) {
            Product product = products.get(request.getProductId());
            if (product == null) continue;
            Supplier supplier = null;
            if (request.getSupplierId() != null) {
                // Only this shop's: another firm's id gets the same answer as one that doesn't exist.
                supplier = suppliers.computeIfAbsent(request.getSupplierId(), id -> supplierRepository.findByIdAndShopId(id, shopId)
                        .orElseThrow(() -> new BadRequestException("Supplier not found")));
            }
            plans.add(PurchasePlan.builder().shop(shop).product(product).supplier(supplier)
                    .quantity(request.getQuantity()).notes(request.getNotes()).status(PurchasePlan.Status.PENDING).build());
        }
        plans = planRepository.saveAll(plans);
        ActivityService.Actor actor = activity.currentActor(shopId);
        activity.recordAll(plans.stream().map(plan -> new ActivityService.Pending(actor, shopId, ActivityAction.PURCHASE_PLAN_ADDED,
                "PURCHASE_PLAN", plan.getId(), line(plan, plan.getProduct().getName()),
                ActivityChanges.created(ActivityChanges.purchasePlan(plan, plan.getProduct().getName())))).toList());
        Map<Long, String> names = productNames(plans);
        Map<Long, String> units = productRepository.unitsIncludingDeleted(names.keySet());
        return plans.stream().map(p -> toResponse(p, names, units)).toList();
    }

    /** "Atta 10kg × 20 · from Salt Supplier"; {@code product}: the product's name (see {@link #productName}). */
    private static String line(PurchasePlan p, String product) {
        return product + " × " + Quantities.format(p.getQuantity())
                + (p.getSupplier() != null ? " · from " + p.getSupplier().getName() : "");
    }

    @Transactional
    public PurchasePlanResponse update(Long shopId, Long id, PurchasePlanRequest request) {
        PurchasePlan plan = findPlan(shopId, id);
        if (plan.getStatus() != PurchasePlan.Status.PENDING) {
            throw new BadRequestException("Only pending plans can be edited");
        }
        String name = productName(plan);
        Map<String, String> before = ActivityChanges.purchasePlan(plan, name);

        // Only another product is looked up: a plan whose product was deleted since keeps it.
        if (request.getProductId() != null && !request.getProductId().equals(plan.getProduct().getId())) {
            Product product = productRepository.findByIdAndShopId(request.getProductId(), shopId)
                    .orElseThrow(() -> new BadRequestException("Product not found"));
            plan.setProduct(product);
            name = product.getName();
        }
        if (request.getQuantity() != null) plan.setQuantity(request.getQuantity());
        if (request.getNotes() != null) plan.setNotes(request.getNotes());

        if (request.getSupplierId() == null) {
            plan.setSupplier(null);
        } else {
            Supplier supplier = supplierRepository.findByIdAndShopId(request.getSupplierId(), shopId)
                    .orElseThrow(() -> new BadRequestException("Supplier not found"));
            plan.setSupplier(supplier);
        }
        List<ActivityChanges.Change> changes = ActivityChanges.diff(before, ActivityChanges.purchasePlan(plan, name));
        if (!changes.isEmpty()) {
            activity.record(shopId, ActivityAction.PURCHASE_PLAN_EDITED, "PURCHASE_PLAN", plan.getId(), line(plan, name), changes);
        }
        return toResponse(planRepository.save(plan));
    }

    @Transactional
    public void dismiss(Long shopId, Long id) {
        PurchasePlan plan = findPlan(shopId, id);
        if (plan.getStatus() == PurchasePlan.Status.FULFILLED) {
            throw new BadRequestException("Fulfilled plans cannot be dismissed");
        }
        plan.setStatus(PurchasePlan.Status.DISMISSED);
        planRepository.save(plan);
        String name = productName(plan);
        activity.record(shopId, ActivityAction.PURCHASE_PLAN_REMOVED, "PURCHASE_PLAN", plan.getId(), line(plan, name),
                ActivityChanges.deleted(ActivityChanges.purchasePlan(plan, name)));
    }

    /**
     * Locks the plans a new purchase says it fulfils (in id order) and checks each is one
     * of this shop's, still pending, and for a product on the purchase ({@code productIds},
     * its lines). The purchase calls this before it writes anything: a plan already bought
     * or dismissed (by someone else, or from a screen opened before), or one whose goods
     * aren't on the purchase (its line was taken off), refuses the whole purchase, and a
     * second purchase for the same plan waits here for the first and is then refused.
     */
    @Transactional
    public List<PurchasePlan> lockPending(Long shopId, List<Long> planIds, Collection<Long> productIds) {
        if (planIds == null || planIds.isEmpty()) return List.of();
        Set<Long> ids = planIds.stream().filter(Objects::nonNull).collect(Collectors.toCollection(TreeSet::new));
        List<PurchasePlan> plans = ids.isEmpty() ? List.of() : planRepository.findAllByIdAndShopIdForUpdate(ids, shopId);
        if (plans.size() != ids.size()) {
            throw new ResourceNotFoundException("Plan not found");
        }
        for (PurchasePlan plan : plans) {
            if (plan.getStatus() == PurchasePlan.Status.PENDING) continue;
            String product = productName(plan);
            String what = plan.getStatus() == PurchasePlan.Status.FULFILLED
                    ? "was already bought" + (plan.getFulfilledPurchase() != null
                            ? " in " + plan.getFulfilledPurchase().getPurchaseNumber() : "")
                    : "was dismissed";
            throw new BadRequestException("The purchase plan for " + product + " " + what
                    + ". Nothing was saved. Refresh to see the latest plans.");
        }
        for (PurchasePlan plan : plans) {
            if (productIds.contains(plan.getProduct().getId())) continue;
            String product = productName(plan);
            throw new BadRequestException(product + " isn't on this purchase, so its purchase plan can't be marked"
                    + " bought. Add " + product + ", or take that plan off the purchase. Nothing was saved.");
        }
        return plans;
    }

    /** Marks plans locked and checked by {@link #lockPending} as fulfilled by the new purchase. */
    @Transactional
    public void markFulfilled(List<PurchasePlan> plans, Purchase purchase) {
        if (plans.isEmpty()) return;
        Instant now = Instant.now();
        for (PurchasePlan plan : plans) {
            plan.setStatus(PurchasePlan.Status.FULFILLED);
            plan.setFulfilledPurchase(purchase);
            plan.setFulfilledAt(now);
        }
        planRepository.saveAll(plans);
    }

    /** One of the shop's plans, locked: an edit or dismiss and a purchase fulfilling it take turns. */
    private PurchasePlan findPlan(Long shopId, Long id) {
        return planRepository.findByIdAndShopIdForUpdate(id, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Plan not found"));
    }

    /**
     * Product names for these plans, deleted products included. Never read through the
     * plan's lazy product: for a deleted product that load fails (Product is restricted
     * to active rows).
     */
    private Map<Long, String> productNames(List<PurchasePlan> plans) {
        return productRepository.namesIncludingDeleted(plans.stream()
                .map(p -> p.getProduct().getId())
                .collect(Collectors.toSet()));
    }

    /** The plan's product's name, deleted products included (see {@link #productNames}). */
    private String productName(PurchasePlan p) {
        return productNames(List.of(p)).getOrDefault(p.getProduct().getId(), DELETED_PRODUCT);
    }

    private PurchasePlanResponse toResponse(PurchasePlan p) {
        return toResponse(p, productNames(List.of(p)), productRepository.unitsIncludingDeleted(List.of(p.getProduct().getId())));
    }

    private PurchasePlanResponse toResponse(PurchasePlan p, Map<Long, String> productNames, Map<Long, String> units) {
        return PurchasePlanResponse.builder()
                .id(p.getId())
                .productId(p.getProduct().getId())
                .productName(productNames.getOrDefault(p.getProduct().getId(), DELETED_PRODUCT))
                .supplierId(p.getSupplier() != null ? p.getSupplier().getId() : null)
                .supplierName(p.getSupplier() != null ? p.getSupplier().getName() : null)
                .quantity(p.getQuantity())
                .unit(units.get(p.getProduct().getId()))
                .notes(p.getNotes())
                .status(p.getStatus().name())
                .fulfilledPurchaseId(p.getFulfilledPurchase() != null ? p.getFulfilledPurchase().getId() : null)
                .createdAt(p.getCreatedAt() != null ? p.getCreatedAt().toString() : null)
                .fulfilledAt(p.getFulfilledAt() != null ? p.getFulfilledAt().toString() : null)
                .build();
    }
}
