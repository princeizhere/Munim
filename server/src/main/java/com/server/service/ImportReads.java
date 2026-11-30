package com.server.service;

import com.server.exception.ResourceNotFoundException;
import com.server.importing.ImportTarget;
import com.server.importing.ReadResponse;
import com.server.security.UserPrincipal;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * {@code POST /imports/read} as a job (13 Nov 2026): a big file read by the AI takes minutes (5,000
 * rows about 3), longer than CloudFront keeps a request open (60 s to the origin). The request waits
 * up to {@code wait} seconds: 200 with the read when it's done by then, else 202 with {@code readId},
 * which the page asks after ({@code GET /imports/reads/{readId}}) until it's done. A failed read
 * answers as the request itself would have (its exception is thrown again, so the same status and
 * words). Kept 30 minutes; only the person who read it, in that firm, can fetch it.
 */
@Slf4j
@Component
public class ImportReads {

    /** Seconds the read's request waits unless it says otherwise: well under CloudFront's 60. */
    public static final int MAX_WAIT_SECONDS = 25;
    private static final Duration KEEP = Duration.ofMinutes(30);

    /** A read in progress or done, for the person and firm that started it. */
    private record Job(Long shopId, Long userId, CompletableFuture<ReadResponse> result, Instant started) {}

    /** The 202 answer: the read goes on; ask for it at /imports/reads/{readId}. */
    public record Pending(String readId, String status) {}

    private final UniversalImportService imports;
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();
    // Reads wait on the AI (AiUsage limits the calls at once); 8 threads keep a burst from piling up.
    private final ExecutorService pool = Executors.newFixedThreadPool(8, r -> {
        Thread t = new Thread(r, "import-read");
        t.setDaemon(true);
        return t;
    });

    public ImportReads(UniversalImportService imports) {
        this.imports = imports;
    }

    @PreDestroy
    void stop() {
        pool.shutdownNow();
    }

    public ResponseEntity<Object> read(UserPrincipal principal, ImportTarget target, List<MultipartFile> files,
                                       String fileHash, int waitSeconds) {
        return read(principal, target, files, fileHash, waitSeconds, false, null);
    }

    /** As above; {@code fresh} (Read again): the AI reads the file anew. {@code section}: the page's, for "imported before". */
    public ResponseEntity<Object> read(UserPrincipal principal, ImportTarget target, List<MultipartFile> files,
                                       String fileHash, int waitSeconds, boolean fresh, ImportTarget section) {
        prune();
        // The uploads' temporary files are deleted when the request ends: the job keeps their bytes.
        List<MultipartFile> kept = files.stream().map(ImportJobs::keep).toList();
        // Its own copy of the sign-in: the request's is cleared once it answers.
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(SecurityContextHolder.getContext().getAuthentication());
        CompletableFuture<ReadResponse> result = CompletableFuture.supplyAsync(() -> {
            SecurityContextHolder.setContext(context);
            try {
                return imports.read(principal, target, kept, fileHash, fresh, section);
            } finally {
                SecurityContextHolder.clearContext();
            }
        }, pool);
        String id = UUID.randomUUID().toString();
        jobs.put(id, new Job(principal.getShopId(), principal.getUserId(), result, Instant.now()));
        return answer(id, result, Math.max(0, Math.min(MAX_WAIT_SECONDS, waitSeconds)));
    }

    /** {@code GET /imports/reads/{id}}: 202 while it's read, then its answer (once). */
    public ResponseEntity<Object> result(UserPrincipal principal, String id) {
        Job job = id == null ? null : jobs.get(id);
        if (job == null || !job.shopId().equals(principal.getShopId()) || !job.userId().equals(principal.getUserId())) {
            throw new ResourceNotFoundException("This file's reading has ended. Choose the file again.");
        }
        return answer(id, job.result(), 0);
    }

    private ResponseEntity<Object> answer(String id, CompletableFuture<ReadResponse> result, int waitSeconds) {
        try {
            ReadResponse read = waitSeconds > 0 ? result.get(waitSeconds, TimeUnit.SECONDS) : result.getNow(null);
            if (read == null) return ResponseEntity.status(HttpStatus.ACCEPTED).body(new Pending(id, "RUNNING"));
            jobs.remove(id);
            return ResponseEntity.ok(read);
        } catch (TimeoutException e) {
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(new Pending(id, "RUNNING"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(new Pending(id, "RUNNING"));
        } catch (ExecutionException | java.util.concurrent.CompletionException e) {
            jobs.remove(id);
            // The read's own refusal, answered as the request would have (GlobalExceptionHandler).
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw new IllegalStateException("The file couldn't be read", cause);
        }
    }

    /** Reads nobody fetched within {@link #KEEP} are dropped. */
    private void prune() {
        Instant cutoff = Instant.now().minus(KEEP);
        jobs.entrySet().removeIf(e -> e.getValue().started().isBefore(cutoff));
    }
}
