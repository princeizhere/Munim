/**
 * The rule for a new password, as the server checks it (ValidPassword): at least
 * MIN_PASSWORD characters and not one of the most used passwords. Only new passwords:
 * an older, shorter one still signs in.
 */
export const MIN_PASSWORD = 8;

/** Shown under or in every field where a password is chosen. */
export const PASSWORD_RULE = `At least ${MIN_PASSWORD} characters, not a common password`;
