package com.server.dto.importer;

import java.math.BigDecimal;

/** Opening stock of a product in one godown; {@code warehouse} null = the firm's default godown. */
public record ImportStock(String warehouse, BigDecimal quantity) {
}
