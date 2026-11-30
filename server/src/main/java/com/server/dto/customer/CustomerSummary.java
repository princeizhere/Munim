package com.server.dto.customer;

import java.math.BigDecimal;

/**
 * The Customers page's figures over every customer a search finds (all of them with none), worked
 * out in SQL so the page never loads the whole list: how many, how many owe something, and what
 * they owe together.
 */
public record CustomerSummary(long customers, long withDues, BigDecimal totalDue) {}
