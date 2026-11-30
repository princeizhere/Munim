package com.server.service;

import com.server.exception.BadRequestException;
import com.server.exception.ConflictException;
import com.server.exception.ForbiddenException;
import com.server.exception.ResourceNotFoundException;
import com.server.security.UserPrincipal;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Imports run in the background (performance scan, 31 Oct 2026): the import buttons on the
 * Customers, Suppliers, Products and Purchases pages, and Import Dues' save. A big file no longer
 * holds its request until every row is saved:
 * <ul>
 *   <li>the request starts a job and waits a few seconds for it ({@link #run}): a file done by then
 *       answers as before (201 with what was imported, or the same error); a bigger one answers 202
 *       with the job, and the page follows it ({@code GET /imports/{id}}) with a progress bar: the
 *       records the file has, and how many are dealt with so far;</li>
 *   <li>jobs run on a few threads of their own ({@code app.imports.at-once}, 2), one at a time per
 *       firm, in the order they came; a firm may have {@code app.imports.per-firm} (2) going or
 *       waiting, and the server {@code app.imports.max} (8) in all. Past that the import is refused
 *       (409) and nothing is read. The file waits in memory meanwhile (10 MB at most each);</li>
 *   <li>each job is a row of {@code import_jobs}: how far it got, and once it's done its answer (or
 *       error), so any server answers for it, and a page opened again (a refresh) picks it up where
 *       it is. Its server touches it every half minute while it runs; a row left running by a server
 *       that stopped reads as stopped after {@link #STALE}. Rows are deleted after a day.</li>
 * </ul>
 * The import itself is unchanged: its limits on files, its notes, the "added" entry of each record
 * (as the person who started it: their sign-in goes with the job) and importing the same file again
 * adding nothing twice. A job stopped half-way (the server restarted) keeps what it saved; importing
 * the file again adds the rest.
 */
@Slf4j
@Service
public class ImportJobs {

    /** What the file is imported into. */
    public enum Kind { PRODUCTS, CUSTOMERS, SUPPLIERS, DUES }

    public enum Status { WAITING, RUNNING, DONE, FAILED }

    /** How far an import has got: the records it has for the page, and how many are dealt with. */
    public interface Progress {
        void total(int total);

        void done(int done);
    }

    /** The import's work: reads and saves, telling {@code progress} as it goes; answers what the page shows. */
    @FunctionalInterface
    public interface Work {
        Object run(Progress progress);
    }

    /**
     * A job as its page follows it. {@code result} is the import's answer once it's DONE (as the
     * import's own request answers); {@code error} and {@code errorStatus} say why it FAILED.
     */
    public record View(String id, Kind kind, Status status, int done, int total, Object result, String error,
                       Integer errorStatus) {}

    /** Seconds the import's request waits for its job unless it says otherwise ({@code wait}): what it did before. */
    public static final String WAIT = "25";
    private static final int MAX_WAIT_SECONDS = 25;
    /** A running job's row is touched this often; one left alone this long stopped with its server. */
    private static final Duration BEAT = Duration.ofSeconds(30);
    static final Duration STALE = Duration.ofMinutes(2);
    /** Finished jobs answered from memory this long (then from their row). */
    private static final Duration KEEP = Duration.ofMinutes(30);
    /** Progress is written to the row at most this often. */
    private static final long WRITE_EVERY_MS = 1_000;
    static final String STOPPED = "This import stopped before it finished (the server restarted). Import the file again:"
            + " what's already in is skipped.";

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final int perFirm;
    private final int max;
    private final ThreadPoolExecutor workers;
    private final ScheduledExecutorService beat;

    /** This server's jobs, waiting, running, and finished within {@link #KEEP}. */
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();
    // Guarded by this: the firms with a job running, each with its jobs waiting behind it; how many
    // each firm has running or waiting; and how many the server has.
    private final Map<Long, Deque<Job>> waiting = new HashMap<>();
    private final Map<Long, Integer> ofFirm = new HashMap<>();
    private int going;

    public ImportJobs(JdbcTemplate jdbc, ObjectMapper objectMapper,
                      @Value("${app.imports.at-once:2}") int atOnce,
                      @Value("${app.imports.per-firm:2}") int perFirm,
                      @Value("${app.imports.max:8}") int max) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.perFirm = Math.max(1, perFirm);
        this.max = Math.max(1, max);
        int threads = Math.max(1, atOnce);
        this.workers = new ThreadPoolExecutor(threads, threads, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(),
                threads("munim-import"));
        this.beat = Executors.newSingleThreadScheduledExecutor(threads("munim-import-beat"));
        beat.scheduleWithFixedDelay(this::touchRunning, BEAT.toSeconds(), BEAT.toSeconds(), TimeUnit.SECONDS);
    }

    private static ThreadFactory threads(String name) {
        AtomicInteger n = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, name + "-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    /** The server is stopping: its unfinished jobs say so (best effort), so their pages stop waiting. */
    @PreDestroy
    void stop() {
        beat.shutdownNow();
        workers.shutdownNow();
        for (Job job : jobs.values()) {
            if (job.status == Status.DONE || job.status == Status.FAILED) continue;
            job.error = STOPPED;
            job.errorStatus = 503;
            job.end(Status.FAILED);
        }
    }

    /**
     * Runs {@code work} as an import of the signed-in person in their firm, and waits up to {@code
     * waitSeconds} (at most 25) for it: 201 with its answer when it's done by then, its error as this
     * request's own when it failed, else 202 with the job to follow ({@link #view}). The upload is read
     * into memory first ({@link #keep}): its own copy is deleted once this request ends.
     */
    public ResponseEntity<Object> run(UserPrincipal principal, Kind kind, int waitSeconds, Work work) {
        Job job = start(principal.getShopId(), principal.getUserId(), kind, work);
        try {
            Object result = job.finished.get(Math.max(0, Math.min(MAX_WAIT_SECONDS, waitSeconds)), TimeUnit.SECONDS);
            return ResponseEntity.status(HttpStatus.CREATED).body(result);
        } catch (TimeoutException e) {
            return ResponseEntity.accepted().body(job.view());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ResponseEntity.accepted().body(job.view());
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException failure) throw failure;
            throw new IllegalStateException("Import failed", e.getCause());
        }
    }

    /** The person's job {@code id} in their firm, from this server's memory or its row; 404 if there's none. */
    public View view(Long shopId, Long userId, String id) {
        Job job = jobs.get(id);
        if (job != null) {
            if (!job.shopId.equals(shopId) || !job.userId.equals(userId)) throw notFound();
            return job.view();
        }
        List<View> rows = jdbc.query("""
                SELECT kind, status, done, total, result, error, error_status, updated_at FROM import_jobs
                 WHERE id = ? AND shop_id = ? AND user_id = ?""", (rs, n) -> {
            Status status = Status.valueOf(rs.getString("status"));
            Timestamp touched = rs.getTimestamp("updated_at");
            boolean gone = (status == Status.WAITING || status == Status.RUNNING)
                    && touched.toInstant().isBefore(Instant.now().minus(STALE));
            Kind kind = Kind.valueOf(rs.getString("kind"));
            if (gone) return new View(id, kind, Status.FAILED, rs.getInt("done"), rs.getInt("total"), null, STOPPED, 503);
            String result = rs.getString("result");
            return new View(id, kind, status, rs.getInt("done"), rs.getInt("total"), result != null ? readJson(result) : null,
                    rs.getString("error"), rs.getObject("error_status", Integer.class));
        }, id, shopId, userId);
        if (rows.isEmpty()) throw notFound();
        return rows.get(0);
    }

    private static ResourceNotFoundException notFound() {
        return new ResourceNotFoundException("This import can't be found any more. Check the list: what was imported is there.");
    }

    /**
     * An uploaded file read into memory, for the job to read after the request has ended (the upload's
     * own temporary file is deleted then). The upload limit (10 MB) bounds it.
     */
    public static MultipartFile keep(MultipartFile upload) {
        try {
            return new KeptFile(upload.getName(), upload.getOriginalFilename(), upload.getContentType(), upload.getBytes());
        } catch (IOException e) {
            throw new BadRequestException("The file couldn't be read. Please try again.");
        }
    }

    // ------------------------------------------------------------------------------- running

    private Job start(Long shopId, Long userId, Kind kind, Work work) {
        // Its own copy of the sign-in: the request's is cleared once it answers.
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(SecurityContextHolder.getContext().getAuthentication());
        Job job = new Job(shopId, userId, kind, work, context);
        synchronized (this) {
            int firm = ofFirm.getOrDefault(shopId, 0);
            if (firm >= perFirm) {
                throw new ConflictException("Another import is still going in this firm. Wait for it to finish, then import"
                        + " this file.");
            }
            if (going >= max) throw new ConflictException("Many imports are going right now. Please try again in a minute.");
            ofFirm.put(shopId, firm + 1);
            going++;
        }
        prune();
        jobs.put(job.id, job);
        job.insert();
        // A firm with no job running runs this one now; otherwise it waits behind the firm's running one.
        boolean now;
        synchronized (this) {
            Deque<Job> queue = waiting.get(shopId);
            now = queue == null;
            if (now) waiting.put(shopId, new ArrayDeque<>());
            else queue.add(job);
        }
        if (now) workers.execute(() -> runJob(job));
        return job;
    }

    private void runJob(Job job) {
        SecurityContextHolder.setContext(job.context);
        try {
            job.status = Status.RUNNING;
            job.write(true);
            Object result = job.work.run(job);
            job.result = result;
            job.done = Math.max(job.done, job.total);
            job.end(Status.DONE);
            job.finished.complete(result);
        } catch (Throwable t) {
            job.failed(t);
            job.end(Status.FAILED);
            job.finished.completeExceptionally(t);
        } finally {
            job.work = null;
            job.endedAt = Instant.now();
            SecurityContextHolder.clearContext();
            next(job.shopId);
        }
    }

    /** The firm's next waiting job, if any, now that its running one has ended. */
    private void next(Long shopId) {
        Job next;
        synchronized (this) {
            going--;
            int firm = ofFirm.getOrDefault(shopId, 1) - 1;
            if (firm <= 0) ofFirm.remove(shopId); else ofFirm.put(shopId, firm);
            Deque<Job> queue = waiting.get(shopId);
            next = queue != null ? queue.poll() : null;
            if (next == null) waiting.remove(shopId);
        }
        if (next != null) {
            Job job = next;
            workers.execute(() -> runJob(job));
        }
    }

    /** Forgets finished jobs older than {@link #KEEP}: their rows still answer. */
    private void prune() {
        Instant before = Instant.now().minus(KEEP);
        jobs.values().removeIf(j -> j.endedAt != null && j.endedAt.isBefore(before));
    }

    /** Every half minute: the rows of this server's running jobs are touched, so other servers know they're alive. */
    private void touchRunning() {
        List<String> ids = jobs.values().stream()
                .filter(j -> j.status == Status.WAITING || j.status == Status.RUNNING).map(j -> j.id).toList();
        if (ids.isEmpty()) return;
        try {
            jdbc.update("UPDATE import_jobs SET updated_at = now() WHERE id = ANY (?)",
                    ps -> ps.setArray(1, ps.getConnection().createArrayOf("varchar", ids.toArray())));
        } catch (RuntimeException e) {
            log.warn("Import jobs not touched: {}", e.toString());
        }
    }

    private JsonNode readJson(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (RuntimeException e) {
            log.warn("Import answer unreadable: {}", e.toString());
            return null;
        }
    }

    /** One import: what it is, whose, how far it's got, and how it ended. Its own {@link Progress}. */
    private final class Job implements Progress {
        final String id = UUID.randomUUID().toString();
        final Long shopId;
        final Long userId;
        final Kind kind;
        /** Let go once run: it holds the upload, and a finished job is kept a while for its answer. */
        volatile Work work;
        final SecurityContext context;
        final CompletableFuture<Object> finished = new CompletableFuture<>();
        volatile Status status = Status.WAITING;
        volatile int total;
        volatile int done;
        volatile Object result;
        volatile String error;
        volatile Integer errorStatus;
        volatile Instant endedAt;
        private long writtenAt;

        Job(Long shopId, Long userId, Kind kind, Work work, SecurityContext context) {
            this.shopId = shopId;
            this.userId = userId;
            this.kind = kind;
            this.work = work;
            this.context = context;
        }

        @Override
        public void total(int total) {
            this.total = total;
            write(false);
        }

        @Override
        public void done(int done) {
            this.done = done;
            write(false);
        }

        View view() {
            return new View(id, kind, status, done, total, result, error, errorStatus);
        }

        /** What the page says when the import failed: the import's own refusal, or a reference to the log. */
        void failed(Throwable t) {
            if (t instanceof BadRequestException || t instanceof ConflictException) {
                errorStatus = t instanceof BadRequestException ? 400 : 409;
                error = t.getMessage();
            } else if (t instanceof ForbiddenException) {
                errorStatus = 403;
                error = t.getMessage();
            } else if (t instanceof ResourceNotFoundException) {
                errorStatus = 404;
                error = t.getMessage();
            } else {
                String ref = Long.toString(ThreadLocalRandom.current().nextLong(0x100000000L), 36);
                log.error("Import failed, ref {}", ref, t);
                errorStatus = 500;
                error = "Something went wrong on our side. Please try again (ref " + ref + ").";
            }
        }

        /** The job's row, made as it starts; a day's old rows go with it (one statement). */
        void insert() {
            try {
                jdbc.update("""
                        WITH old AS (DELETE FROM import_jobs WHERE created_at < now() - interval '1 day')
                        INSERT INTO import_jobs (id, shop_id, user_id, kind, status, done, total, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, 0, 0, now(), now())""", id, shopId, userId, kind.name(), status.name());
            } catch (RuntimeException e) {
                log.warn("Import job {} not written: {}", id, e.toString());
            }
        }

        /**
         * How far it's got, on its row: at most once a second unless {@code now}, and never from inside
         * the import's own transaction (it would only show once that commits); this server answers
         * from memory meanwhile.
         */
        void write(boolean now) {
            long at = System.currentTimeMillis();
            if (!now && at - writtenAt < WRITE_EVERY_MS) return;
            if (TransactionSynchronizationManager.isActualTransactionActive()) return;
            writtenAt = at;
            try {
                jdbc.update("UPDATE import_jobs SET status = ?, done = ?, total = ?, updated_at = now() WHERE id = ?",
                        status.name(), done, total, id);
            } catch (RuntimeException e) {
                log.warn("Import job {} progress not written: {}", id, e.toString());
            }
        }

        /** How it ended ({@code end}), with its answer or error: on its row first, then for this server's pages. */
        void end(Status end) {
            String json = null;
            if (result != null) {
                try {
                    json = objectMapper.writeValueAsString(result);
                } catch (RuntimeException e) {
                    log.warn("Import job {} answer not written: {}", id, e.toString());
                }
            }
            try {
                jdbc.update("""
                        UPDATE import_jobs SET status = ?, done = ?, total = ?, result = ?, error = ?, error_status = ?,
                               updated_at = now() WHERE id = ?""",
                        end.name(), done, total, json, error, errorStatus, id);
            } catch (RuntimeException e) {
                log.warn("Import job {} end not written: {}", id, e.toString());
            }
            status = end;
        }
    }

    /** An upload's name, type and bytes, kept after its request ({@link #keep}). */
    private static final class KeptFile implements MultipartFile {
        private final String name;
        private final String originalFilename;
        private final String contentType;
        private final byte[] bytes;

        KeptFile(String name, String originalFilename, String contentType, byte[] bytes) {
            this.name = name;
            this.originalFilename = originalFilename;
            this.contentType = contentType;
            this.bytes = bytes;
        }

        @Override public String getName() { return name; }
        @Override public String getOriginalFilename() { return originalFilename; }
        @Override public String getContentType() { return contentType; }
        @Override public boolean isEmpty() { return bytes.length == 0; }
        @Override public long getSize() { return bytes.length; }
        @Override public byte[] getBytes() { return bytes; }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(bytes); }

        @Override
        public void transferTo(File dest) throws IOException {
            Files.write(dest.toPath(), bytes);
        }
    }
}
