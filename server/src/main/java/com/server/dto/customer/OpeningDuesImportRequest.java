package com.server.dto.customer;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** The lines the review screen of Import Dues saves: each one a paper bill of a customer of the firm. */
@Data
public class OpeningDuesImportRequest {

    @NotEmpty(message = "Add at least one bill")
    @Size(max = 1000, message = "Save at most 1,000 bills at a time")
    @Valid
    private List<Line> lines;

    /**
     * Munim numbers each one as it's saved (OpeningDueNumberGenerator): a "reference" an older
     * client still sends is ignored (28 Oct 2026).
     */
    @Data
    @JsonIgnoreProperties("reference")
    public static class Line {
        @NotNull(message = "Pick the customer")
        private Long customerId;

        /** The bill number the photo showed (DuesPhotoReadResponse.Line#writtenRef), sent back as read; null for none. */
        @Size(max = 60, message = "A bill number is at most 60 characters")
        private String writtenRef;

        private LocalDate billDate;

        @NotNull(message = "Enter the amount")
        @Positive(message = "The amount must be more than 0")
        private BigDecimal amount;

        /** PHOTO (read from a photo) or TYPED (entered by hand in the review). */
        @Pattern(regexp = "PHOTO|TYPED", message = "Unknown source")
        private String source;

        /**
         * The firm's own Customers columns' values for the customer, by column key, as the review shows them
         * (owner, 22 Nov 2026): each one that fits its column is saved on the customer (a later line's wins);
         * a column left out keeps the customer's own. Keys not of the signed-in firm's columns are ignored.
         */
        @Size(max = 10, message = "At most 10 columns of your own")
        private java.util.Map<String, String> own;
    }
}
