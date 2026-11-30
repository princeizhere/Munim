package com.server.controller;

import com.server.security.UserPrincipal;
import com.server.service.ImportJobs;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * An import going on in the background ({@link ImportJobs}): how far it's got, and its answer once
 * it's done. Only the person who started it, in that firm, sees it.
 */
@RestController
@RequestMapping("/api/v1/imports")
@RequiredArgsConstructor
public class ImportJobController {

    private final ImportJobs importJobs;

    @GetMapping("/{id}")
    public ImportJobs.View get(@AuthenticationPrincipal UserPrincipal principal, @PathVariable String id) {
        return importJobs.view(principal.getShopId(), principal.getUserId(), id);
    }
}
