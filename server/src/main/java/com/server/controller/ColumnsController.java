package com.server.controller;

import com.server.dto.columns.ColumnDef;
import com.server.exception.BadRequestException;
import com.server.exception.ForbiddenException;
import com.server.security.UserPrincipal;
import com.server.service.FirmColumnsService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * The firm's columns on its list pages (owner, 16 Nov 2026). Everyone in the firm reads them (every list
 * shows them); only the Owner and Managers change them (owner, 16 Nov 2026), with that list's edit permission.
 */
@RestController
@RequestMapping("/api/v1/columns")
@RequiredArgsConstructor
public class ColumnsController {

    private static final Map<String, String> EDIT = Map.of(
            "products", "PRODUCTS_MANAGE",
            "inventory", "INVENTORY_MANAGE",
            "customers", "CUSTOMERS_MANAGE",
            "suppliers", "SUPPLIERS_MANAGE",
            "bills", "BILLS_MANAGE");

    private final FirmColumnsService columns;

    @GetMapping
    public ResponseEntity<Map<String, List<ColumnDef>>> all(@AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(columns.all(principal.getShopId()));
    }

    @PutMapping("/{page}")
    public ResponseEntity<List<ColumnDef>> save(@AuthenticationPrincipal UserPrincipal principal,
                                                @PathVariable String page,
                                                @RequestBody List<ColumnDef> body) {
        String needs = EDIT.get(page);
        if (needs == null) throw new BadRequestException("There's no list called " + page + ".");
        boolean leads = "OWNER".equals(principal.getRole()) || "MANAGER".equals(principal.getRole());
        if (!leads || !holds(needs)) {
            throw new ForbiddenException("Only the Owner or a Manager changes the columns of this list.");
        }
        return ResponseEntity.ok(columns.save(principal.getShopId(), principal.getUserId(), page, body));
    }

    private static boolean holds(String authority) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> authority.equals(a.getAuthority()));
    }
}
