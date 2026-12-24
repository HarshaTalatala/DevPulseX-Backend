package com.devpulsex.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.devpulsex.dto.github.GitHubTokenResponse;
import com.devpulsex.dto.github.GitHubUserProfile;
import com.devpulsex.dto.google.GoogleTokenResponse;
import com.devpulsex.dto.google.GoogleUserProfile;
import com.devpulsex.repository.UserRepository;
import com.devpulsex.service.GitHubOAuthService;
import com.devpulsex.service.GoogleOAuthService;

/** Registering someone's email with a password must not give access to their later OAuth login. */
class OAuthAccountLinkIntegrationTest extends BaseIntegrationTest {

    private static final String PASSWORD = "Admin@123";

    @Autowired private UserRepository users;
    @MockitoBean private GitHubOAuthService gitHub;
    @MockitoBean private GoogleOAuthService google;

    private final String email = UUID.randomUUID() + "@example.com";
    private final long gitHubId = System.nanoTime();

    @Test
    void refusesToAttachGitHubToUnverifiedPasswordAccount() throws Exception {
        TestUtils.registerUser(mockMvc, email, PASSWORD);

        gitHubLogin(gitHubId, null).andExpect(status().isConflict()).andExpect(jsonPath("$.message").isNotEmpty());

        assertThat(users.findByEmail(email).orElseThrow().getGithubId()).isNull();
    }

    @Test
    void refusesToAttachGoogleToUnverifiedPasswordAccount() throws Exception {
        TestUtils.registerUser(mockMvc, email, PASSWORD);

        googleLogin(true).andExpect(status().isConflict());

        assertThat(users.findByEmail(email).orElseThrow().getGoogleId()).isNull();
    }

    @Test
    void ownerCanLinkGitHubWhileSignedInThenUseEither() throws Exception {
        TestUtils.registerUser(mockMvc, email, PASSWORD);
        String token = TestUtils.loginUser(mockMvc, email, PASSWORD);

        gitHubLogin(gitHubId, token).andExpect(status().isOk());

        gitHubLogin(gitHubId, null).andExpect(status().isOk());
        TestUtils.loginUser(mockMvc, email, PASSWORD);
    }

    @Test
    void anotherUsersSessionDoesNotAuthorizeLinking() throws Exception {
        TestUtils.registerUser(mockMvc, email, PASSWORD);
        String attacker = "attacker-" + email;
        TestUtils.registerUser(mockMvc, attacker, PASSWORD);

        gitHubLogin(gitHubId, TestUtils.loginUser(mockMvc, attacker, PASSWORD)).andExpect(status().isConflict());
    }

    @Test
    void newUserCanUseGoogleThenGitHubWithSameEmail() throws Exception {
        googleLogin(true).andExpect(status().isOk());
        gitHubLogin(gitHubId, null).andExpect(status().isOk());
        gitHubLogin(gitHubId + 1, null).andExpect(status().isConflict());
    }

    @Test
    void refusesUnverifiedGoogleEmail() throws Exception {
        googleLogin(false).andExpect(status().isConflict());
        assertThat(users.findByEmail(email)).isEmpty();
    }

    private ResultActions gitHubLogin(long id, String sessionToken) throws Exception {
        GitHubTokenResponse token = new GitHubTokenResponse();
        token.setAccessToken("gho_test");
        GitHubUserProfile profile = new GitHubUserProfile();
        profile.setId(id);
        profile.setLogin("octocat");
        profile.setEmail(email);
        when(gitHub.exchangeCodeForToken(any())).thenReturn(token);
        when(gitHub.fetchUserProfile(any())).thenReturn(profile);
        return login("github", sessionToken);
    }

    private ResultActions googleLogin(boolean verified) throws Exception {
        GoogleTokenResponse token = new GoogleTokenResponse();
        token.setAccessToken("google_test");
        when(google.exchangeCodeForToken(any())).thenReturn(token);
        when(google.fetchUserProfile(any())).thenReturn(GoogleUserProfile.builder()
                .id("g-" + email).email(email).name("Test").verifiedEmail(verified).build());
        return login("google", null);
    }

    private ResultActions login(String provider, String sessionToken) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/auth/" + provider)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"c\",\"state\":\"" + provider + ":0123456789012345678901234567\"}");
        if (sessionToken != null) {
            request.header("Authorization", "Bearer " + sessionToken);
        }
        return mockMvc.perform(request);
    }
}
