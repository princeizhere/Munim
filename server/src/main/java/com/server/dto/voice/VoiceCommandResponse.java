package com.server.dto.voice;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class VoiceCommandResponse {
    private String action;        // ADD, REMOVE, EDIT_QTY, EDIT_PRICE, REMOVE_LAST, UNKNOWN
    private String productName;   // extracted product name
    private Long productId;       // matched product ID (null if not found)
    private String matchedName;   // actual product name from DB
    private BigDecimal quantity;  // extracted quantity (2.5 for "dhai kilo")
    private BigDecimal price;     // extracted price
    private String originalText;  // original transcribed text
    private boolean matched;      // whether product was found in DB
    private String message;       // human-readable summary
}
