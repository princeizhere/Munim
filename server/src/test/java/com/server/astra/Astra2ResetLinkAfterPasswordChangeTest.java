package com.server.astra;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * AS-2: AuthService.changePassword ends sessions but never retires the person's unused
 * password links; PasswordTokenService.usable only looks at used_at and expires_at.
 * <p>
 * Correct behaviour: once the owner changes their password, an earlier reset link no longer
 * works (check says invalid, set-password is refused) and the owner's new password still works.
 */
class Astra2ResetLinkAfterPasswordChangeTest extends AstraTestBase {

}
