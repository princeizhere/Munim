package com.server.service;

import com.server.dto.activity.RecordHistory;
import com.server.dto.people.*;
import com.server.exception.BadRequestException;
import com.server.exception.ForbiddenException;
import com.server.exception.ResourceNotFoundException;
import com.server.model.*;
import com.server.repository.ShopMemberRepository;
import com.server.repository.ShopRepository;
import com.server.repository.StaffRoleRepository;
import com.server.repository.UserRepository;
import com.server.security.AccessCache;
import com.server.security.AccessEvents;
import com.server.security.JwtAuthFilter;
import com.server.security.Secrets;
import com.server.security.SessionRevocations;
import com.server.util.Emails;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * The owner's people across all their firms: who works for them, which firms
 * each person may open, and their role in each.
 * <p>
 * Who may do what (decided 27 Oct 2026, see {@link Scope}):
 * <ul>
 *   <li>The owner: everyone who works for them, in all their firms (not removed ones).</li>
 *   <li>A Manager: the people of the firms where they're Manager, and only those firms. Giving
 *       or taking away access, and changing a role, touch those firms alone; a person's other
 *       firms stay as they are. Switching someone off, a new password and removing their photo
 *       reach every firm they work in, so a Manager does them only for someone who works in no
 *       other firm. Removing someone takes them out of the Manager's firms; deleting the account
 *       is the owner's. A Manager never changes themselves here, and never reaches the owner.</li>
 * </ul>
 * Anyone the caller can't reach, and any firm they can't give, is "not found". Every change is logged
 * in each firm it touches, and announced ({@link AccessEvents}) so it applies on the person's next request.
 * <p>
 * More owners (owner, 16 Nov 2026): a firm's owners can make someone else an owner of it too (an OWNER
 * membership). Another owner looks after the firm's people as a Manager does, and may also give Owner;
 * a Manager can't give it, nor change an owner. The main owner (who made the firm) isn't a member, so
 * never shows here and can't be removed. The owner's own roles ({@link StaffRole}, CUSTOM) are given
 * like the built-in ones, in firms of the owner they belong to.
 */
@Service
@RequiredArgsConstructor
public class PeopleService {

    private final UserRepository userRepository;
    private final ShopRepository shopRepository;
    private final ShopMemberRepository memberRepository;
    private final PasswordEncoder passwordEncoder;
    private final AccessEvents accessEvents;
    private final SessionRevocations revocations;
    private final PasswordTokenService passwordTokenService;
    private final AccessCache accessCache;
    private final ActivityService activity;
    private final ActivityQueryService activityQueryService;
    private final StaffRoleRepository staffRoleRepository;

    /**
     * What a staff member's history lists besides their adding: the owner's changes to them, and
     * their own profile, photo and password changes. Sign-ins aren't listed.
     */
    private static final List<ActivityAction> STAFF_CHANGES = List.of(
            ActivityAction.STAFF_ACCESS_CHANGED, ActivityAction.STAFF_ENABLED, ActivityAction.STAFF_DISABLED,
            ActivityAction.STAFF_PASSWORD_SET, ActivityAction.STAFF_PHOTO_REMOVED,
            ActivityAction.PROFILE_CHANGED, ActivityAction.PHOTO_CHANGED, ActivityAction.PASSWORD_CHANGED,
            ActivityAction.PASSWORD_SET_FROM_LINK);

    /**
     * Whose people the caller looks after: as an owner, everyone whose owner they are; as a
     * Manager, the people of {@code managed}, the firms where they're Manager and can work now
     * (empty for anyone else). Someone could be both, for different owners' firms.
     */
    private record Scope(Long callerId, Map<Long, Shop> managed, Set<Long> coOwned) {
        boolean manages(Long shopId) {
            return managed.containsKey(shopId);
        }

        /** Another owner of this firm (not its main owner): may also give Owner, and change owners. */
        boolean coOwns(Long shopId) {
            return coOwned.contains(shopId);
        }

        /** The person works for the caller, who has the owner's say over them. */
        boolean owns(User person) {
            return person.getOwner() != null && person.getOwner().getId().equals(callerId);
        }
    }

    private Scope scope(Long callerId) {
        AccessCache.UserAccess access = accessCache.get(callerId);
        Map<Long, Shop> managed = new LinkedHashMap<>();
        Set<Long> coOwned = new HashSet<>();
        if (access != null) {
            List<AccessCache.FirmAccess> firms = accessCache.managedFirms(access, Instant.now());
            firms.stream().filter(AccessCache.FirmAccess::isOtherOwner).forEach(f -> coOwned.add(f.shopId()));
            shopRepository.findAllById(firms.stream().map(AccessCache.FirmAccess::shopId).toList())
                    .forEach(s -> managed.put(s.getId(), s));
        }
        return new Scope(callerId, managed, coOwned);
    }

    /** A role given in a firm: a built-in one, Owner, or one of the owner's own ({@code custom}, with CUSTOM). */
    record Grant(FirmRole role, StaffRole custom) {
        String label() {
            return custom != null ? custom.getName() : ActivityChanges.label(role.name());
        }

        boolean sameAs(ShopMember m) {
            Long mine = custom != null ? custom.getId() : null;
            Long theirs = m.getCustomRole() != null ? m.getCustomRole().getId() : null;
            return m.getRole() == role && Objects.equals(mine, theirs);
        }
    }

    /** A membership's role as people read it: an own role's name, else the built-in role's label. */
    static String label(ShopMember m) {
        if (m == null) return null;
        return m.getRole() == FirmRole.CUSTOM && m.getCustomRole() != null
                ? m.getCustomRole().getName() : ActivityChanges.label(m.getRole().name());
    }

    @Transactional(readOnly = true)
    public List<PersonResponse> list(Long callerId) {
        Scope scope = scope(callerId);
        Map<Long, User> people = new TreeMap<>();
        userRepository.findByOwnerIdOrderById(callerId).forEach(p -> people.put(p.getId(), p));
        for (Long shopId : scope.managed().keySet()) {
            memberRepository.findByShopIdWithUser(shopId).forEach(m -> people.putIfAbsent(m.getUser().getId(), m.getUser()));
        }
        if (people.isEmpty()) return List.of();
        Map<Long, List<ShopMember>> byUser = memberRepository
                .findByUserIdInWithShop(people.keySet()).stream()
                .filter(m -> m.getShop().getStatus() != Shop.Status.CLOSED)
                .collect(Collectors.groupingBy(m -> m.getUser().getId()));
        return people.values().stream().map(p -> toResponse(scope, p, byUser.getOrDefault(p.getId(), List.of()))).toList();
    }

    /**
     * Who added the person, who changed them last, and every change to them. Their entries are
     * kept per firm; only the firms the caller looks after are read (the owner's own, not removed
     * ones; a Manager's managed ones), so another firm never shows.
     */
    @Transactional(readOnly = true)
    public RecordHistory history(Long callerId, Long personId) {
        Scope scope = scope(callerId);
        User person = person(scope, personId, false);
        List<Long> firms = scope.owns(person)
                ? shopRepository.findOpenListByOwnerId(callerId).stream().map(Shop::getId).toList()
                : List.copyOf(scope.managed().keySet());
        return activityQueryService.forRecordInFirms(firms, "USER", personId, person.getCreatedAt(),
                ActivityAction.STAFF_ADDED, STAFF_CHANGES);
    }

    /** Adds someone to the caller's own firms (they work for the caller), or to the firms the caller manages. */
    @Transactional
    public PersonResponse create(Long callerId, CreatePersonRequest req) {
        String email = Emails.normalize(req.getEmail());
        if (userRepository.existsByEmail(email)) {
            throw new BadRequestException("Email already registered");
        }
        Scope scope = scope(callerId);
        boolean asOwner = req.getFirms().stream().noneMatch(a -> scope.manages(a.getShopId()));
        Map<Shop, Grant> firms = resolve(scope, asOwner, req.getFirms());
        if (firms.isEmpty()) throw new BadRequestException("Give access to at least one firm");
        // They work for the firms' owner: the caller, or the owner of the firms the caller manages.
        Set<Long> owners = firms.keySet().stream().map(s -> s.getOwner().getId()).collect(Collectors.toSet());
        if (owners.size() > 1) throw new BadRequestException("Add them to one owner's firms at a time");
        User owner = userRepository.findById(owners.iterator().next())
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        Map.Entry<Shop, Grant> first = firms.entrySet().iterator().next();
        User person = userRepository.save(User.builder()
                .name(req.getName().trim())
                .email(email)
                .passwordHash(passwordEncoder.encode(req.getPassword()))
                .phone(blankToNull(req.getPhone()))
                .role(first.getValue().role().toRole())
                .owner(owner)
                .isActive(true)
                .build());
        List<ShopMember> saved = new ArrayList<>();
        firms.forEach((shop, g) -> saved.add(memberRepository.save(ShopMember.builder().shop(shop).user(person)
                .role(g.role()).customRole(g.custom()).createdBy(callerId).build())));
        // One entry in each firm, all in one statement.
        List<ActivityService.Pending> added = new ArrayList<>();
        firms.forEach((shop, g) -> added.add(activity.entry(shop.getId(), ActivityAction.STAFF_ADDED, "USER", person.getId(),
                person.getName() + " as " + g.label(),
                ActivityChanges.created(details(person, g.label())))));
        activity.recordAll(added);
        accessEvents.userChanged(person.getId());
        return toResponse(scope, person, saved);
    }

    /**
     * Replaces the person's firm list: adds, changes roles, and removes access in one save. A
     * Manager's list covers only the firms they manage; the person's other firms are kept.
     */
    @Transactional
    public PersonResponse setFirms(Long callerId, Long personId, SetPersonFirmsRequest req) {
        Scope scope = scope(callerId);
        User person = person(scope, personId, true);
        boolean asOwner = scope.owns(person);
        Map<Shop, Grant> wanted = resolve(scope, asOwner, req.getFirms());
        Map<Long, Grant> wantedById = new HashMap<>();
        wanted.forEach((shop, g) -> wantedById.put(shop.getId(), g));

        // Every firm this save touches: added, removed, or given another role (a Manager's: only theirs).
        List<ShopMember> current = memberRepository.findByUserIdWithShop(personId).stream()
                .filter(m -> asOwner || scope.manages(m.getShop().getId())).toList();
        Set<Long> touched = new HashSet<>(wantedById.keySet());
        for (ShopMember m : current) {
            Grant g = wantedById.get(m.getShop().getId());
            if (g != null && g.sameAs(m)) touched.remove(m.getShop().getId());
            else touched.add(m.getShop().getId());
        }

        // One entry in each firm whose access changed: added, removed, or another role (one statement).
        Map<Long, String> was = new HashMap<>();
        current.forEach(m -> was.put(m.getShop().getId(), label(m)));
        List<ActivityService.Pending> entries = new ArrayList<>();
        for (Long shopId : touched) {
            String from = was.get(shopId);
            Grant to = wantedById.get(shopId);
            entries.add(activity.entry(shopId, ActivityAction.STAFF_ACCESS_CHANGED, "USER", personId,
                    person.getName() + (to == null ? " can no longer open this firm" : from == null ? " can now open this firm" : ""),
                    List.of(new ActivityChanges.Change("Role", from, to != null ? to.label() : null))));
        }
        activity.recordAll(entries);

        for (ShopMember m : current) {
            Grant g = wantedById.remove(m.getShop().getId());
            if (g == null) {
                // Not in the new list. Only firms the caller may give are in `current`
                // (the owner's own, or the Manager's), so no other firm is ever removed.
                memberRepository.delete(m);
            } else {
                m.setRole(g.role());
                m.setCustomRole(g.custom());
            }
        }
        wanted.forEach((shop, g) -> {
            if (wantedById.containsKey(shop.getId())) {
                memberRepository.save(ShopMember.builder().shop(shop).user(person).role(g.role()).customRole(g.custom())
                        .createdBy(callerId).build());
            }
        });
        memberRepository.flush();
        accessEvents.userChanged(personId);
        return toResponse(scope, person, memberships(personId));
    }

    /** On or off for every firm. */
    @Transactional
    public PersonResponse setActive(Long callerId, Long personId, boolean active) {
        Scope scope = scope(callerId);
        User person = person(scope, personId, true);
        // Read once: switching someone on or off leaves their firms as they are.
        List<ShopMember> firms = memberRepository.findByUserIdWithShop(personId);
        refuseAccountChange(scope, person, firms);
        if (Boolean.TRUE.equals(person.getIsActive()) != active) {
            recordInFirms(firms, personId, active ? ActivityAction.STAFF_ENABLED : ActivityAction.STAFF_DISABLED,
                    person.getName(), List.of(new ActivityChanges.Change("Can sign in", active ? "No" : "Yes", active ? "Yes" : "No")));
        }
        person.setIsActive(active);
        accessEvents.userChanged(personId);
        return toResponse(scope, person, notRemoved(firms));
    }

    /**
     * Deletes the person from the owner's staff: out of every firm, can't sign in, off
     * the list, and their email free to be added again. The account row itself stays,
     * because the bills, payments and stock changes they made still point at it (and
     * keep showing their name).
     * <p>
     * A Manager only takes the person out of the firms they manage: the account, and any
     * other firm the person works in, stay as they are (deleting an account is the owner's).
     */
    @Transactional
    public void remove(Long callerId, Long personId) {
        Scope scope = scope(callerId);
        User person = person(scope, personId, true);
        if (!scope.owns(person)) {
            List<ShopMember> managed = memberRepository.findByUserIdWithShop(personId).stream()
                    .filter(m -> scope.manages(m.getShop().getId())).toList();
            recordRemoved(managed, person);
            memberRepository.deleteAll(managed);
            accessEvents.userChanged(personId);
            return;
        }
        List<ShopMember> firms = memberRepository.findByUserIdWithShop(personId);
        refuseAccountChange(scope, person, firms);
        recordRemoved(firms, person);
        memberRepository.deleteAll(firms);
        memberRepository.flush();
        person.setIsActive(false);
        person.setOwner(null);
        // A random part, so nobody can take this address first and make the delete fail.
        person.setEmail("removed-" + personId + "-" + Secrets.randomHex(8) + "@removed.invalid");
        person.setPasswordHash(passwordTokenService.unusablePasswordHash());
        passwordTokenService.retireAll(personId);
        accessEvents.userChanged(personId);
    }

    /**
     * For a staff member who forgot their password (there's no self-service reset). Like
     * any reset it signs them out everywhere, and retires any password link they still
     * have: they sign in again with the new one.
     */
    @Transactional
    public void setPassword(Long callerId, Long personId, String password) {
        Scope scope = scope(callerId);
        User person = person(scope, personId, true);
        List<ShopMember> firms = memberRepository.findByUserIdWithShop(personId);
        refuseAccountChange(scope, person, firms);
        recordInFirms(firms, personId, ActivityAction.STAFF_PASSWORD_SET, person.getName(), List.of());
        person.setPasswordHash(passwordEncoder.encode(password));
        revocations.endAllSessions(person);
        passwordTokenService.retireAll(personId);
    }

    /**
     * Before a change to the person's account made elsewhere (removing their photo): refuses it
     * as {@link #setActive} would, and returns whose staff they are.
     */
    @Transactional
    public Long checkAccountChange(Long callerId, Long personId) {
        Scope scope = scope(callerId);
        User person = person(scope, personId, true);
        refuseAccountChange(scope, person, memberRepository.findByUserIdWithShop(personId));
        return person.getOwner().getId();
    }

    /**
     * A change to the person's account (switching them off, a new password, their photo, deleting
     * them) reaches every firm they work in ({@code firms}: all of them). Refused while one of those
     * firms' plan has expired (see the class comment), and for a Manager when the person also works
     * in a firm the Manager doesn't.
     */
    private void refuseAccountChange(Scope scope, User person, List<ShopMember> firms) {
        if (!scope.owns(person) && firms.stream().anyMatch(m -> m.getShop().getStatus() != Shop.Status.CLOSED
                && !scope.manages(m.getShop().getId()))) {
            throw new ForbiddenException(person.getName() + " also works in a firm you don't manage. Ask the Owner.");
        }
    }

    /** One entry in each of the person's firms ({@code firms}: the firms they work in now), in one statement. */
    private void recordInFirms(List<ShopMember> firms, Long personId, ActivityAction action, String summary,
                               List<ActivityChanges.Change> changes) {
        activity.recordAll(firms.stream()
                .map(m -> activity.entry(m.getShop().getId(), action, "USER", personId, summary, changes)).toList());
    }

    /** "Removed" in each of these firms, with the person as they were there, in one statement. */
    private void recordRemoved(List<ShopMember> firms, User person) {
        activity.recordAll(firms.stream()
                .map(m -> activity.entry(m.getShop().getId(), ActivityAction.STAFF_REMOVED, "USER", person.getId(),
                        person.getName(), ActivityChanges.deleted(details(person, label(m))))).toList());
    }

    /** A staff member as the activity log shows them. */
    private static Map<String, String> details(User person, String role) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Name", person.getName());
        m.put("Email", person.getEmail());
        m.put("Mobile", person.getPhone());
        m.put("Role", role);
        return m;
    }

    /** A member role: Owner, a built-in one, or CUSTOM (with the own role named on the assignment). */
    static FirmRole parseRole(String role) {
        FirmRole parsed = FirmRole.parse(role);
        if (parsed == null) throw new BadRequestException("Invalid role: " + role);
        return parsed;
    }

    /**
     * Someone the caller looks after: works for them, or works in a firm they manage. Anyone else
     * (the owner included, for a Manager) is "not found". For a change ({@code forChange}) the row
     * is locked, so two saves for the same person take turns, and a Manager can't change themselves.
     */
    private User person(Scope scope, Long personId, boolean forChange) {
        Optional<User> found = forChange ? userRepository.findByIdForUpdate(personId) : userRepository.findById(personId);
        User person = found.orElseThrow(() -> new ResourceNotFoundException("Person not found"));
        if (scope.owns(person)) return person;
        boolean inManagedFirm = memberRepository.findByUserIdWithShop(personId).stream()
                .anyMatch(m -> scope.manages(m.getShop().getId()));
        if (!inManagedFirm) throw new ResourceNotFoundException("Person not found");
        if (forChange && personId.equals(scope.callerId())) {
            throw new ForbiddenException("You can't change your own access. Ask the Owner.");
        }
        // An owner of a firm the caller only manages is the owners' to change, never a Manager's.
        if (forChange && memberRepository.findByUserIdWithShop(personId).stream()
                .anyMatch(m -> m.getRole() == FirmRole.OWNER && scope.manages(m.getShop().getId())
                        && !scope.coOwns(m.getShop().getId()))) {
            throw new ForbiddenException(person.getName() + " is an owner. Only an owner can change them.");
        }
        return person;
    }

    /** Every firm the person works in (removed ones left out). */
    private List<ShopMember> memberships(Long personId) {
        return notRemoved(memberRepository.findByUserIdWithShop(personId));
    }

    private static List<ShopMember> notRemoved(List<ShopMember> firms) {
        return firms.stream().filter(m -> m.getShop().getStatus() != Shop.Status.CLOSED).toList();
    }

    /**
     * Checks every firm is one the caller may give, and every role is a member role: as the
     * person's owner ({@code asOwner}) the caller's own firms (not removed ones), as a Manager
     * the firms they manage.
     */
    private Map<Shop, Grant> resolve(Scope scope, boolean asOwner, List<FirmAssignment> assignments) {
        // The firms the caller may give, of those asked for, in one read.
        Map<Long, Shop> givable = asOwner
                ? shopRepository.findAllById(assignments.stream().map(FirmAssignment::getShopId)
                                .filter(Objects::nonNull).distinct().toList()).stream()
                        .filter(s -> s.getOwner() != null && s.getOwner().getId().equals(scope.callerId())
                                && s.getStatus() != Shop.Status.CLOSED)
                        .collect(Collectors.toMap(Shop::getId, s -> s))
                : scope.managed();
        // The own roles asked for, in one read.
        Map<Long, StaffRole> ownRoles = new HashMap<>();
        List<Long> ownRoleIds = assignments.stream().map(FirmAssignment::getCustomRoleId).filter(Objects::nonNull).distinct().toList();
        if (!ownRoleIds.isEmpty()) staffRoleRepository.findAllById(ownRoleIds).forEach(r -> ownRoles.put(r.getId(), r));
        Map<Shop, Grant> out = new LinkedHashMap<>();
        Set<Long> seen = new HashSet<>();
        for (FirmAssignment a : assignments) {
            if (!seen.add(a.getShopId())) {
                throw new BadRequestException("Each firm can be listed only once");
            }
            Shop shop = Optional.ofNullable(a.getShopId() != null ? givable.get(a.getShopId()) : null)
                    .orElseThrow(() -> new ResourceNotFoundException("Firm not found"));
            FirmRole role = a.getCustomRoleId() != null ? FirmRole.CUSTOM : parseRole(a.getRole());
            StaffRole custom = null;
            if (role == FirmRole.CUSTOM) {
                // One of the firm's owner's own roles, and no one else's.
                custom = a.getCustomRoleId() == null ? null : ownRoles.get(a.getCustomRoleId());
                if (custom == null || !custom.getOwner().getId().equals(shop.getOwner().getId())) {
                    throw new BadRequestException("Choose one of " + shop.getName() + "'s roles");
                }
            } else if (role == FirmRole.OWNER && !asOwner && !scope.coOwns(shop.getId())) {
                // The main owner (their own firms) and its other owners may make an owner; a Manager can't.
                throw new ForbiddenException("Only an owner can make someone an owner of " + shop.getName());
            }
            out.put(shop, new Grant(role, custom));
        }
        return out;
    }

    /** The person as the caller sees them: a Manager sees only the firms they manage. */
    private PersonResponse toResponse(Scope scope, User u, List<ShopMember> memberships) {
        boolean owner = scope.owns(u);
        List<ShopMember> shown = owner ? memberships
                : memberships.stream().filter(m -> scope.manages(m.getShop().getId())).toList();
        return PersonResponse.builder()
                .id(u.getId())
                .name(u.getName())
                .email(u.getEmail())
                .phone(u.getPhone())
                .avatarUrl(u.getAvatarUrl())
                .isActive(Boolean.TRUE.equals(u.getIsActive()))
                .createdAt(u.getCreatedAt() != null ? u.getCreatedAt().toString() : null)
                .firms(shown.stream()
                        .sorted(Comparator.comparing(m -> m.getShop().getId()))
                        .map(m -> PersonResponse.Firm.builder()
                                .shopId(m.getShop().getId())
                                .shopName(m.getShop().getName())
                                .role(m.getRole().name())
                                .customRoleId(m.getCustomRole() != null ? m.getCustomRole().getId() : null)
                                .roleName(m.getRole() == FirmRole.CUSTOM && m.getCustomRole() != null
                                        ? m.getCustomRole().getName() : null)
                                .build())
                        .toList())
                .worksElsewhere(shown.size() < memberships.size())
                .build();
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
