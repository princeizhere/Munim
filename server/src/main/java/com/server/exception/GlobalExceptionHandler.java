package com.server.exception;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataIntegrityViolationException;
import jakarta.validation.ConstraintViolation;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.server.ResponseStatusException;

import java.sql.SQLException;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** Unique indexes whose clash has a better message than the general one. */
    private static final Map<String, String> CLASHES = Map.of(
            "uk_firm_requests_utr", "This transaction ID has already been used.",
            "uk_subscription_payments_reference", "A payment with this reference is already recorded for this firm.",
            "uk_subscription_payments_gateway_payment", "This payment is already counted.",
            "uk_customers_shop_phone", "This phone number already belongs to another customer.",
            "uk_users_email_lower", "Email already registered",
            "users_email_key", "Email already registered");

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<Map<String, Object>> handleNotFound(ResourceNotFoundException ex) {
        return buildResponse(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(BadRequestException.class)
    public ResponseEntity<Map<String, Object>> handleBadRequest(BadRequestException ex) {
        return buildResponse(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(InsufficientStockException.class)
    public ResponseEntity<Map<String, Object>> handleInsufficientStock(InsufficientStockException ex) {
        return buildResponse(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<Map<String, Object>> handleConflict(ConflictException ex) {
        return buildResponse(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(PaymentsOffException.class)
    public ResponseEntity<Map<String, Object>> handlePaymentsOff(PaymentsOffException ex) {
        return buildResponse(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
    }

    @ExceptionHandler(ForbiddenException.class)
    public ResponseEntity<Map<String, Object>> handleForbidden(ForbiddenException ex) {
        return buildResponse(HttpStatus.FORBIDDEN, ex.getMessage());
    }

    /** Two-step sign-in wants the code: its status, with a code saying whether at sign-in or again. */
    @ExceptionHandler(TwoStepException.class)
    public ResponseEntity<Map<String, Object>> handleTwoStep(TwoStepException ex) {
        ResponseEntity<Map<String, Object>> response = buildResponse(ex.getStatus(), ex.getMessage());
        response.getBody().put("code", ex.getCode());
        return response;
    }

    /**
     * A field the request got wrong. One wrong field's message is the error itself ("Selling price
     * can have at most 8 digits and 2 decimals"), so a page that shows only the error says why.
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException ex) {
        Map<String, String> errors = new HashMap<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            errors.put(error.getField(), ownWords(error));
        }
        Map<String, Object> body = new HashMap<>();
        body.put("timestamp", Instant.now().toString());
        body.put("status", HttpStatus.BAD_REQUEST.value());
        String only = errors.size() == 1 ? errors.values().iterator().next() : null;
        body.put("error", only != null && !only.isBlank() ? only : "Please check the details and try again.");
        body.put("details", errors);
        return ResponseEntity.badRequest().body(body);
    }

    /**
     * A field's message in Munim's words. A constraint with its own message keeps it; one left on the
     * validator's default ("size must be between 0 and 150", "must not be blank") gets a short line
     * by its kind instead (owner, 12 Nov 2026: never the library's text).
     */
    static String ownWords(FieldError error) {
        String template = null;
        try {
            if (error.contains(ConstraintViolation.class)) template = error.unwrap(ConstraintViolation.class).getMessageTemplate();
        } catch (IllegalArgumentException ignored) {
            // not from a constraint: a binding error, below
        }
        boolean libraryDefault = template == null
                || template.startsWith("{jakarta.validation.") || template.startsWith("{org.hibernate.validator.");
        if (!libraryDefault && error.getDefaultMessage() != null && !error.getDefaultMessage().isBlank()) {
            return error.getDefaultMessage();
        }
        String kind = error.getCode() == null ? "" : error.getCode();
        return switch (kind) {
            case "NotBlank", "NotNull", "NotEmpty" -> "Please fill in all the required details.";
            case "Size", "Length" -> "A value is too long or too short.";
            case "Min", "Max", "DecimalMin", "DecimalMax", "Positive", "PositiveOrZero", "Negative", "NegativeOrZero",
                 "Digits", "Range" -> "A number is out of range.";
            case "Email" -> "Please enter a valid email address.";
            case "Pattern" -> "A value isn't in the right format.";
            case "Past", "PastOrPresent", "Future", "FutureOrPresent" -> "A date isn't right.";
            default -> "Please check the details and try again.";
        };
    }

    /** @PreAuthorize denials — without this the catch-all below would turn them into a 500. */
    @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> handleAccessDenied(org.springframework.security.access.AccessDeniedException ex) {
        return buildResponse(HttpStatus.FORBIDDEN, "You don't have permission to do this");
    }

    /**
     * A body that isn't valid JSON, or doesn't fit the fields (text where a number goes). An
     * amount out of bounds says so, without repeating the number (it can be huge).
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> handleUnreadable(HttpMessageNotReadableException ex) {
        for (Throwable t = ex.getCause(); t != null; t = t.getCause()) {
            if (t instanceof InvalidAmountException) return buildResponse(HttpStatus.BAD_REQUEST, InvalidAmountException.MESSAGE);
            if (t instanceof RequestTooLargeException tooLarge) return handleRequestTooLarge(tooLarge);
        }
        return buildResponse(HttpStatus.BAD_REQUEST, "The request couldn't be read. Check what was sent and try again.");
    }

    /** A path or query value of the wrong kind ({@code /bills/abc}). */
    @ExceptionHandler(TypeMismatchException.class)
    public ResponseEntity<Map<String, Object>> handleTypeMismatch(TypeMismatchException ex) {
        // Never the parameter's own name (it's the code's): Munim's words only.
        return buildResponse(HttpStatus.BAD_REQUEST, "Something in this link or request isn't right. Please reload and try again.");
    }

    /** A body past its limit (RequestBodyLimitFilter), found while it was being read. */
    @ExceptionHandler(RequestTooLargeException.class)
    public ResponseEntity<Map<String, Object>> handleRequestTooLarge(RequestTooLargeException ex) {
        return buildResponse(HttpStatus.CONTENT_TOO_LARGE, RequestTooLargeException.MESSAGE);
    }

    /** Over spring.servlet.multipart's size limits. */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> handleTooLarge(MaxUploadSizeExceededException ex) {
        return buildResponse(HttpStatus.CONTENT_TOO_LARGE, "That file is too large to upload.");
    }

    /**
     * A database rule refused the save. A clash with a unique index is usually two saves
     * of the same thing at the same moment (the app checks first, so only a race gets
     * here), as is a row still in use: 409. Text too long for its column, a number too large
     * for its column (an amount past what the money columns hold: the requests check their own
     * amounts first), or a missing value, is the request's fault: 400.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Map<String, Object>> handleDataIntegrity(DataIntegrityViolationException ex) {
        String state = sqlState(ex);
        if ("22001".equals(state)) return buildResponse(HttpStatus.BAD_REQUEST, "A value is too long.");
        if ("22003".equals(state)) return buildResponse(HttpStatus.BAD_REQUEST, "An amount is too large.");
        if ("23502".equals(state)) return buildResponse(HttpStatus.BAD_REQUEST, "A required value is missing.");
        if ("23503".equals(state)) {
            return buildResponse(HttpStatus.CONFLICT,
                    "This is still in use elsewhere, so it can't be changed or removed.");
        }
        String detail = String.valueOf(ex.getMostSpecificCause().getMessage());
        for (Map.Entry<String, String> clash : CLASHES.entrySet()) {
            if (detail.contains("\"" + clash.getKey() + "\"")) {
                return buildResponse(HttpStatus.CONFLICT, clash.getValue());
            }
        }
        return buildResponse(HttpStatus.CONFLICT,
                "This was just saved by someone else. Reload and check before trying again.");
    }

    /**
     * A record changed by another save between this one's read and its write (a product's version):
     * rolled back, nothing saved. Edits lock what they change first, so only a race the locks
     * don't cover gets here.
     */
    @ExceptionHandler({org.springframework.dao.OptimisticLockingFailureException.class,
            jakarta.persistence.OptimisticLockException.class})
    public ResponseEntity<Map<String, Object>> handleChangedMeanwhile(Exception ex) {
        log.warn("Changed by another save meanwhile: {}", ex.getMessage());
        return buildResponse(HttpStatus.CONFLICT,
                "Someone else changed this at the same moment. Nothing was saved. Reload and try again.");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleGeneral(Exception ex) {
        // Spring's own refusals (unknown path, wrong method or content type, a missing
        // parameter or file): their own status, never a 500.
        if (ex instanceof ErrorResponse refusal) return handleErrorResponse(refusal);
        // Waited longer than lock_timeout for rows another save holds: rolled back, nothing saved.
        if ("55P03".equals(sqlState(ex))) {
            return buildResponse(HttpStatus.SERVICE_UNAVAILABLE,
                    "Someone else is saving the same records right now. Nothing was saved; please try again.");
        }
        // The details stay in the server log, under a short reference the page shows: an exception's
        // own text can name tables, queries or another service's answer.
        String ref = Long.toString(ThreadLocalRandom.current().nextLong(0x100000000L), 36);
        log.error("Unexpected error, ref {}", ref, ex);
        return buildResponse(HttpStatus.INTERNAL_SERVER_ERROR,
                "Something went wrong on our side. Please try again (ref " + ref + ").");
    }

    private ResponseEntity<Map<String, Object>> handleErrorResponse(ErrorResponse refusal) {
        HttpStatusCode status = refusal.getStatusCode();
        // Munim's own ResponseStatusException (AI busy, an upload kept 30 minutes, a public link's limit):
        // its reason is Munim's words. Exactly that class only: Spring's subclasses carry Spring's words.
        String own = refusal.getClass() == ResponseStatusException.class
                ? ((ResponseStatusException) refusal).getReason() : null;
        String message = own != null && !own.isBlank() ? own : plainFor(status.value());
        Map<String, Object> body = new HashMap<>();
        body.put("timestamp", Instant.now().toString());
        body.put("status", status.value());
        body.put("error", message);
        HttpHeaders headers = new HttpHeaders();
        headers.addAll(refusal.getHeaders()); // Allow, Accept, ...
        return ResponseEntity.status(status).headers(headers).body(body);
    }

    /**
     * A status in Munim's words, never Spring's, a library's or an HTTP reason phrase ("Too Many
     * Requests", "Gone"): the page says what happened and nothing about how the server works
     * (owner, 12 Nov 2026). Also used for errors that reach /error (MunimErrorAttributes).
     */
    public static String plainFor(int status) {
        return switch (status) {
            case 400 -> "The request couldn't be read. Check what was sent and try again.";
            case 401 -> "Please sign in again.";
            case 403 -> "You don't have permission to do this";
            case 404 -> "Not found";
            case 405 -> "This action isn't allowed here";
            case 406, 415 -> "This couldn't be read. Please reload the page and try again.";
            case 408, 504 -> "This took too long. Please try again.";
            case 409 -> "This was just changed by someone else. Reload and try again.";
            case 410 -> "This has expired. Please start again.";
            case 413 -> "That file is too large to upload.";
            case 429 -> "Too many tries. Please wait a minute and try again.";
            case 502, 503 -> "Munim is busy right now. Please try again in a minute.";
            default -> status >= 500 ? "Something went wrong on our side. Please try again."
                    : "This couldn't be done. Please check and try again.";
        };
    }

    /** The SQLSTATE behind a database error, or null. */
    private static String sqlState(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) return sql.getSQLState();
        }
        return null;
    }

    private ResponseEntity<Map<String, Object>> buildResponse(HttpStatus status, String message) {
        Map<String, Object> body = new HashMap<>();
        body.put("timestamp", Instant.now().toString());
        body.put("status", status.value());
        body.put("error", message);
        return ResponseEntity.status(status).body(body);
    }
}
