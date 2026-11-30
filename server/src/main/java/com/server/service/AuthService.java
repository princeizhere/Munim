package com.server.service;

import com.server.dto.auth.*;
import com.server.exception.BadRequestException;
import com.server.exception.ResourceNotFoundException;
import com.server.model.ActivityAction;
import com.server.model.Shop;
import com.server.model.User;
import com.server.repository.ShopRepository;
import com.server.repository.UserRepository;
import com.server.security.AccessCache;
import com.server.security.JwtTokenProvider;
import com.server.security.Permission;
import com.server.security.Secrets;
import com.server.security.SessionRevocations;
import com.server.util.Devices;
import com.server.util.Emails;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final ShopRepository shopRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final AccessCache accessCache;
    private final PasswordTokenService passwordTokenService;
    private final ActivityService activity;
    /** A field, so the service can still be built by hand in tests. */
    @Autowired private SessionRevocations revocations;
    @Autowired private com.server.whatsapp.WhatsAppSettings whatsapp;
    @Autowired private com.server.security.AccessEvents accessEvents;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private TwoStepService twoStepService;
    @Autowired private FirmService firmService;

    /**
     * Signs the person in. The reply's profile is made for {@code requestedShopId} (the
     * firm whose address the sign-in page is on, or the tab's selection) when they can
     * open it, otherwise for their default firm with {@code selectionRejected}.
     * <p>
     * The password is checked with no transaction open (it takes a while on purpose), and a refused
     * sign-in is logged in a transaction of its own: a wrong password never holds a pooled
     * connection while it's checked, nor a second one for its log entry. Only a sign-in that
     * goes through opens one, for the session and its entry.
     */
    public LoginResponse login(LoginRequest request, Long requestedShopId) {
        // Any capitals match; only trimmed, so an older account that differs from another
        // only in capitals is still found by typing its email exactly (see findByEmail).
        User user = userRepository.findByEmail(request.getEmail().trim()).orElse(null);
        if (user == null) {
            // As slow as a wrong password, so the answer's timing doesn't tell which emails have accounts.
            passwordEncoder.matches(request.getPassword(), passwordTokenService.unusablePasswordHash());
            throw new BadRequestException("Invalid email or password");
        }

        if (!passwordEncoder.matches(request.getPassword(), user.getPasswordHash())) {
            activity.recordForPersonApart(user.getId(), ActivityAction.SIGN_IN_FAILED, device());
            throw new BadRequestException("Invalid email or password");
        }
        if (!Boolean.TRUE.equals(user.getIsActive())) {
            activity.recordForPersonApart(user.getId(), ActivityAction.SIGN_IN_FAILED, "Account is switched off · " + device());
            throw new BadRequestException("Account is deactivated");
        }
        // The Munim admin, with two-step sign-in on, also gives the authenticator's code (TwoStepService):
        // refused with TWO_STEP_REQUIRED until it's right. Nobody else has it.
        boolean twoStep = user.getRole() == User.Role.SUPER_ADMIN && twoStepService.signIn(user.getId(), request.getCode());
        LoginResponse result = new TransactionTemplate(transactionManager).execute(s -> issueLogin(user, requestedShopId, null));
        if (twoStep) twoStepService.verified(user.getId(), jwtTokenProvider.read(result.getToken()).sid());
        return result;
    }

    /** The account an email signs in to (as {@link #login} finds it), or null when there's none. */
    @Transactional(readOnly = true)
    public Long accountId(String email) {
        return userRepository.findByEmail(email.trim()).map(User::getId).orElse(null);
    }

    /** "Chrome on Android", or a plain word when the browser didn't say. */
    private static String device() {
        String device = Devices.current();
        return device != null ? device : "Unknown device";
    }

    /** Chooses a password from a one-time link (invite or reset) and signs the person in. */
    @Transactional
    public LoginResponse setPasswordWithLink(String token, String password, Long requestedShopId) {
        User user = passwordTokenService.consume(token, password);
        activity.recordForPerson(user.getId(), ActivityAction.PASSWORD_SET_FROM_LINK, device(), List.of());
        return issueLogin(user, requestedShopId, null);
    }

    /** Whether a password link still works, and for whom. */
    @Transactional(readOnly = true)
    public com.server.dto.access.LinkCheckResponse checkLink(String token) {
        return passwordTokenService.check(token)
                .map(t -> new com.server.dto.access.LinkCheckResponse(true, t.getUser().getName(),
                        t.getUser().getEmail(), t.getPurpose().name()))
                .orElse(new com.server.dto.access.LinkCheckResponse(false, null, null, null));
    }

    /**
     * The checks every sign-in passes, then the session token. {@code sid} is the sign-in
     * session it belongs to: null starts a new one (a sign-in); a hand-over to another
     * address passes the issuing session's, so signing out ends both.
     */
    LoginResponse issueLogin(User user, Long requestedShopId, String sid) {
        if (!Boolean.TRUE.equals(user.getIsActive())) {
            if (sid == null) {
                activity.recordForPersonApart(user.getId(), ActivityAction.SIGN_IN_FAILED, "Account is switched off · " + device());
            }
            throw new BadRequestException("Account is deactivated");
        }

        // An owner can always sign in; anyone else needs a firm they can open.
        // The platform admin has no firm.
        AccessCache.UserAccess access = accessCache.get(user.getId());
        Instant now = Instant.now();
        List<AccessCache.FirmAccess> open = access != null ? accessCache.openFirms(access, now) : List.of();
        boolean hasFirm = !open.isEmpty();
        boolean superAdmin = user.getRole() == User.Role.SUPER_ADMIN;
        if (!superAdmin && (access == null || !access.ownsAnyFirm()) && !hasFirm) {
            throw new BadRequestException(noFirmMessage(user.getId(), access));
        }

        String token = newToken(user, sid != null ? sid : newSid());
        userRepository.markSignedIn(user.getId(), Instant.now());
        // A hand-over to another address (sid given) is the same sign-in, not a new one.
        if (sid == null) activity.recordForPerson(user.getId(), ActivityAction.SIGNED_IN, device(), List.of());

        return LoginResponse.builder()
                .token(token)
                .user(buildProfile(user, access, requestedShopId))
                .build();
    }

    /**
     * Sign up: anyone makes their account (an owner) and their first firm, at once and with no
     * approval, and is signed in. An email that already has an account is refused: they sign in.
     */
    @Transactional
    public LoginResponse signUp(com.server.dto.auth.SignUpRequest request) {
        String email = com.server.util.Emails.normalize(request.getEmail());
        if (userRepository.findByEmail(email).isPresent()) {
            throw new com.server.exception.ConflictException("An account with this email already exists. Sign in instead.");
        }
        String phone = request.getPhone() == null || request.getPhone().isBlank() ? null : request.getPhone().trim();
        User user = userRepository.saveAndFlush(User.builder()
                .name(request.getName().trim())
                .email(email)
                .phone(phone)
                .passwordHash(passwordEncoder.encode(request.getPassword()))
                .role(User.Role.OWNER)
                .isActive(true)
                .build());
        com.server.dto.firm.FirmDetailsRequest firm = new com.server.dto.firm.FirmDetailsRequest();
        firm.setName(request.getShopName());
        firm.setPhone(phone);
        firm.setAddress(request.getAddress());
        Long shopId = firmService.addFirm(user.getId(), firm).getId();
        activity.recordForPerson(user.getId(), ActivityAction.SIGNED_UP, request.getShopName().trim(), List.of());

        accessCache.evictUser(user.getId());
        AccessCache.UserAccess access = accessCache.get(user.getId());
        String token = newToken(user, newSid());
        userRepository.markSignedIn(user.getId(), Instant.now());
        return LoginResponse.builder()
                .token(token)
                .user(buildProfile(user, access, shopId))
                .build();
    }

    /** Why a member with no firm to open can't sign in. */
    private String noFirmMessage(Long userId, AccessCache.UserAccess access) {
        return "You don't have access to any firm. Ask the owner.";
    }

    /**
     * A session token in session {@code sid}, issued no earlier than the person's
     * sessions_valid_from, so a sign-in in the same second as a password change counts.
     */
    private String newToken(User user, String sid) {
        return jwtTokenProvider.generateToken(user.getId(), user.getEmail(), sid, user.getSessionsValidFrom());
    }

    /** A new sign-in session id: 16 random bytes, hex. */
    private static String newSid() {
        return Secrets.randomHex(16);
    }

    /**
     * The person's profile, with the details of {@code requestedShopId} if they
     * can open it, otherwise of their default firm.
     * <p>
     * Asked on every page load, so it reads the person and their firms in one statement with no
     * transaction around it: one round trip (with the access cache warm), where entities in a
     * read-only transaction took four.
     */
    public UserResponse getProfile(Long userId, Long requestedShopId) {
        AccessCache.UserAccess access = accessCache.get(userId);
        List<Long> firmIds = access != null
                ? access.firms().stream().map(AccessCache.FirmAccess::shopId).toList() : List.of();
        ProfileRows rows = profileRows(userId, firmIds);
        if (rows == null) throw new ResourceNotFoundException("User not found");
        return buildProfile(rows.user(), access, requestedShopId, ids -> rows.shops());
    }

    /** The person, and their firms by id (only what the profile shows). */
    private record ProfileRows(User user, Map<Long, Shop> shops) {}

    /** The person and each of {@code firmIds}, one row per firm (the person alone when none); null when there's no such person. */
    private ProfileRows profileRows(Long userId, List<Long> firmIds) {
        String sql = """
                SELECT u.id, u.name, u.email, u.phone, u.avatar_url, u.last_shop_id, u.role,
                       s.id AS s_id, s.name AS s_name, s.address AS s_address, s.phone AS s_phone,
                       s.gst_number AS s_gst, s.logo_url AS s_logo, s.subdomain AS s_subdomain, s.status AS s_status,
                       s.bill_terms AS s_terms, s.round_off_bills AS s_round_off, s.bill_without_stock AS s_no_stock
                  FROM users u
                  LEFT JOIN shops s ON s.id = ANY (?)
                 WHERE u.id = ?
                """;
        return jdbc.query(con -> {
            java.sql.PreparedStatement ps = con.prepareStatement(sql);
            ps.setArray(1, con.createArrayOf("bigint", firmIds.toArray()));
            ps.setLong(2, userId);
            return ps;
        }, rs -> {
            User user = null;
            Map<Long, Shop> shops = new HashMap<>();
            while (rs.next()) {
                if (user == null) {
                    long lastShop = rs.getLong("last_shop_id");
                    Long lastShopId = rs.wasNull() ? null : lastShop;
                    user = User.builder().id(rs.getLong("id")).name(rs.getString("name")).email(rs.getString("email"))
                            .phone(rs.getString("phone")).avatarUrl(rs.getString("avatar_url")).lastShopId(lastShopId)
                            .role(User.Role.valueOf(rs.getString("role"))).build();
                }
                long shopId = rs.getLong("s_id");
                if (rs.wasNull()) continue;
                String status = rs.getString("s_status");
                shops.put(shopId, Shop.builder().id(shopId).name(rs.getString("s_name")).address(rs.getString("s_address"))
                        .phone(rs.getString("s_phone")).gstNumber(rs.getString("s_gst")).logoUrl(rs.getString("s_logo"))
                        .subdomain(rs.getString("s_subdomain")).billTerms(rs.getString("s_terms"))
                        .roundOffBills(rs.getBoolean("s_round_off"))
                        .billWithoutStock(rs.getBoolean("s_no_stock"))
                        .status(status != null ? Shop.Status.valueOf(status) : null).build());
            }
            return user != null ? new ProfileRows(user, shops) : null;
        });
    }

    /**
     * Remembers the firm the person just opened as their last one; signing in (on the base
     * address) and the app's own host offer it first next time. A small write of its own, which the controller makes
     * after the read-only profile (never from inside it). Writes nothing when unchanged.
     * One statement on its own (autocommit): one round trip.
     */
    public void rememberLastFirm(Long userId, Long shopId) {
        jdbc.update("UPDATE users SET last_shop_id = ? WHERE id = ? AND last_shop_id IS DISTINCT FROM ?",
                shopId, userId, shopId);
    }

    /**
     * Changes the password, signs the account out everywhere else (so a stolen cookie
     * stops working) and retires any password link still unused. Returns a new token for
     * the device that made the change, in its same session {@code sid} (null = a new one):
     * it stays signed in.
     */
    @Transactional
    public String changePassword(Long userId, ChangePasswordRequest request, String sid) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        if (!passwordEncoder.matches(request.getCurrentPassword(), user.getPasswordHash())) {
            throw new BadRequestException("Current password is incorrect");
        }

        user.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
        revocations.endAllSessions(user);
        userRepository.save(user);
        activity.recordForPerson(userId, ActivityAction.PASSWORD_CHANGED, device(), List.of());
        // An earlier reset link must not replace the password just chosen.
        passwordTokenService.retireAll(userId);
        return newToken(user, sid != null ? sid : newSid());
    }

    /**
     * Signs the account out everywhere but session {@code sid}, which goes on with the token returned:
     * two-step sign-in was just set up, and a session from before it never gave a code.
     */
    @Transactional
    public String endOtherSessions(Long userId, String sid) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        revocations.endAllSessions(user);
        userRepository.save(user);
        return newToken(user, sid != null ? sid : newSid());
    }

    /**
     * Personal details. Firm details are saved per firm with {@code PUT /api/v1/shop}, which
     * keeps a locked firm's rules.
     * <p>
     * The email signs in, and support sends login links to the mobile number, so changing
     * either needs the current password: someone at a session left open can't take the
     * account over. Checked before anything else, so it also doesn't tell them which emails
     * are taken.
     */
    @Transactional
    public void updateProfile(Long userId, UpdateProfileRequest request) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        String email = Emails.normalize(request.getEmail());
        String phone = blankToNull(request.getPhone());
        boolean newEmail = !email.equalsIgnoreCase(user.getEmail().trim());
        if (newEmail || !Objects.equals(phone, blankToNull(user.getPhone()))) {
            if (request.getCurrentPassword() == null || request.getCurrentPassword().isEmpty()) {
                throw new BadRequestException("Enter your current password to change your email or mobile number.");
            }
            if (!passwordEncoder.matches(request.getCurrentPassword(), user.getPasswordHash())) {
                throw new BadRequestException("Current password is incorrect");
            }
        }
        if (newEmail && userRepository.existsByEmail(email)) {
            throw new BadRequestException("Email already registered");
        }

        Map<String, String> before = person(user);
        user.setName(request.getName().trim());
        user.setEmail(email);
        user.setPhone(phone);
        List<ActivityChanges.Change> changes = ActivityChanges.diff(before, person(user));
        if (!changes.isEmpty()) {
            activity.recordForPerson(userId, ActivityAction.PROFILE_CHANGED, user.getName(), changes);
        }
        // The cached access carries the name the activity log shows (ActivityService#currentActor).
        if (!Objects.equals(before.get("Name"), user.getName())) accessEvents.userChanged(userId);
    }

    /** A person's own details, for the activity log. */
    private static Map<String, String> person(User u) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Name", u.getName());
        m.put("Email", u.getEmail());
        m.put("Mobile", u.getPhone());
        return m;
    }

    /** Saves the selected firm's details (the caller is its owner — SETTINGS_MANAGE). */
    @Transactional
    public void updateShop(Long shopId, UpdateShopRequest request) {
        Shop shop = shopRepository.findById(shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Shop not found"));
        String name = request.getName().trim();
        if (name.isEmpty()) throw new BadRequestException("Shop name is required");
        Map<String, String> before = ActivityChanges.firm(shop);
        shop.setName(name);
        shop.setAddress(blankToNull(request.getAddress()));
        shop.setPhone(blankToNull(request.getPhone()));
        shop.setGstNumber(blankToNull(request.getGstNumber()));
        shop.setBillTerms(blankToNull(request.getBillTerms()));
        // Left as it is when not sent (an older page saving the firm's details).
        if (request.getRoundOffBills() != null) shop.setRoundOffBills(request.getRoundOffBills());
        if (request.getBillWithoutStock() != null) shop.setBillWithoutStock(request.getBillWithoutStock());
        List<ActivityChanges.Change> changes = ActivityChanges.diff(before, ActivityChanges.firm(shop));
        if (!changes.isEmpty()) {
            activity.record(shopId, ActivityAction.FIRM_DETAILS_CHANGED, "SHOP", shopId, shop.getName(), changes);
            // Its address and online catalogue show its name and details from a cache (FirmHostResolver).
            accessEvents.shopChanged(shopId);
        }
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** As {@link #buildProfile(User, AccessCache.UserAccess, Long, Function)}, reading the firms through JPA. */
    private UserResponse buildProfile(User user, AccessCache.UserAccess access, Long requestedShopId) {
        return buildProfile(user, access, requestedShopId,
                ids -> shopRepository.findAllById(ids).stream().collect(Collectors.toMap(Shop::getId, Function.identity())));
    }

    /**
     * The profile, from the person's access and their firms ({@code loadFirms}: the given firm ids'
     * rows by id, only read when the profile shows firms).
     */
    private UserResponse buildProfile(User user, AccessCache.UserAccess access, Long requestedShopId,
                                      Function<List<Long>, Map<Long, Shop>> loadFirms) {
        UserResponse.UserResponseBuilder out = UserResponse.builder()
                .id(user.getId())
                .name(user.getName())
                .email(user.getEmail())
                .phone(user.getPhone())
                .avatarUrl(user.getAvatarUrl())
                .lastShopId(user.getLastShopId())
                .features(UserResponse.Features.builder()
                        .whatsapp(whatsapp != null && whatsapp.enabled()).build());

        if (user.getRole() == User.Role.SUPER_ADMIN || access == null) {
            List<String> perms = user.getRole() == User.Role.SUPER_ADMIN
                    ? List.of(Permission.PLATFORM_ADMIN.name()) : List.of();
            return out.accountPermissions(perms).isOwner(false).firms(List.of()).selectedFirm(null)
                    .selectionRejected(requestedShopId != null)
                    .build();
        }

        Instant now = Instant.now();
        // Only a firm they can open can be selected.
        List<AccessCache.FirmAccess> open = accessCache.openFirms(access, now);
        AccessCache.FirmAccess selected = requestedShopId == null ? null
                : open.stream().filter(f -> f.shopId().equals(requestedShopId)).findFirst().orElse(null);
        boolean rejected = requestedShopId != null && selected == null;
        if (selected == null && !open.isEmpty()) selected = open.get(0);

        Map<Long, Shop> shops = loadFirms.apply(access.firms().stream().map(AccessCache.FirmAccess::shopId).toList());

        List<FirmAccessResponse> firms = access.firms().stream()
                .filter(f -> shops.containsKey(f.shopId()) && shops.get(f.shopId()).getStatus() != Shop.Status.CLOSED)
                .sorted(Comparator.comparing((AccessCache.FirmAccess f) -> !f.isMainOwner())
                        .thenComparing(AccessCache.FirmAccess::shopId))
                .map(f -> {
                    Shop s = shops.get(f.shopId());
                    return FirmAccessResponse.builder()
                            .id(s.getId())
                            .name(s.getName())
                            .logoUrl(s.getLogoUrl())
                            .subdomain(s.getSubdomain())
                            .role(f.role().name())
                            .roleName(f.roleName())
                            .mainOwner(f.isOwner() ? f.isMainOwner() : null)
                            .status(s.getStatus() != null ? s.getStatus().name() : Shop.Status.ACTIVE.name())
                            .open(accessCache.isOpen(f, now))
                            .permissions(f.permissionNames())
                            .build();
                })
                .toList();

        boolean owner = access.ownsAnyFirm();
        // As JwtAuthFilter grants them: Staff for an owner or a Manager.
        List<String> accountPerms = new ArrayList<>();
        if (accessCache.managesStaff(access, now)) accountPerms.add(Permission.STAFF_MANAGE.name());
        out.accountPermissions(accountPerms).isOwner(owner).firms(firms).selectionRejected(rejected);

        if (selected == null) return out.selectedFirm(null).build();

        Shop shop = shops.get(selected.shopId());
        List<String> firmPerms = selected.permissionNames();
        return out
                .selectedFirm(UserResponse.SelectedFirm.builder()
                        .id(shop.getId())
                        .name(shop.getName())
                        .address(shop.getAddress())
                        .phone(shop.getPhone())
                        .gstNumber(shop.getGstNumber())
                        .logoUrl(shop.getLogoUrl())
                        .billTerms(shop.getBillTerms())
                        .roundOffBills(!Boolean.FALSE.equals(shop.getRoundOffBills()))
                        .billWithoutStock(Boolean.TRUE.equals(shop.getBillWithoutStock()))
                        .subdomain(shop.getSubdomain())
                        .role(selected.role().name())
                        .roleName(selected.roleName())
                        .mainOwner(selected.isOwner() ? selected.isMainOwner() : null)
                        .permissions(firmPerms)
                        .build())
                .build();
    }
}
