package com.strangequark.emailservice.utility;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class AuthUtilityErrorResponseTest {
    @Mock
    private RestTemplate restTemplate;
    private AuthUtility authUtility;
    private final String authenticationUrl = "http://auth-service:6001/api/auth/service-account/authenticate";

    @BeforeEach
    void setup() {
        authUtility = new AuthUtility();
        ReflectionTestUtils.setField(authUtility, "restTemplate", restTemplate);
        ReflectionTestUtils.setField(authUtility, "authserviceIntegration", true);
        ReflectionTestUtils.setField(authUtility, "SERVICE_SECRET_EMAIL", "test-secret");
    }

    @Test
    void authenticationFailurePropagatesTest() {
        ResourceAccessException failure = new ResourceAccessException("Connection refused");
        when(restTemplate.postForObject(eq(authenticationUrl), any(HttpEntity.class), eq(String.class)))
                .thenThrow(failure);

        assertSame(failure, assertThrows(RestClientException.class, () -> authUtility.authenticateServiceAccount()));
    }

    @Test
    void failedAuthenticationPreventsUserRequestsTest() {
        ResourceAccessException failure = new ResourceAccessException("Connection refused");
        when(restTemplate.postForObject(eq(authenticationUrl), any(HttpEntity.class), eq(String.class)))
                .thenThrow(failure);

        assertSame(failure, assertThrows(RestClientException.class, () -> authUtility.enableUser("recipient@example.com")));
        assertSame(failure, assertThrows(RestClientException.class,
                () -> authUtility.resetPassword("recipient@example.com", "new-password")));

        verify(restTemplate, times(2)).postForObject(eq(authenticationUrl), any(HttpEntity.class), eq(String.class));
        verifyNoMoreInteractions(restTemplate);
    }

    @Test
    void emptyOrMalformedAuthenticationResponseThrowsTest() {
        for(String response : new String[]{null, "", "{\"error\":\"authentication failed\"}"}) {
            when(restTemplate.postForObject(eq(authenticationUrl), any(HttpEntity.class), eq(String.class)))
                    .thenReturn(response);

            assertThrows(RestClientException.class, () -> authUtility.authenticateServiceAccount());
        }
    }

    @Test
    void userRequestFailuresPropagateTest() {
        String enableUrl = "http://auth-service:6001/api/auth/user/enable-user";
        String resetUrl = "http://auth-service:6001/api/auth/user/reset-password";
        ResourceAccessException failure = new ResourceAccessException("Connection refused");
        when(restTemplate.postForObject(eq(authenticationUrl), any(HttpEntity.class), eq(String.class)))
                .thenReturn("{\"jwtToken\":\"test-token\"}");
        when(restTemplate.postForObject(eq(enableUrl), any(HttpEntity.class), eq(String.class))).thenThrow(failure);
        when(restTemplate.postForObject(eq(resetUrl), any(HttpEntity.class), eq(String.class))).thenThrow(failure);

        assertSame(failure, assertThrows(RestClientException.class, () -> authUtility.enableUser("recipient@example.com")));
        assertSame(failure, assertThrows(RestClientException.class,
                () -> authUtility.resetPassword("recipient@example.com", "new-password")));
    }

    @Test
    void disabledAuthIntegrationDoesNotCallAuthServiceTest() {
        ReflectionTestUtils.setField(authUtility, "authserviceIntegration", false);

        assertNull(authUtility.authenticateServiceAccount());
        authUtility.enableUser("recipient@example.com");
        authUtility.resetPassword("recipient@example.com", "new-password");

        verifyNoInteractions(restTemplate);
    }
}
