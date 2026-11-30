package com.server.service;

import com.server.dto.people.StaffRoleRequest;
import com.server.dto.people.StaffRolesResponse;
import com.server.exception.BadRequestException;
import com.server.exception.ConflictException;
import com.server.exception.ResourceNotFoundException;
import com.server.model.ActivityAction;
import com.server.model.Shop;
import com.server.model.StaffRole;
import com.server.model.User;
import com.server.repository.ShopRepository;
import com.server.repository.StaffRoleRepository;
import com.server.repository.UserRepository;
import com.server.security.AccessCache;
import com.server.security.AccessEvents;
import com.server.security.Permission;
import com.server.security.RolePermissions;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

/**
 * The owner's own staff roles (owner, 16 Nov 2026): a name and the permissions ticked, shared by all the
 * owner's firms and given on Staff like the built-in roles.
 * <p>
 * Who may do what: the owner who made the firms, and the firms' other owners, make, change and delete
 * them; a Manager only gives them, in the firms they manage. A role someone has can't be deleted until
 * they're given another. Changing a role applies on its people's next request. Every change is logged
 * in each of the owner's firms.
 */
@Service
@RequiredArgsConstructor
public class StaffRoleService {

    /** The built-in roles' names: an own role can't take one. */
    private static final Set<String> BUILT_IN_NAMES = Set.of("owner", "manager", "cashier", "accountant", "inventory manager");
    private static final List<User.Role> BUILT_IN = List.of(
            User.Role.OWNER, User.Role.MANAGER, User.Role.CASHIER, User.Role.ACCOUNTANT, User.Role.INVENTORY_MANAGER);

    private final StaffRoleRepository roles;
    private final ShopRepository shopRepository;
    private final UserRepository userRepository;
    private final AccessCache accessCache;
    private final AccessEvents accessEvents;
    private final ActivityService activity;
    private final NamedParameterJdbcTemplate jdbc;

    /** The firms the caller gives roles in: theirs (as the main owner), and the ones they manage or co-own. */
    private record Reach(Long callerId, List<StaffRolesResponse.Firm> firms, Set<Long> readable, Set<Long> editable) {}

    private Reach reach(Long callerId) {
        AccessCache.UserAccess access = accessCache.get(callerId);
        List<StaffRolesResponse.Firm> firms = new ArrayList<>();
        Set<Long> readable = new LinkedHashSet<>();
        Set<Long> editable = new LinkedHashSet<>();
        if (access == null) return new Reach(callerId, firms, readable, editable);
        if (access.ownsAnyFirm()) {
            editable.add(callerId);
            readable.add(callerId);
            for (Shop s : shopRepository.findOpenListByOwnerId(callerId)) {
                firms.add(new StaffRolesResponse.Firm(s.getId(), callerId, true));
            }
        }
        List<AccessCache.FirmAccess> managed = accessCache.managedFirms(access, Instant.now());
        Map<Long, Boolean> coOwned = new HashMap<>();
        managed.forEach(f -> coOwned.put(f.shopId(), f.isOtherOwner()));
        for (Shop s : shopRepository.findAllById(coOwned.keySet())) {
            Long ownerId = s.getOwner().getId();
            boolean co = coOwned.get(s.getId());
            firms.add(new StaffRolesResponse.Firm(s.getId(), ownerId, co));
            readable.add(ownerId);
            if (co) editable.add(ownerId);
        }
        firms.sort(Comparator.comparing(StaffRolesResponse.Firm::getShopId));
        return new Reach(callerId, firms, readable, editable);
    }

    @Transactional(readOnly = true)
    public StaffRolesResponse list(Long callerId) {
        Reach reach = reach(callerId);
        List<StaffRole> found = reach.readable().isEmpty() ? List.of() : roles.findByOwnerIds(reach.readable());
        Map<Long, Integer> people = peopleCount(found.stream().map(StaffRole::getId).toList());
        List<StaffRolesResponse.Role> out = found.stream().map(r -> StaffRolesResponse.Role.builder()
                .id(r.getId())
                .name(r.getName())
                .permissions(RolePermissions.customPermissionNames(r.getPermissions()))
                .ownerId(r.getOwner().getId())
                .people(people.getOrDefault(r.getId(), 0))
                .editable(reach.editable().contains(r.getOwner().getId()))
                .build()).toList();
        List<StaffRolesResponse.BuiltIn> builtIn = BUILT_IN.stream()
                .map(role -> new StaffRolesResponse.BuiltIn(role.name(), RolePermissions.firmPermissionNames(role)))
                .toList();
        return StaffRolesResponse.builder()
                .roles(out)
                .builtIn(builtIn)
                .firms(reach.firms())
                .editableOwners(List.copyOf(reach.editable()))
                .build();
    }

    @Transactional
    public StaffRolesResponse.Role create(Long callerId, StaffRoleRequest req) {
        Reach reach = reach(callerId);
        Long ownerId = req.getOwnerId();
        if (ownerId == null) {
            if (reach.editable().size() != 1) {
                throw new BadRequestException(reach.editable().isEmpty()
                        ? "Only an owner can make a role" : "Choose whose firms the role is for");
            }
            ownerId = reach.editable().iterator().next();
        } else if (!reach.editable().contains(ownerId)) {
            throw new ResourceNotFoundException("Firm not found");
        }
        String name = cleanName(req.getName());
        refuseName(ownerId, name, null);
        List<String> permissions = permissions(req.getPermissions());
        User owner = userRepository.getReferenceById(ownerId);
        StaffRole role = roles.save(StaffRole.builder()
                .owner(owner)
                .name(name)
                .permissions(String.join(",", permissions))
                .createdBy(callerId)
                .build());
        Map<String, String> details = new LinkedHashMap<>();
        details.put("Name", name);
        details.put("May", describe(permissions));
        log(ownerId, ActivityAction.STAFF_ROLE_ADDED, role.getId(), name, ActivityChanges.created(details));
        return toResponse(role, 0, true);
    }

    @Transactional
    public StaffRolesResponse.Role update(Long callerId, Long id, StaffRoleRequest req) {
        StaffRole role = editableRole(callerId, id);
        Long ownerId = role.getOwner().getId();
        String name = cleanName(req.getName());
        refuseName(ownerId, name, id);
        List<String> permissions = permissions(req.getPermissions());
        List<String> before = RolePermissions.customPermissionNames(role.getPermissions());
        String nameBefore = role.getName();

        List<ActivityChanges.Change> changes = new ArrayList<>();
        if (!nameBefore.equals(name)) changes.add(new ActivityChanges.Change("Name", nameBefore, name));
        if (!before.equals(permissions)) changes.add(new ActivityChanges.Change("May", describe(before), describe(permissions)));
        if (!changes.isEmpty()) {
            role.setName(name);
            role.setPermissions(String.join(",", permissions));
            role.setUpdatedAt(Instant.now());
            roles.flush();
            log(ownerId, ActivityAction.STAFF_ROLE_CHANGED, id, name, changes);
            // Its people get the new permissions (and name) on their next request, on every server.
            holders(id).forEach(accessEvents::userChanged);
        }
        return toResponse(role, peopleCount(List.of(id)).getOrDefault(id, 0), true);
    }

    @Transactional
    public void delete(Long callerId, Long id) {
        StaffRole role = editableRole(callerId, id);
        List<Long> holders = holders(id);
        if (!holders.isEmpty()) {
            throw new ConflictException(holders.size() == 1
                    ? "1 person has " + role.getName() + ". Give them another role first."
                    : holders.size() + " people have " + role.getName() + ". Give them another role first.");
        }
        Map<String, String> details = new LinkedHashMap<>();
        details.put("Name", role.getName());
        details.put("May", describe(RolePermissions.customPermissionNames(role.getPermissions())));
        log(role.getOwner().getId(), ActivityAction.STAFF_ROLE_REMOVED, id, role.getName(), ActivityChanges.deleted(details));
        roles.delete(role);
    }

    /** The role, locked, if the caller may change it (it belongs to them, or to firms they co-own); else "not found". */
    private StaffRole editableRole(Long callerId, Long id) {
        StaffRole role = roles.findByIdForUpdate(id).orElseThrow(() -> new ResourceNotFoundException("Role not found"));
        if (!reach(callerId).editable().contains(role.getOwner().getId())) {
            throw new ResourceNotFoundException("Role not found");
        }
        return role;
    }

    /** A name as kept: trimmed, spaces squeezed. */
    private static String cleanName(String raw) {
        String name = raw == null ? "" : raw.trim().replaceAll("\\s+", " ");
        if (name.isEmpty()) throw new BadRequestException("Give the role a name");
        if (name.length() > 30) throw new BadRequestException("A role's name can be at most 30 characters");
        return name;
    }

    private void refuseName(Long ownerId, String name, Long exceptId) {
        if (BUILT_IN_NAMES.contains(name.toLowerCase(Locale.ROOT))) {
            throw new BadRequestException(name + " is already a role. Choose another name.");
        }
        if (roles.nameTaken(ownerId, name, exceptId)) {
            throw new BadRequestException("You already have a role named " + name);
        }
    }

    private static List<String> permissions(List<String> asked) {
        List<String> out = RolePermissions.normalizeCustom(asked);
        if (out.isEmpty()) throw new BadRequestException("Tick at least one thing the role may do");
        return out;
    }

    /** Everyone who has the role, in any firm. */
    private List<Long> holders(Long roleId) {
        return jdbc.queryForList("SELECT DISTINCT user_id FROM shop_members WHERE custom_role_id = :id",
                new MapSqlParameterSource("id", roleId), Long.class);
    }

    /** How many people have each role, in firms that aren't removed. */
    private Map<Long, Integer> peopleCount(List<Long> roleIds) {
        if (roleIds.isEmpty()) return Map.of();
        Map<Long, Integer> out = new HashMap<>();
        jdbc.query("""
                SELECT m.custom_role_id AS id, COUNT(DISTINCT m.user_id) AS n
                  FROM shop_members m JOIN shops s ON s.id = m.shop_id
                 WHERE m.custom_role_id IN (:ids) AND s.status <> 'CLOSED'
                 GROUP BY m.custom_role_id
                """, new MapSqlParameterSource("ids", roleIds),
                rs -> { out.put(rs.getLong("id"), rs.getInt("n")); });
        return out;
    }

    /** One entry in each of the owner's firms (not removed ones), in one statement. */
    private void log(Long ownerId, ActivityAction action, Long roleId, String summary, List<ActivityChanges.Change> changes) {
        activity.recordAll(shopRepository.findOpenListByOwnerId(ownerId).stream()
                .map(s -> activity.entry(s.getId(), action, "STAFF_ROLE", roleId, summary, changes)).toList());
    }

    private static StaffRolesResponse.Role toResponse(StaffRole r, int people, boolean editable) {
        return StaffRolesResponse.Role.builder()
                .id(r.getId())
                .name(r.getName())
                .permissions(RolePermissions.customPermissionNames(r.getPermissions()))
                .ownerId(r.getOwner().getId())
                .people(people)
                .editable(editable)
                .build();
    }

    /** What the permissions allow, in words, for the activity log. */
    static String describe(List<String> permissions) {
        List<String> out = new ArrayList<>();
        for (String p : permissions) {
            String words = WORDS.get(p);
            if (words != null) out.add(words);
        }
        return out.isEmpty() ? null : String.join(", ", out);
    }

    private static final Map<String, String> WORDS = new LinkedHashMap<>();

    static {
        WORDS.put(Permission.BILLING_CREATE.name(), "Make bills");
        WORDS.put(Permission.BILLING_PRICE_CHANGE.name(), "Change prices on bills");
        WORDS.put(Permission.BILLS_VIEW.name(), "See bills");
        WORDS.put(Permission.BILLS_MANAGE.name(), "Edit bills");
        WORDS.put(Permission.BILLS_DELETE.name(), "Delete bills");
        WORDS.put(Permission.PRODUCTS_VIEW.name(), "See products");
        WORDS.put(Permission.PRODUCTS_MANAGE.name(), "Edit products");
        WORDS.put(Permission.INVENTORY_VIEW.name(), "See inventory");
        WORDS.put(Permission.INVENTORY_MANAGE.name(), "Edit inventory");
        WORDS.put(Permission.PURCHASES_VIEW.name(), "See purchases");
        WORDS.put(Permission.PURCHASES_MANAGE.name(), "Edit purchases");
        WORDS.put(Permission.SUPPLIERS_VIEW.name(), "See suppliers");
        WORDS.put(Permission.SUPPLIERS_MANAGE.name(), "Edit suppliers");
        WORDS.put(Permission.CUSTOMERS_VIEW.name(), "See customers");
        WORDS.put(Permission.CUSTOMERS_MANAGE.name(), "Edit customers");
        WORDS.put(Permission.DUES_CORRECT.name(), "Correct opening dues");
    }
}
