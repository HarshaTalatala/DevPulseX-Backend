package com.devpulsex.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.devpulsex.model.*;
import com.devpulsex.repository.*;

import jakarta.persistence.EntityManagerFactory;

/** Two teams that must not see each other, plus an admin who sees both. */
@TestPropertySource(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
class TeamScopeIntegrationTest extends BaseIntegrationTest {

    @Autowired private UserRepository users;
    @Autowired private TeamRepository teams;
    @Autowired private ProjectRepository projects;
    @Autowired private TaskRepository tasks;
    @Autowired private IssueRepository issues;
    @Autowired private CommitRepository commits;
    @Autowired private DeploymentRepository deployments;
    @Autowired private EntityManagerFactory entityManagerFactory;

    private final String id = UUID.randomUUID().toString().substring(0, 8);
    private User dev, teammate, outsider, admin;
    private Team team, otherTeam;
    private Project project, otherProject;

    @BeforeEach
    void setUp() throws Exception {
        dev = user("dev", Role.DEVELOPER);
        teammate = user("mate", Role.DEVELOPER);
        outsider = user("outsider", Role.DEVELOPER);
        admin = user("admin", Role.ADMIN);
        team = teams.save(Team.builder().name("team-" + id).members(new HashSet<>(Set.of(dev, teammate))).build());
        otherTeam = teams.save(Team.builder().name("other-" + id).members(new HashSet<>(Set.of(outsider))).build());
        project = projects.save(Project.builder().name("project-" + id).team(team).build());
        otherProject = projects.save(Project.builder().name("secret-" + id).team(otherTeam).build());
    }

    @Test
    void teamEndpointsReturnMembers() throws Exception {
        mockMvc.perform(as(admin, get("/api/teams"))).andExpect(status().isOk());
        mockMvc.perform(as(admin, get("/api/teams/" + team.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberIds.length()").value(2));
        mockMvc.perform(as(admin, put("/api/teams/" + team.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"renamed-" + id + "\",\"memberIds\":[" + dev.getId() + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberIds.length()").value(1));
    }

    @Test
    void developerCanAddWorkToOwnProjectButNotForNonMembers() throws Exception {
        String commit = "{\"projectId\":%d,\"userId\":%d,\"message\":\"m\"}";
        String issue = "{\"projectId\":%d,\"userId\":%d,\"description\":\"d\",\"status\":\"OPEN\"}";
        mockMvc.perform(json(as(dev, post("/api/commits")), commit.formatted(project.getId(), dev.getId())))
                .andExpect(status().isCreated());
        mockMvc.perform(json(as(dev, post("/api/issues")), issue.formatted(project.getId(), dev.getId())))
                .andExpect(status().isCreated());
        mockMvc.perform(json(as(dev, post("/api/commits")), commit.formatted(project.getId(), outsider.getId())))
                .andExpect(status().isBadRequest());
    }

    @Test
    void dashboardOnlyShowsOwnTeam() throws Exception {
        seedWork(otherProject, outsider);

        String body = mockMvc.perform(as(dev, get("/api/dashboard/summary")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalProjects").value(1))
                .andExpect(jsonPath("$.totalTeams").value(1))
                .andExpect(jsonPath("$.totalTasks").value(0))
                .andExpect(jsonPath("$.users[*].userEmail", containsInAnyOrder(dev.getEmail(), teammate.getEmail())))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain(otherProject.getName(), outsider.getEmail());

        assertThat(bodyOf(dev, "/api/dashboard/projects")).doesNotContain(otherProject.getName());
        assertThat(bodyOf(dev, "/api/dashboard/users")).doesNotContain(outsider.getEmail());
        assertThat(bodyOf(admin, "/api/dashboard/summary")).contains(project.getName(), otherProject.getName(), outsider.getEmail());
    }

    @Test
    void dashboardCountsAreCorrect() throws Exception {
        seedWork(project, dev);
        tasks.save(Task.builder().title("unassigned").project(project).status(TaskStatus.TODO).build());
        deployments.save(Deployment.builder().project(project).status(DeploymentStatus.FAILED)
                .timestamp(Instant.now().plusSeconds(60)).build());

        mockMvc.perform(as(dev, get("/api/dashboard/summary")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalTasks").value(2))
                .andExpect(jsonPath("$.tasksByStatus.TODO").value(1))
                .andExpect(jsonPath("$.tasksByStatus.DONE").value(1))
                .andExpect(jsonPath("$.tasksByStatus.BLOCKED").value(0))
                .andExpect(jsonPath("$.issuesByStatus.OPEN").value(1))
                .andExpect(jsonPath("$.totalDeployments").value(2))
                .andExpect(jsonPath("$.projects[0].lastDeploymentStatus").value("FAILED"))
                .andExpect(jsonPath("$.projects[0].commitsPerUser['" + dev.getId() + "']").value(1))
                .andExpect(jsonPath("$.projects[0].commitsOverTime.length()").value(30))
                .andExpect(jsonPath("$.users[?(@.userId==" + dev.getId() + ")].totalTasks").value(1))
                .andExpect(jsonPath("$.users[?(@.userId==" + dev.getId() + ")].totalCommits").value(1));
    }

    @Test
    void dashboardQueryCountDoesNotGrowWithProjects() throws Exception {
        long before = summaryQueryCount();
        for (int i = 0; i < 50; i++) {
            seedWork(projects.save(Project.builder().name("p" + i + "-" + id).team(team).build()), dev);
        }
        long after = summaryQueryCount();

        System.out.println("Dashboard SQL statements: 1 project=" + before + ", 51 projects=" + after);
        assertThat(after).isEqualTo(before).isLessThanOrEqualTo(12);
    }

    @Test
    void developerCanOnlyLookUpTeammates() throws Exception {
        mockMvc.perform(as(dev, get("/api/users/" + dev.getId()))).andExpect(status().isOk());
        mockMvc.perform(as(dev, get("/api/users/" + teammate.getId()))).andExpect(status().isOk());
        mockMvc.perform(as(dev, get("/api/users/" + outsider.getId()))).andExpect(status().isForbidden());
        mockMvc.perform(as(admin, get("/api/users/" + outsider.getId()))).andExpect(status().isOk());
    }

    private long summaryQueryCount() throws Exception {
        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        MockHttpServletRequestBuilder request = as(dev, get("/api/dashboard/summary"));
        stats.clear();
        mockMvc.perform(request).andExpect(status().isOk());
        return stats.getPrepareStatementCount();
    }

    private void seedWork(Project p, User u) {
        tasks.save(Task.builder().title("t").project(p).assignedUser(u).status(TaskStatus.DONE).build());
        issues.save(Issue.builder().description("i").project(p).user(u).status(IssueStatus.OPEN).build());
        commits.save(Commit.builder().message("c").project(p).user(u).timestamp(Instant.now()).build());
        deployments.save(Deployment.builder().project(p).status(DeploymentStatus.SUCCESS).timestamp(Instant.now()).build());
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

    private String bodyOf(User user, String path) throws Exception {
        return mockMvc.perform(as(user, get(path))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }
}
