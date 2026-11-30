package com.server.controller;

import com.server.dto.auth.UpdateStatusRequest;
import com.server.dto.people.*;
import com.server.security.UserPrincipal;
import com.server.service.MediaService;
import com.server.service.PeopleService;
import com.server.service.StaffRoleService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * People — everyone who works for the owner, and which of the owner's firms each
 * may open with what role. An account route (works across firms); requires
 * STAFF_MANAGE (SecurityConfig): the owner, across all their firms, or a Manager, in the
 * firms where they're Manager (PeopleService keeps each to their own).
 */
@RestController
@RequestMapping("/api/v1/people")
@RequiredArgsConstructor
public class PeopleController {

    private final PeopleService peopleService;
    private final MediaService mediaService;
    private final StaffRoleService staffRoleService;

    /** The owner's own roles, what the built-in ones may do, and which firms the caller gives roles in. */
    @GetMapping("/roles")
    public StaffRolesResponse roles(@AuthenticationPrincipal UserPrincipal principal) {
        return staffRoleService.list(principal.getUserId());
    }

    @PostMapping("/roles")
    public ResponseEntity<StaffRolesResponse.Role> createRole(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody StaffRoleRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(staffRoleService.create(principal.getUserId(), request));
    }

    @PutMapping("/roles/{roleId}")
    public StaffRolesResponse.Role updateRole(@AuthenticationPrincipal UserPrincipal principal,
                                                                    @PathVariable Long roleId,
                                                                    @Valid @RequestBody StaffRoleRequest request) {
        return staffRoleService.update(principal.getUserId(), roleId, request);
    }

    @DeleteMapping("/roles/{roleId}")
    public ResponseEntity<Void> deleteRole(@AuthenticationPrincipal UserPrincipal principal, @PathVariable Long roleId) {
        staffRoleService.delete(principal.getUserId(), roleId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping
    public List<PersonResponse> list(@AuthenticationPrincipal UserPrincipal principal) {
        return peopleService.list(principal.getUserId());
    }

    @PostMapping
    public ResponseEntity<PersonResponse> create(@AuthenticationPrincipal UserPrincipal principal,
                                                 @Valid @RequestBody CreatePersonRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(peopleService.create(principal.getUserId(), request));
    }

    @PutMapping("/{id}/firms")
    public PersonResponse setFirms(@AuthenticationPrincipal UserPrincipal principal, @PathVariable Long id,
                                   @Valid @RequestBody SetPersonFirmsRequest request) {
        return peopleService.setFirms(principal.getUserId(), id, request);
    }

    @PatchMapping("/{id}/status")
    public PersonResponse setStatus(@AuthenticationPrincipal UserPrincipal principal, @PathVariable Long id,
                                    @Valid @RequestBody UpdateStatusRequest request) {
        return peopleService.setActive(principal.getUserId(), id, request.getActive());
    }

    @PatchMapping("/{id}/password")
    public ResponseEntity<Void> setPassword(@AuthenticationPrincipal UserPrincipal principal, @PathVariable Long id,
                                            @Valid @RequestBody SetPasswordRequest request) {
        peopleService.setPassword(principal.getUserId(), id, request.getPassword());
        return ResponseEntity.noContent().build();
    }

    /** Deletes a staff member (their past bills and payments are kept). */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> remove(@AuthenticationPrincipal UserPrincipal principal, @PathVariable Long id) {
        peopleService.remove(principal.getUserId(), id);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id}/avatar")
    public ResponseEntity<Void> removeAvatar(@AuthenticationPrincipal UserPrincipal principal, @PathVariable Long id) {
        // Checked and done in one transaction, the person's row locked throughout.
        mediaService.removeStaffAvatar(id, () -> peopleService.checkAccountChange(principal.getUserId(), id));
        return ResponseEntity.noContent().build();
    }
}
