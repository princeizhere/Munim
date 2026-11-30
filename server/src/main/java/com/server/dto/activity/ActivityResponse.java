package com.server.dto.activity;

import com.server.service.ActivityChanges.Change;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;

import java.util.List;

/** One activity-log entry: "Imran (Cashier) created a bill · B-2026-0012 · Ram Traders · Rs 5,000". */
@Data
@AllArgsConstructor
@Builder
public class ActivityResponse {
    private Long id;
    private String at;
    /** Null for someone who wasn't signed in (an online catalogue order). */
    private Long userId;
    private String actorName;
    /** OWNER, MANAGER, CASHIER, ..., ADMIN (the Munim team) or CUSTOMER (online catalogue). */
    private String actorRole;
    private String area;
    private String areaLabel;
    private String action;
    /** What they did, after their name: "created a bill". */
    private String label;
    private String entityType;
    private Long entityId;
    private String summary;
    private List<Change> changes;
    /** The admin view and a staff member's history only: the firm it happened in (several, for a step logged in each). */
    private Long shopId;
    private String shopName;
}
