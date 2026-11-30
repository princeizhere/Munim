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
 * A quantity in a request (see {@link Quantities}): more than 0, at most 3 decimals, at most
 * 1 crore, with one plain message for whichever rule it breaks. {@code signed} allows a
 * negative change (an adjustment); a missing value is left to {@code @NotNull}.
 */
@Target({ElementType.FIELD, ElementType.TYPE_USE})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = ValidQuantity.Check.class)
public @interface ValidQuantity {

    String message() default "Enter a valid quantity";

    boolean signed() default false;

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Check implements ConstraintValidator<ValidQuantity, BigDecimal> {

        private boolean signed;

        @Override
        public void initialize(ValidQuantity annotation) {
            signed = annotation.signed();
        }

        @Override
        public boolean isValid(BigDecimal value, ConstraintValidatorContext context) {
            if (value == null) return true;
            String problem = signed ? Quantities.sizeProblem(value) : Quantities.problem(value);
            if (problem == null) return true;
            context.disableDefaultConstraintViolation();
            context.buildConstraintViolationWithTemplate(problem).addConstraintViolation();
            return false;
        }
    }
}
