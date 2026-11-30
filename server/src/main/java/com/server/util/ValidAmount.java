package com.server.util;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.math.BigDecimal;

/**
 * Money in a request (a payment, a paid amount, a discount, a due): rupees and paise, at most 2
 * decimals (1.50 and 1.500 are the same). The money columns keep 2, so a third decimal would be
 * rounded away by each column on its own, and a bill's paid and due would no longer add up to its
 * total. JacksonConfig has already refused anything huge or with more than 4 decimals; a missing
 * value is left to {@code @NotNull}. Quantities have their own rule ({@link ValidQuantity}).
 */
@Target({ElementType.FIELD, ElementType.TYPE_USE})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = ValidAmount.Check.class)
public @interface ValidAmount {

    String message() default "An amount can have at most 2 decimals (paise)";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Check implements ConstraintValidator<ValidAmount, BigDecimal> {

        @Override
        public boolean isValid(BigDecimal value, ConstraintValidatorContext context) {
            return value == null || value.stripTrailingZeros().scale() <= 2;
        }
    }
}
