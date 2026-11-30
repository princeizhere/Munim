package com.server.astra;

import com.server.model.FirmRole;
import com.server.model.User;
import com.server.service.SupabaseStorageService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;

/**
 * AS-1: MediaService.setAvatar / setShopLogo load the User / Shop, then upload to storage
 * (slow, synchronous) inside the same transaction, then change one field. Neither entity
 * has @Version or @DynamicUpdate, so the commit writes every column from the stale copy.
 * A password reset, a deactivation or a firm suspension committed during the upload is undone.
 * <p>
 * The upload is held open with a latch (spy on SupabaseStorageService.upload) while the
 * other change is made and committed, then released. Correct behaviour: the other change survives.
 */
class Astra1MediaLostUpdateTest extends AstraTestBase {

    private static final int ATTEMPTS = 5;
    /** Smallest bytes MediaService accepts as a PNG (it checks the signature only). */
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};

    private record Hold(CountDownLatch started, CountDownLatch release) {}

    /** The next storage upload signals {@code started}, then waits for {@code release}; nothing goes to Supabase. */
    private Hold holdUpload() {
        Hold h = new Hold(new CountDownLatch(1), new CountDownLatch(1));
        SupabaseStorageService s = spyOf(storage);
        doAnswer(inv -> {
            h.started().countDown();
            h.release().await(30, TimeUnit.SECONDS);
            return "https://fake.storage.test/" + inv.getArgument(0);
        }).when(s).upload(anyString(), any(byte[].class), anyString());
        doNothing().when(s).deleteByUrl(any());
        return h;
    }

    private interface Change {
        MvcResult apply() throws Exception;
    }

    /** Starts {@code upload} in the background, makes {@code change} while it is held, then lets it finish. */
    private List<Integer> uploadAround(Callable<MvcResult> upload, Change change) throws Exception {
        Hold h = holdUpload();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> up = pool.submit(upload);
            if (!h.started().await(15, TimeUnit.SECONDS)) {
                MvcResult u = up.isDone() ? up.get() : null;
                throw new AssertionError("upload never reached storage: "
                        + (u == null ? "still running" : status(u) + " " + u.getResponse().getContentAsString()));
            }
            MvcResult other = change.apply();
            h.release().countDown();
            MvcResult u = up.get(30, TimeUnit.SECONDS);
            return List.of(status(u), status(other));
        } finally {
            h.release().countDown();
            pool.shutdownNow();
        }
    }

    private User staff() {
        User s = user("staff", User.Role.CASHIER, owner);
        member(firmA, s, FirmRole.CASHIER);
        return s;
    }

    @Test
    void avatarUploadDoesNotUndoAPasswordResetMadeWhileItRuns() throws Exception {
        int reproduced = 0;
        List<String> lines = new ArrayList<>();
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            User s = staff();
            String newPassword = "reset-" + attempt + "-" + run;
            List<Integer> statuses = uploadAround(
                    () -> upload(s, firmA, "/api/v1/media/avatar", "me.png", "image/png", PNG),
                    () -> call(owner, firmA, patch("/api/v1/people/" + s.getId() + "/password"), Map.of("password", newPassword)));

            Map<String, Object> row = jdbc.queryForMap(
                    "SELECT password_hash, sessions_valid_from, avatar_url FROM users WHERE id = ?", s.getId());
            boolean newWorks = passwordEncoder.matches(newPassword, (String) row.get("password_hash"));
            boolean oldWorks = passwordEncoder.matches("secret123", (String) row.get("password_hash"));
            Timestamp validFrom = (Timestamp) row.get("sessions_valid_from");
            boolean bad = !newWorks || oldWorks || validFrom == null;
            if (bad) reproduced++;
            lines.add("attempt " + attempt + ": statuses[avatar, reset]=" + statuses + " newPasswordWorks=" + newWorks
                    + " oldPasswordWorks=" + oldWorks + " sessions_valid_from=" + validFrom
                    + " avatar_url=" + row.get("avatar_url") + (bad ? "  <-- RESET UNDONE" : ""));
            assertThat(statuses).as("avatar upload, password reset").containsExactly(200, 204);
        }
        lines.forEach(l -> log("AS-1 avatar vs reset", l));
        log("AS-1 avatar vs reset", "reproduced in " + reproduced + "/" + ATTEMPTS);
        assertThat(reproduced).as("attempts where the avatar commit restored the old password").isZero();
    }

    @Test
    void avatarUploadDoesNotUndoADeactivationMadeWhileItRuns() throws Exception {
        int reproduced = 0;
        List<String> lines = new ArrayList<>();
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            User s = staff();
            List<Integer> statuses = uploadAround(
                    () -> upload(s, firmA, "/api/v1/media/avatar", "me.png", "image/png", PNG),
                    () -> call(owner, firmA, patch("/api/v1/people/" + s.getId() + "/status"), Map.of("active", false)));
            Boolean active = jdbc.queryForObject("SELECT is_active FROM users WHERE id = ?", Boolean.class, s.getId());
            boolean bad = !Boolean.FALSE.equals(active);
            if (bad) reproduced++;
            lines.add("attempt " + attempt + ": statuses[avatar, deactivate]=" + statuses + " is_active=" + active
                    + (bad ? "  <-- DEACTIVATION UNDONE (expected false)" : ""));
            assertThat(statuses).as("avatar upload, deactivate").containsExactly(200, 200);
        }
        lines.forEach(l -> log("AS-1 avatar vs deactivate", l));
        log("AS-1 avatar vs deactivate", "reproduced in " + reproduced + "/" + ATTEMPTS);
        assertThat(reproduced).as("attempts where the avatar commit re-activated the account").isZero();
    }

}
