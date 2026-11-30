package com.server.email;

import com.server.dto.access.LoginLinkResponse;
import com.server.repository.EmailBounceRepository;
import com.server.service.AccountEmails;
import com.server.service.EmailBounces;
import com.server.service.EmailService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Bounced addresses and the code email without SES (22 Nov 2026): an owner SES can't reach isn't
 * "emailed" (the console says why), the sweep copies SES's suppression list, and the Contact us
 * form's code goes out with the code in the subject.
 */
class EmailBouncesUnitTest {

    private static LoginLinkResponse link(String email) {
        return LoginLinkResponse.builder().userId(7L).name("Asha Jain").email(email).token("tok-123")
                .expiresAt("2026-11-25T10:00:00Z").shopName("Jain Traders").build();
    }

    @Test
    void anOwnerOurEmailCantReach_isntEmailed_andTheConsoleSaysWhy() {
        EmailService email = mock(EmailService.class);
        when(email.enabled()).thenReturn(true);
        EmailBounces bounces = mock(EmailBounces.class);
        when(bounces.unreachable("gone@example.com")).thenReturn(true);
        AccountEmails emails = new AccountEmails(email, bounces, "https://munim.example.com", "", "917898229856");

        LoginLinkResponse gone = link("gone@example.com");
        emails.accountReady(gone);
        verify(email, never()).send(anyString(), anyString(), anyString(), anyString());
        assertThat(gone.getEmailedTo()).isNull();
        assertThat(gone.getEmailError()).contains("bounce");

        LoginLinkResponse fine = link("fine@example.com");
        emails.accountReady(fine);
        verify(email).send(eq("fine@example.com"), eq("Set your password to start using Munim"), anyString(), anyString());
        assertThat(fine.getEmailedTo()).isEqualTo("fine@example.com");
        assertThat(fine.getEmailError()).isNull();
    }

    @Test
    void theCodeEmail_carriesTheCodeInItsSubjectAndBody() {
        EmailService email = mock(EmailService.class);
        when(email.enabled()).thenReturn(true);
        AccountEmails emails = new AccountEmails(email, mock(EmailBounces.class), "https://munim.example.com", "", "917898229856");
        emails.sendCode("asha@example.com", "042917");
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> html = ArgumentCaptor.forClass(String.class);
        verify(email).send(eq("asha@example.com"), eq("042917 is your Munim code"), text.capture(), html.capture());
        assertThat(text.getValue()).contains("042917").contains("10 minutes").contains("munim.example.com");
        assertThat(html.getValue()).contains("042917").contains("Contact us form").doesNotContain("account was set up");
    }

    @Test
    void theSweepCopiesSesSuppressionList_andAFailureWaitsForTheNextOne() {
        EmailService email = mock(EmailService.class);
        when(email.enabled()).thenReturn(true);
        EmailService.Suppressed a = new EmailService.Suppressed("A@Example.com", "BOUNCE", Instant.parse("2026-11-20T10:00:00Z"));
        EmailService.Suppressed b = new EmailService.Suppressed("b@example.com", "COMPLAINT", Instant.parse("2026-11-21T10:00:00Z"));
        when(email.suppressedSince(any())).thenReturn(List.of(a, b));
        EmailBounces bounces = spy(new EmailBounces(email, mock(EmailBounceRepository.class)));
        doNothing().when(bounces).record(any());

        bounces.sweep();
        verify(bounces).record(a);
        verify(bounces).record(b);

        // SES can't be asked: nothing recorded, and the next sweep looks back as far again.
        reset(email);
        when(email.enabled()).thenReturn(true);
        when(email.suppressedSince(any())).thenThrow(new RuntimeException("AccessDenied"));
        bounces.sweep();
        verify(bounces, times(2)).record(any());
    }

    @Test
    void withEmailOff_nothingIsAskedOrSent() {
        EmailService email = mock(EmailService.class);
        when(email.enabled()).thenReturn(false);
        EmailBounces bounces = new EmailBounces(email, mock(EmailBounceRepository.class));
        bounces.sweep();
        verify(email, never()).suppressedSince(any());
        new AccountEmails(email, bounces, "https://munim.example.com", "", "917898229856").accountReady(link("x@example.com"));
        verify(email, never()).send(anyString(), anyString(), anyString(), anyString());
    }
}
