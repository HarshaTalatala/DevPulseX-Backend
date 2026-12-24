package com.devpulsex.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.devpulsex.model.*;
import com.devpulsex.repository.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class GitHubWebhookIntegrationTest extends BaseIntegrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    @Autowired private UserRepository users;
    @Autowired private TeamRepository teams;
    @Autowired private ProjectRepository projects;
    @Autowired private CommitRepository commits;
    @Autowired private DeploymentRepository deployments;

    private final String id = UUID.randomUUID().toString().substring(0, 8);
    private User manager;
    private Project project;
    private String secret;

    @BeforeEach
    void setUp() throws Exception {
        manager = user("manager", Role.MANAGER);
        manager.setGithubUsername("Octo-" + id);
        users.save(manager);
        Team team = teams.save(Team.builder().name("team-" + id).members(new HashSet<>(Set.of(manager))).build());
        project = projects.save(Project.builder().name("project-" + id).team(team).build());
        secret = connect("{\"repo\":\"acme/app\"}");
    }

    @Test
    void secretIsReturnedOnceAndStoredEncrypted() throws Exception {
        assertThat(secret).hasSize(64);
        assertThat(projects.findById(project.getId()).orElseThrow().getWebhookSecret()).isNotBlank().doesNotContain(secret);
        String body = mockMvc.perform(as(manager, get("/api/projects/" + project.getId())))
                .andExpect(jsonPath("$.githubRepo").value("acme/app"))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContainIgnoringCase("secret");
    }

    @Test
    void onlyManagersWithProjectAccessCanConnect() throws Exception {
        User stranger = user("stranger", Role.MANAGER);
        mockMvc.perform(as(stranger, delete("/api/projects/" + project.getId() + "/github-webhook"))).andExpect(status().isForbidden());
        mockMvc.perform(as(manager, post("/api/projects/" + project.getId() + "/github-webhook"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"repo\":\"https://github.com/acme/app\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsUnsignedWrongAndDisconnectedDeliveries() throws Exception {
        String body = push("main", commit("a1", NOW, "x"));
        mockMvc.perform(post(url(project.getId())).content(body)).andExpect(status().isUnauthorized());
        send("push", body, "wrong-secret", "d1").andExpect(status().isUnauthorized());
        mockMvc.perform(post(url(999_999L)).content(body).header("X-Hub-Signature-256", sign(body, secret)))
                .andExpect(status().isUnauthorized());
        assertThat(commitsOfProject()).isEmpty();

        send("push", body.replace("acme/app", "evil/app"), secret, "d2").andExpect(status().isBadRequest());

        mockMvc.perform(as(manager, delete("/api/projects/" + project.getId() + "/github-webhook"))).andExpect(status().isNoContent());
        send("push", body, secret, "d3").andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsOversizedBody() throws Exception {
        mockMvc.perform(post(url(project.getId())).content(new byte[5 * 1024 * 1024 + 1])).andExpect(status().isPayloadTooLarge());
    }

    @Test
    void pushStoresCommitsOnceAndMatchesTeamMembers() throws Exception {
        String body = push("main", commit("a1", NOW, "octo-" + id), commit("a2", NOW, "someone-else"));
        send("push", body, secret, "d1").andExpect(status().isOk()).andExpect(jsonPath("$.result").value("2 commits"));
        send("push", body, secret, "d1").andExpect(jsonPath("$.result").value("duplicate"));
        send("push", body, secret, "d2").andExpect(jsonPath("$.result").value("0 commits"));
        send("push", push("feature", commit("b1", NOW, "x")), secret, "d3")
                .andExpect(jsonPath("$.result").value("ignored: not the default branch"));

        mockMvc.perform(as(manager, get("/api/commits")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[1].sha").value("a1"))
                .andExpect(jsonPath("$[1].userId").value(manager.getId()))
                .andExpect(jsonPath("$[0].userId").value(nullValue()))
                .andExpect(jsonPath("$[0].authorName").value("Author"));
        // Commits without an account must not break the dashboard.
        mockMvc.perform(as(manager, get("/api/dashboard/summary")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCommits").value(2));
    }

    @Test
    void sameDeliveryIdIsAcceptedByAnotherProject() throws Exception {
        String body = push("main", commit("a1", NOW, "x"));
        send("push", body, secret, "shared").andExpect(jsonPath("$.result").value("1 commits"));
        project = projects.save(Project.builder().name("second-" + id).team(project.getTeam()).build());
        secret = connect("{\"repo\":\"acme/app\"}");
        send("push", body, secret, "shared").andExpect(jsonPath("$.result").value("1 commits"));
    }

    @Test
    void deploymentStatusesUpdateOneRowAndIgnoreLateEvents() throws Exception {
        send("deployment_status", deployment(7, "a1", "in_progress", NOW.minusSeconds(60), "Production"), secret, "d1").andExpect(status().isOk());
        send("deployment_status", deployment(7, "a1", "success", NOW, "Production"), secret, "d2").andExpect(status().isOk());
        send("deployment_status", deployment(7, "a1", "in_progress", NOW, "Production"), secret, "d3")
                .andExpect(jsonPath("$.result").value("ignored: out of order"));
        send("deployment_status", deployment(7, "a1", "inactive", NOW.plusSeconds(5), "Production"), secret, "d4")
                .andExpect(jsonPath("$.result").value("ignored"));

        mockMvc.perform(as(manager, get("/api/deployments")))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].status").value("SUCCESS"))
                .andExpect(jsonPath("$[0].environment").value("Production"));
    }

    @Test
    void computesDoraMetricsFromDeliveries() throws Exception {
        Instant t = NOW.minus(Duration.ofDays(2));
        // a1 (10h) and a2 (4h) ship together; a3 fails first and ships 3h later, 5h after its commit.
        send("push", push("main", commit("a1", t.minus(Duration.ofHours(10)), "x"), commit("a2", t.minus(Duration.ofHours(4)), "x")), secret, "d1");
        send("deployment_status", deployment(1, "a2", "success", t, "production"), secret, "d2");
        send("push", push("main", commit("a3", t, "x")), secret, "d3");
        send("deployment_status", deployment(2, "a3", "failure", t.plus(Duration.ofHours(2)), "production"), secret, "d4");
        send("deployment_status", deployment(3, "a3", "success", t.plus(Duration.ofHours(5)), "production"), secret, "d5");
        // A preview deployment and a rollback change nothing about lead time.
        send("deployment_status", deployment(4, "a3", "failure", t.plus(Duration.ofHours(6)), "Preview"), secret, "d6");
        send("deployment_status", deployment(5, "a2", "success", t.plus(Duration.ofHours(7)), "production"), secret, "d7");

        for (String url : List.of("/api/dashboard/delivery-metrics?days=7", "/api/dashboard/delivery-metrics?days=7&projectId=" + project.getId())) {
            mockMvc.perform(as(manager, get(url)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.deployments").value(3))
                    .andExpect(jsonPath("$.failedDeployments").value(1))
                    .andExpect(jsonPath("$.deploymentsPerWeek").value(3.0))
                    .andExpect(jsonPath("$.leadTimeHours", closeTo(5, 0.01)))
                    .andExpect(jsonPath("$.changeFailureRatePercent").value(25.0))
                    .andExpect(jsonPath("$.recoveryTimeHours", closeTo(3, 0.01)));
        }
    }

    @Test
    void metricsAreNullWithoutDataAndScopedToTheTeam() throws Exception {
        mockMvc.perform(as(manager, get("/api/dashboard/delivery-metrics")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deployments").value(0))
                .andExpect(jsonPath("$.leadTimeHours").value(nullValue()))
                .andExpect(jsonPath("$.changeFailureRatePercent").value(nullValue()));
        mockMvc.perform(as(manager, get("/api/dashboard/delivery-metrics?days=0"))).andExpect(status().isBadRequest());
        User stranger = user("stranger", Role.DEVELOPER);
        mockMvc.perform(as(stranger, get("/api/dashboard/delivery-metrics?projectId=" + project.getId()))).andExpect(status().isForbidden());
    }

    @Test
    void customProductionEnvironmentReplacesTheDefaultRule() throws Exception {
        secret = connect("{\"repo\":\"acme/app\",\"productionEnvironment\":\"main - api\"}");
        send("deployment_status", deployment(1, "a1", "success", NOW, "main - api"), secret, "d1");
        send("deployment_status", deployment(2, "a1", "success", NOW, "production"), secret, "d2");
        mockMvc.perform(as(manager, get("/api/dashboard/delivery-metrics"))).andExpect(jsonPath("$.deployments").value(1));
    }

    private List<Commit> commitsOfProject() {
        return commits.findAll().stream().filter(c -> c.getProject().getId().equals(project.getId())).toList();
    }

    private String connect(String body) throws Exception {
        JsonNode response = JSON.readTree(mockMvc.perform(as(manager, post("/api/projects/" + project.getId() + "/github-webhook"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.path").value(url(project.getId())))
                .andReturn().getResponse().getContentAsString());
        return response.path("secret").asText();
    }

    private ResultActions send(String event, String body, String key, String delivery) throws Exception {
        return mockMvc.perform(post(url(project.getId()))
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-GitHub-Event", event)
                .header("X-GitHub-Delivery", delivery)
                .header("X-Hub-Signature-256", sign(body, key))
                .content(body));
    }

    private static String url(Long projectId) {
        return "/api/webhooks/github/" + projectId;
    }

    private static String sign(String body, String key) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    private static String push(String branch, String... commits) {
        return "{\"ref\":\"refs/heads/" + branch + "\",\"repository\":{\"full_name\":\"acme/app\",\"default_branch\":\"main\"},"
                + "\"commits\":[" + String.join(",", commits) + "]}";
    }

    private static String commit(String sha, Instant at, String username) {
        return "{\"id\":\"%s\",\"message\":\"msg %s\",\"timestamp\":\"%s\",\"author\":{\"name\":\"Author\",\"username\":\"%s\"}}"
                .formatted(sha, sha, at, username);
    }

    private static String deployment(long id, String sha, String state, Instant at, String environment) {
        return ("{\"repository\":{\"full_name\":\"acme/app\"},\"deployment\":{\"id\":%d,\"sha\":\"%s\",\"environment\":\"%s\"},"
                + "\"deployment_status\":{\"state\":\"%s\",\"created_at\":\"%s\"}}").formatted(id, sha, environment, state, at);
    }

    private User user(String name, Role role) throws Exception {
        String email = name + "-" + id + "@example.com";
        TestUtils.registerUser(mockMvc, email, "Admin@123");
        TestUtils.promoteUser(users, email, role);
        return users.findByEmail(email).orElseThrow();
    }

    private MockHttpServletRequestBuilder as(User user, MockHttpServletRequestBuilder request) throws Exception {
        return request.header("Authorization", "Bearer " + TestUtils.loginUser(mockMvc, user.getEmail(), "Admin@123"));
    }
}
