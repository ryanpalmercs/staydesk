package com.staydesk.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.staydesk.model.dto.SupabaseAuthResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class SupabaseAdminClient {
    private static final Logger LOGGER = LoggerFactory.getLogger(SupabaseAdminClient.class);

    private final RestClient restClient = RestClient.create();

    @Value("${supabase.url}")
    private String projectUrl;
    @Value("${supabase.service.role.key}")
    private String roleKey;

    public UUID createUser(String email, String pin, String authRole) {
        Map<String, Object> body = new HashMap<>();
        body.put("email", email);
        body.put("password", pin);
        body.put("email_confirm", true);
        body.put("app_metadata", Map.of("role", authRole));

        SupabaseUserResponse response = restClient.post()
                                                  .uri(projectUrl + "/auth/v1/admin/users")
                                                  .header("Authorization", "Bearer " + roleKey)
                                                  .header("apiKey", roleKey)
                                                  .contentType(MediaType.APPLICATION_JSON)
                                                  .body(body)
                                                  .retrieve()
                                                  .body(SupabaseUserResponse.class);


        if (response == null || response.id() == null) {
            throw new IllegalStateException("Supabase user could not be created, no ID returned");
        }

        return UUID.fromString(response.id());
    }

    public void updateUserRole(UUID supabaseId, String authRole) {
        restClient.put()
                  .uri(projectUrl + "/auth/v1/admin/users/" + supabaseId)
                  .header("Authorization", "Bearer " + roleKey)
                  .header("apiKey", roleKey)
                  .contentType(MediaType.APPLICATION_JSON)
                  .body(Map.of("app_metadata", Map.of("role", authRole)))
                  .retrieve()
                  .toBodilessEntity();
    }

    public void resetPin(UUID supabaseId, String newPin) {
        restClient.put()
                  .uri(projectUrl + "/auth/v1/admin/users/" + supabaseId)
                  .header("Authorization", "Bearer " + roleKey)
                  .header("apiKey", roleKey)
                  .contentType(MediaType.APPLICATION_JSON)
                  .body(Map.of("password", newPin))
                  .retrieve()
                  .toBodilessEntity();
    }

    public SupabaseAuthResponse signIn(String email, String pin) {
        Map<String, Object> body = new HashMap<>();
        body.put("email", email);
        body.put("password", pin);

        SupabaseAuthResponse response = restClient.post()
                                               .uri(projectUrl + "/auth/v1/token?grant_type=password")
                                               .header("Authorization", "Bearer " + roleKey)
                                               .header("apiKey", roleKey)
                                               .contentType(MediaType.APPLICATION_JSON)
                                               .body(body)
                                               .retrieve()
                                               .body(SupabaseAuthResponse.class);
        // Never log the response: it carries live access and refresh tokens.
        LOGGER.info("Supabase signIn succeeded for {}", email);
        return response;
    }

    /**
     * Checks an email + PIN without handing a session to anyone: signs in, reads the account's role
     * from its app_metadata, and immediately revokes the session the sign-in created. Empty when
     * the credentials are wrong or the sign-in fails for any reason.
     */
    public Optional<String> verifyCredentials(String email, String pin) {
        Map<String, Object> body = new HashMap<>();
        body.put("email", email);
        body.put("password", pin);

        SignInWithUser response;

        try {
            response = restClient.post()
                                 .uri(projectUrl + "/auth/v1/token?grant_type=password")
                                 .header("Authorization", "Bearer " + roleKey)
                                 .header("apiKey", roleKey)
                                 .contentType(MediaType.APPLICATION_JSON)
                                 .body(body)
                                 .retrieve()
                                 .body(SignInWithUser.class);
        } catch (Exception e) {
            LOGGER.info("Credential check failed for {}", email);
            return Optional.empty();
        }

        if (response == null || response.accessToken() == null) {
            return Optional.empty();
        }

        revokeSession(response.accessToken());

        return Optional.ofNullable(response.user())
                       .map(SignInWithUser.User::appMetadata)
                       .map(metadata -> metadata.get("role"))
                       .map(Object::toString);
    }

    private void revokeSession(String accessToken) {
        try {
            restClient.post()
                      .uri(projectUrl + "/auth/v1/logout")
                      .header("Authorization", "Bearer " + accessToken)
                      .header("apiKey", roleKey)
                      .retrieve()
                      .toBodilessEntity();
        } catch (Exception e) {
            // The session expires on its own; a failed revoke shouldn't fail the approval.
            LOGGER.warn("Could not revoke the session created by a credential check: {}", e.getMessage());
        }
    }

    private record SignInWithUser(@JsonProperty("access_token") String accessToken, User user) {
        private record User(@JsonProperty("app_metadata") Map<String, Object> appMetadata) {
        }
    }

    private record SupabaseUserResponse(String id) {
    }
}
