package com.server.dto.bill;

import java.math.BigDecimal;

/**
 * The Bill Ledger's figures over every bill of the firm, worked out in SQL so the page
 * never has to load all bills: what active bills still have due, how many of them,
 * bills made this month that are now cancelled, and the average days from a fully
 * paid bill to its last payment (over bills made in the last 4 months).
 */
public record BillSummary(BigDecimal totalReceivables, long outstandingBills, long cancelledThisMonth,
                          BigDecimal avgSettlementDays) {}
