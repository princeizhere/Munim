package com.server.util;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/**
 * A new password, wherever one is chosen or set: at least {@link #MIN_LENGTH} characters, at
 * most 72 bytes (all that BCrypt reads), and not one of the passwords people use most. Only new
 * passwords: signing in never checks it, so a password from before the rule keeps working. A
 * missing or empty value is left to {@code @NotBlank} (some forms leave it empty on purpose).
 */
@Target({ElementType.FIELD, ElementType.TYPE_USE})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = ValidPassword.Check.class)
public @interface ValidPassword {

    int MIN_LENGTH = 8;

    String message() default "Choose a stronger password";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Check implements ConstraintValidator<ValidPassword, String> {

        /** The most used passwords of 8 or more characters, lowercase (shorter ones fail on length). */
        private static final Set<String> COMMON = Set.of(
                "password", "password1", "password12", "password123", "password@123", "passw0rd", "p@ssw0rd",
                "12345678", "123456789", "1234567890", "0123456789", "87654321", "987654321", "9876543210",
                "11111111", "00000000", "88888888", "99999999", "12341234", "11223344", "12121212", "1q2w3e4r",
                "1qaz2wsx", "qwertyui", "qwerty12", "qwerty123", "qwertyuiop", "asdfghjk", "asdfghjkl", "zxcvbnm1",
                "abcd1234", "abc12345", "abcdefgh", "aa123456", "a1b2c3d4", "iloveyou", "iloveyou1", "sunshine",
                "princess", "football", "baseball", "superman", "welcome1", "welcome123", "admin123", "admin@123",
                "letmein1", "trustno1", "changeme", "computer", "internet", "whatever", "starwars", "michael1",
                "india123", "india@123", "bharat123", "jaishreeram", "jaishriram", "jaimatadi", "omsairam",
                "krishna123", "ganesh123", "hanuman123", "sairam123", "mahadev123", "shivshakti", "lakshmi123",
                "munim123", "munim@123", "vyapaar123", "shop1234", "shop@123", "business", "business1");

        @Override
        public boolean isValid(String value, ConstraintValidatorContext context) {
            if (value == null || value.isEmpty()) return true;
            String problem = problem(value);
            if (problem == null) return true;
            context.disableDefaultConstraintViolation();
            context.buildConstraintViolationWithTemplate(problem).addConstraintViolation();
            return false;
        }

        /** What's wrong with the password, or null when it can be used. */
        static String problem(String password) {
            if (password.length() < MIN_LENGTH) return "Use at least " + MIN_LENGTH + " characters for the password";
            if (password.getBytes(StandardCharsets.UTF_8).length > 72) return "Password is too long: use at most 72 characters.";
            String p = password.toLowerCase(Locale.ROOT);
            if (COMMON.contains(p) || p.chars().distinct().count() == 1) {
                return "That password is too easy to guess. Choose another.";
            }
            return null;
        }
    }
}
