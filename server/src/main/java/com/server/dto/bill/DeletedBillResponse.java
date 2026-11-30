package com.server.dto.bill;

import com.server.dto.activity.ActivityResponse;

import java.util.List;

/**
 * One deleted bill, read-only: who deleted it, when and why (required since 30 Oct 2026; null for one deleted before with none), the bill as it
 * was, and everything done to it, oldest first, ending with the delete. {@code id} is its activity
 * entry's; {@code billId} the id the bill had. {@code fullCopy} is false for a bill deleted before
 * 29 Oct 2026, whose entry kept less (no units, line totals, subtotal or returns).
 */
public record DeletedBillResponse(Long id, Long billId, String deletedByName, String deletedByRole, String deletedAt,
                                  String reason, boolean fullCopy, DeletedBillCopy bill,
                                  List<ActivityResponse> history) {}
