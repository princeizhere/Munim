package com.server.controller;

import com.server.dto.bill.PublicBillResponse;
import com.server.exception.ResourceNotFoundException;
import com.server.security.ClientIp;
import com.server.service.PublicRateLimiter;
import com.server.service.WhatsAppService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/**
 * A shared bill, opened by its customer from WhatsApp (no sign-in): the bill and its PDF.
 * The token in the link is the only key, so unknown, expired and deleted all answer 404.
 * Responses are never indexed, cached or sent as a Referer, and each visitor is rate-limited.
 */
@RestController
@RequestMapping("/api/v1/public/bills/{token}")
@RequiredArgsConstructor
public class PublicBillController {

    private static final int VIEWS_PER_MINUTE = 60;

    private final WhatsAppService whatsAppService;
    private final PublicRateLimiter rateLimiter;
    private final ClientIp clientIp;

    @GetMapping
    public ResponseEntity<PublicBillResponse> bill(@PathVariable String token, HttpServletRequest request) {
        limit(request);
        PublicBillResponse bill = whatsAppService.publicBill(token)
                .orElseThrow(() -> new ResourceNotFoundException("This bill link doesn't work any more."));
        return ResponseEntity.ok().headers(privateHeaders()).body(bill);
    }

    @GetMapping("/pdf")
    public ResponseEntity<byte[]> pdf(@PathVariable String token, HttpServletRequest request) {
        limit(request);
        WhatsAppService.Pdf pdf = whatsAppService.pdfForLink(token)
                .orElseThrow(() -> new ResourceNotFoundException("This bill link doesn't work any more."));
        HttpHeaders headers = privateHeaders();
        headers.set(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + pdf.fileName() + "\"");
        return ResponseEntity.ok().headers(headers).contentType(MediaType.APPLICATION_PDF).body(pdf.bytes());
    }

    private void limit(HttpServletRequest request) {
        if (!rateLimiter.allow("bill-link:" + ClientIp.hash(clientIp.of(request)), VIEWS_PER_MINUTE, 60_000)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many requests. Try again in a minute.");
        }
    }

    private static HttpHeaders privateHeaders() {
        HttpHeaders h = new HttpHeaders();
        h.set("X-Robots-Tag", "noindex, nofollow, noarchive");
        h.set("Referrer-Policy", "no-referrer");
        h.setCacheControl("private, no-store");
        return h;
    }
}
