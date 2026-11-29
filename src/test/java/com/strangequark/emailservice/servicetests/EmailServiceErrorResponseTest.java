package com.strangequark.emailservice.servicetests;

import com.strangequark.emailservice.email.EmailRequest;
import com.strangequark.emailservice.email.EmailService;
import com.strangequark.emailservice.email.EmailValidator;
import com.strangequark.emailservice.response.Response;
import com.strangequark.emailservice.template.EmailTemplate;
import com.strangequark.emailservice.template.EmailTemplateRepository;
import com.strangequark.emailservice.token.ConfirmationToken;
import com.strangequark.emailservice.token.ConfirmationTokenRepository;
import com.strangequark.emailservice.token.TokenPurpose;
import com.strangequark.emailservice.utility.AuthUtility;
import com.strangequark.emailservice.utility.JwtUtility;
import com.strangequark.emailservice.utility.TelemetryUtility;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class EmailServiceErrorResponseTest {
    @Mock
    private JavaMailSender javaMailSender;
    @Mock
    private ConfirmationTokenRepository confirmationTokenRepository;
    @Mock
    private EmailTemplateRepository emailTemplateRepository;
    @Mock
    private AuthUtility authUtility;
    @Mock
    private JwtUtility jwtUtility;
    @Mock
    private TelemetryUtility telemetryUtility;
    private EmailService emailService;

    @BeforeEach
    void setup() {
        emailService = new EmailService(javaMailSender, confirmationTokenRepository,
                new EmailValidator(), emailTemplateRepository);
        ReflectionTestUtils.setField(emailService, "authUtility", authUtility);
        ReflectionTestUtils.setField(emailService, "jwtUtility", jwtUtility);
        ReflectionTestUtils.setField(emailService, "telemetryUtility", telemetryUtility);
        ReflectionTestUtils.setField(emailService, "authserviceIntegration", true);
        ReflectionTestUtils.setField(emailService, "telemetryserviceIntegration", false);
        ReflectionTestUtils.setField(emailService, "EMAIL_PUBLIC_BASE_URL", "http://email.test");
    }

    @Test
    void invalidEmailAddressesReturnBadRequestTest() {
        for(String address : new String[]{null, "", " ", "invalid-address"}) {
            ResponseEntity<?> recipientResponse = emailService.send(address, "sender@example.com", "Body", "Subject");
            ResponseEntity<?> senderResponse = emailService.send("recipient@example.com", address, "Body", "Subject");

            assertEquals(400, recipientResponse.getStatusCode().value());
            assertEquals("Invalid recipient email address", ((Response) recipientResponse.getBody()).getMessage());
            assertEquals(400, senderResponse.getStatusCode().value());
            assertEquals("Invalid sender email address", ((Response) senderResponse.getBody()).getMessage());
        }

        verifyNoInteractions(javaMailSender);
    }

    @Test
    void mailServerFailuresReturnBadGatewayTest() {
        EmailRequest request = new EmailRequest("recipient@example.com", "sender@example.com", "Body", "Subject", false);
        EmailRequest templateRequest = new EmailRequest("recipient@example.com", "sender@example.com", false, "CUSTOM", null);
        when(emailTemplateRepository.findByName("CUSTOM"))
                .thenReturn(Optional.of(new EmailTemplate("CUSTOM", "Subject", "Body")));
        when(javaMailSender.createMimeMessage()).thenReturn(new MimeMessage((Session) null));
        doThrow(new MailSendException("Internal SMTP details")).when(javaMailSender).send(any(MimeMessage.class));

        List<ResponseEntity<?>> responses = List.of(
                emailService.send(request.getRecipient(), request.getSender(), request.getBody(), request.getSubject()),
                emailService.sendEmail(request, false),
                emailService.sendTemplateEmail(templateRequest, false)
        );

        for(ResponseEntity<?> response : responses) {
            assertEquals(502, response.getStatusCode().value());
            assertEquals("Unable to send email through the mail server", ((Response) response.getBody()).getMessage());
        }
    }

    @Test
    void messageConstructionFailuresReturnInternalServerErrorTest() throws Exception {
        MimeMessage message = mock(MimeMessage.class);
        when(javaMailSender.createMimeMessage()).thenReturn(message);
        doThrow(new MessagingException("Internal message details")).when(message).setSubject("Subject", "utf-8");

        ResponseEntity<?> response = emailService.send("recipient@example.com", "sender@example.com", "Body", "Subject");

        assertEquals(500, response.getStatusCode().value());
        assertFalse(((Response) response.getBody()).getMessage().contains("Internal message details"));
        verify(javaMailSender, never()).send(any(MimeMessage.class));
    }

    @Test
    void unexpectedMailFailuresReturnInternalServerErrorTest() {
        when(javaMailSender.createMimeMessage()).thenThrow(new IllegalStateException("Internal mail configuration details"));

        ResponseEntity<?> response = emailService.send("recipient@example.com", "sender@example.com", "Body", "Subject");

        assertEquals(500, response.getStatusCode().value());
        assertEquals("Failed to send email", ((Response) response.getBody()).getMessage());
    }

    @Test
    void missingTemplatesReturnNotFoundTest() {
        EmailRequest request = new EmailRequest("Body", "Subject", "MISSING");
        when(emailTemplateRepository.findByName("MISSING")).thenReturn(Optional.empty());

        List<ResponseEntity<?>> responses = List.of(
                emailService.getTemplateEmail("MISSING", false),
                emailService.sendTemplateEmail(request, false),
                emailService.updateTemplateEmail(request, false),
                emailService.deleteTemplateEmail("MISSING", false)
        );

        for(ResponseEntity<?> response : responses) {
            assertEquals(404, response.getStatusCode().value());
            assertEquals("Template was not found", ((Response) response.getBody()).getMessage());
        }

        verifyNoInteractions(javaMailSender);
        verify(emailTemplateRepository, never()).save(any(EmailTemplate.class));
        verify(emailTemplateRepository, never()).delete(any(EmailTemplate.class));
    }

    @Test
    void missingTemplateNamesReturnBadRequestTest() {
        for(String name : new String[]{null, ""}) {
            EmailRequest request = new EmailRequest("Body", "Subject", name);
            List<ResponseEntity<?>> responses = List.of(
                    emailService.getTemplateEmail(name, false),
                    emailService.sendTemplateEmail(request, false),
                    emailService.createTemplateEmail(request, false),
                    emailService.updateTemplateEmail(request, false),
                    emailService.deleteTemplateEmail(name, false)
            );

            for(ResponseEntity<?> response : responses) {
                assertEquals(400, response.getStatusCode().value());
                assertEquals("Template name must not be null", ((Response) response.getBody()).getMessage());
            }
        }

        verifyNoInteractions(emailTemplateRepository, javaMailSender);
    }

    @Test
    void invalidTemplateFieldsReturnBadRequestTest() {
        EmailRequest missingSubject = new EmailRequest("Body", null, "CUSTOM");
        EmailRequest missingBody = new EmailRequest(null, "Subject", "CUSTOM");
        EmailRequest invalidPurpose = new EmailRequest("Body", "Subject", "CUSTOM");
        invalidPurpose.setTokenPurpose("invalid-purpose");
        when(emailTemplateRepository.findByName("CUSTOM")).thenReturn(Optional.empty());

        for(EmailRequest request : List.of(missingSubject, missingBody, invalidPurpose)) {
            ResponseEntity<?> response = emailService.createTemplateEmail(request, false);

            assertEquals(400, response.getStatusCode().value());
        }

        verify(emailTemplateRepository, never()).save(any(EmailTemplate.class));
    }

    @Test
    void invalidTemplateRenderingReturnsBadRequestTest() {
        when(emailTemplateRepository.findByName("VARIABLES"))
                .thenReturn(Optional.of(new EmailTemplate("VARIABLES", "Subject", "Hello {{name}}")));
        when(emailTemplateRepository.findByName("NO_TOKEN"))
                .thenReturn(Optional.of(new EmailTemplate("NO_TOKEN", "Subject", "Body")));
        EmailRequest missingVariables = new EmailRequest("recipient@example.com", "sender@example.com", false, "VARIABLES", null);
        EmailRequest unsupportedToken = new EmailRequest("recipient@example.com", "sender@example.com", true, "NO_TOKEN", null);

        ResponseEntity<?> variableResponse = emailService.sendTemplateEmail(missingVariables, false);
        ResponseEntity<?> tokenResponse = emailService.sendTemplateEmail(unsupportedToken, false);

        assertEquals(400, variableResponse.getStatusCode().value());
        assertTrue(((Response) variableResponse.getBody()).getMessage().contains("Missing template variables"));
        assertEquals(400, tokenResponse.getStatusCode().value());
        assertEquals("This template cannot create a confirmation token", ((Response) tokenResponse.getBody()).getMessage());
        verifyNoInteractions(javaMailSender, confirmationTokenRepository);
    }

    @Test
    void templateDatabaseFailuresReturnInternalServerErrorTest() {
        EmailRequest request = new EmailRequest("Body", "Subject", "CUSTOM");
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("Internal database details");
        when(emailTemplateRepository.findByName("CUSTOM")).thenThrow(failure);
        when(emailTemplateRepository.findAll()).thenThrow(failure);

        List<ResponseEntity<?>> responses = List.of(
                emailService.getTemplateEmail("CUSTOM", false),
                emailService.getAllTemplateEmails(false),
                emailService.sendTemplateEmail(request, false),
                emailService.createTemplateEmail(request, false),
                emailService.updateTemplateEmail(request, false),
                emailService.deleteTemplateEmail("CUSTOM", false)
        );

        for(ResponseEntity<?> response : responses) {
            assertEquals(500, response.getStatusCode().value());
            assertFalse(((Response) response.getBody()).getMessage().contains("Internal database details"));
        }

        verifyNoInteractions(javaMailSender);
    }

    @Test
    void missingTokensReturnNotFoundTest() {
        UUID token = UUID.randomUUID();
        when(confirmationTokenRepository.findByToken(token)).thenReturn(Optional.empty());

        List<ResponseEntity<?>> responses = List.of(
                emailService.confirmToken(token),
                emailService.enableUser(token),
                emailService.resetUserPassword(token, "new-password")
        );

        for(ResponseEntity<?> response : responses) {
            assertEquals(404, response.getStatusCode().value());
            assertEquals("Token not found", ((Response) response.getBody()).getMessage());
        }

        verifyNoInteractions(authUtility);
        verify(confirmationTokenRepository, never()).updateConfirmedAt(any(UUID.class), any(LocalDateTime.class));
    }

    @Test
    void tokenDatabaseFailuresReturnInternalServerErrorTest() {
        UUID token = UUID.randomUUID();
        when(confirmationTokenRepository.findByToken(token))
                .thenThrow(new DataAccessResourceFailureException("Internal database details"));

        List<ResponseEntity<?>> responses = List.of(
                emailService.confirmToken(token),
                emailService.enableUser(token),
                emailService.resetUserPassword(token, "new-password")
        );

        for(ResponseEntity<?> response : responses) {
            assertEquals(500, response.getStatusCode().value());
            assertFalse(((Response) response.getBody()).getMessage().contains("Internal database details"));
        }

        verifyNoInteractions(authUtility);
    }

    @Test
    void authFailuresReturnBadGatewayWithoutConfirmingTokensTest() {
        UUID registrationToken = UUID.randomUUID();
        UUID passwordToken = UUID.randomUUID();
        when(confirmationTokenRepository.findByToken(registrationToken)).thenReturn(Optional.of(new ConfirmationToken(
                registrationToken, LocalDateTime.now(), LocalDateTime.now().plusMinutes(15),
                "recipient@example.com", TokenPurpose.REGISTRATION.name())));
        when(confirmationTokenRepository.findByToken(passwordToken)).thenReturn(Optional.of(new ConfirmationToken(
                passwordToken, LocalDateTime.now(), LocalDateTime.now().plusMinutes(15),
                "recipient@example.com", TokenPurpose.PASSWORD_RESET.name())));

        for(RestClientException failure : new RestClientException[]{
                new ResourceAccessException("Connection refused"),
                new HttpClientErrorException(HttpStatus.UNAUTHORIZED, "Invalid service credentials")
        }) {
            doThrow(failure).when(authUtility).enableUser("recipient@example.com");
            doThrow(failure).when(authUtility).resetPassword("recipient@example.com", "new-password");

            ResponseEntity<?> enableResponse = emailService.enableUser(registrationToken);
            ResponseEntity<?> resetResponse = emailService.resetUserPassword(passwordToken, "new-password");

            assertEquals(502, enableResponse.getStatusCode().value());
            assertEquals("Unable to enable user through Auth service", ((Response) enableResponse.getBody()).getMessage());
            assertEquals(502, resetResponse.getStatusCode().value());
            assertEquals("Unable to reset user password through Auth service", ((Response) resetResponse.getBody()).getMessage());
        }

        verify(confirmationTokenRepository, never()).updateConfirmedAt(any(UUID.class), any(LocalDateTime.class));
        verifyNoInteractions(telemetryUtility);
    }

    @Test
    void blankPasswordReturnsBadRequestWithoutConfirmingTokenTest() {
        UUID token = UUID.randomUUID();
        when(confirmationTokenRepository.findByToken(token)).thenReturn(Optional.of(new ConfirmationToken(
                token, LocalDateTime.now(), LocalDateTime.now().plusMinutes(15),
                "recipient@example.com", TokenPurpose.PASSWORD_RESET.name())));

        for(String password : new String[]{null, "", " "}) {
            ResponseEntity<?> response = emailService.resetUserPassword(token, password);

            assertEquals(400, response.getStatusCode().value());
            assertEquals("New password must not be blank", ((Response) response.getBody()).getMessage());
        }

        verifyNoInteractions(authUtility);
        verify(confirmationTokenRepository, never()).updateConfirmedAt(any(UUID.class), any(LocalDateTime.class));
    }

    @Test
    void failedConfirmationResendReturnsMailServerErrorTest() {
        UUID token = UUID.randomUUID();
        when(confirmationTokenRepository.findByToken(token)).thenReturn(Optional.of(new ConfirmationToken(
                token, LocalDateTime.now().minusMinutes(30), LocalDateTime.now().minusMinutes(15),
                "recipient@example.com", TokenPurpose.REGISTRATION.name())));
        when(emailTemplateRepository.findByName("USER_REGISTER")).thenReturn(Optional.of(new EmailTemplate(
                "USER_REGISTER", "Subject", "Confirm [[confirmationToken]]", TokenPurpose.REGISTRATION.name())));
        when(javaMailSender.createMimeMessage()).thenReturn(new MimeMessage((Session) null));
        doThrow(new MailSendException("Connection refused")).when(javaMailSender).send(any(MimeMessage.class));

        ResponseEntity<?> response = emailService.enableUser(token);

        assertEquals(502, response.getStatusCode().value());
        assertEquals("Unable to send email through the mail server", ((Response) response.getBody()).getMessage());
        verifyNoInteractions(authUtility);
        verify(confirmationTokenRepository, never()).save(any(ConfirmationToken.class));
        verify(confirmationTokenRepository, never()).updateConfirmedAt(any(UUID.class), any(LocalDateTime.class));
    }
}
