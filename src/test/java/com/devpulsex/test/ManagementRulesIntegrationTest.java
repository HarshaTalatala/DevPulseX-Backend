package com.devpulsex.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.devpulsex.model.*;
import com.devpulsex.repository.*;

/** Who may manage teams and users, and which status codes clients get when something is wrong. */
class ManagementRulesIntegrationTest extends BaseIntegrationTest {

    @Autowired private UserRepository users;
    @Autowired private TeamRepository teams;
    @Autowired private ProjectRepository projects;
    @Autowired private TaskRepository tasks;
    @Autowired private CommitRepository commits;

    private final String id = UUID.randomUUID().toString().substring(0, 8);
    private User admin, manager, dev, outsider;
    private Team team, otherTeam;
    private Project project;

    @BeforeEach
    void setUp() throws Exception {
        admin = user("admin", Role.ADMIN);
        manager = user("manager", Role.MANAGER);
        dev = user("dev", Role.DEVELOPER);
        outsider = user("outsider", Role.DEVELOPER);
        team = teams.save(Team.builder().name("team-" + id).members(new HashSet<>(Set.of(manager, dev))).build());
        otherTeam = teams.save(Team.builder().name("other-" + id).members(new HashSet<>(Set.of(outsider))).build());
        project = projects.save(Project.builder().name("project-" + id).team(team).build());
    }

    @Test
    void managersOnlySeeAndEditTheirOwnTeams() throws Exception {
        mockMvc.perform(as(manager, get("/api/teams")))
                .andExpect(jsonPath("$[*].id", contains(team.getId().intValue())))
                .andExpect(jsonPath("$[0].memberIds.length()").value(2));
        mockMvc.perform(as(manager, get("/api/teams/" + otherTeam.getId()))).andExpect(status().isForbidden());

        String joinOtherTeam = "{\"name\":\"other-" + id + "\",\"memberIds\":[" + manager.getId() + "]}";
        mockMvc.perform(json(as(manager, put("/api/teams/" + otherTeam.getId())), joinOtherTeam))
                .andExpect(status().isForbidden());
    }

    @Test
    void managerJoinsTheTeamTheyCreate() throws Exception {
        mockMvc.perform(json(as(manager, post("/api/teams")), "{\"name\":\"new-" + id + "\",\"memberIds\":[]}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.memberIds", contains(manager.getId().intValue())));
        mockMvc.perform(json(as(manager, post("/api/teams")), "{\"name\":\"ghost-" + id + "\",\"memberIds\":[999999999]}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void managersCannotTakeOverAccounts() throws Exception {
        String body = "{\"name\":\"%s\",\"email\":\"%s\",\"role\":\"%s\"}";
        mockMvc.perform(json(as(manager, put("/api/users/" + admin.getId())), body.formatted("x", admin.getEmail(), "ADMIN")))
                .andExpect(status().isForbidden());
        mockMvc.perform(json(as(manager, put("/api/users/" + dev.getId())), body.formatted("x", "mine-" + id + "@example.com", "DEVELOPER")))
                .andExpect(status().isForbidden());
        mockMvc.perform(json(as(manager, put("/api/users/" + dev.getId())), body.formatted("Renamed", dev.getEmail(), "DEVELOPER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Renamed"));
    }

    @Test
    void developersListOnlyTeammates() throws Exception {
        mockMvc.perform(as(dev, get("/api/users")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", contains(manager.getId().intValue(), dev.getId().intValue())));
    }

    @Test
    void deletingAUserLeavesTeamsAndTasksIntact() throws Exception {
        Task task = tasks.save(Task.builder().title("t").project(project).assignedUser(dev).status(TaskStatus.TODO).build());
        mockMvc.perform(as(admin, delete("/api/users/" + dev.getId()))).andExpect(status().isNoContent());
        assertThat(teams.findById(team.getId()).orElseThrow().getMembers()).extracting(User::getId).containsExactly(manager.getId());
        assertThat(tasks.findById(task.getId()).orElseThrow().getAssignedUser()).isNull();

        commits.save(Commit.builder().message("m").project(project).user(manager).timestamp(Instant.now()).build());
        mockMvc.perform(as(admin, delete("/api/users/" + manager.getId()))).andExpect(status().isConflict());
        mockMvc.perform(as(admin, delete("/api/users/" + admin.getId()))).andExpect(status().isBadRequest());
        assertThat(teams.existsByIdAndMembers_Id(team.getId(), manager.getId())).isTrue();
    }

    @Test
    void conflictsAreReportedAs409() throws Exception {
        mockMvc.perform(as(admin, delete("/api/teams/" + team.getId()))).andExpect(status().isConflict());
        mockMvc.perform(json(as(admin, post("/api/projects")), "{\"name\":\"project-" + id + "\",\"teamId\":" + team.getId() + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("A project with this name already exists"));
    }

    @Test
    void badRequestsAreNotReportedAsServerErrors() throws Exception {
        mockMvc.perform(json(as(admin, post("/api/projects")), "{not json")).andExpect(status().isBadRequest());
        mockMvc.perform(as(admin, get("/api/projects/abc"))).andExpect(status().isBadRequest());
        mockMvc.perform(as(admin, get("/api/nothing-here"))).andExpect(status().isNotFound());
        mockMvc.perform(as(admin, patch("/api/projects"))).andExpect(status().isMethodNotAllowed());
        mockMvc.perform(as(admin, get("/api/trello/boards")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("re-link")));
    }

    @Test
    void trelloSyncRequiresProjectAccess() throws Exception {
        Project other = projects.save(Project.builder().name("secret-" + id).team(otherTeam).trelloBoardId("abc123").build());
        mockMvc.perform(as(manager, post("/api/trello/project/" + other.getId() + "/sync-tasks"))).andExpect(status().isForbidden());
        mockMvc.perform(as(manager, get("/api/trello/project/" + other.getId() + "/sync"))).andExpect(status().isForbidden());
    }

    @Test
    void taskFollowsTheWorkflow() throws Exception {
        Task task = tasks.save(Task.builder().title("t").project(project).status(TaskStatus.TODO).build());
        String url = "/api/tasks/" + task.getId() + "/status?status=";
        mockMvc.perform(as(dev, post(url + "DONE")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Task cannot move from todo to done"));
        for (String next : new String[] {"BLOCKED", "IN_PROGRESS", "REVIEW", "DONE", "IN_PROGRESS"}) {
            mockMvc.perform(as(dev, post(url + next))).andExpect(status().isOk()).andExpect(jsonPath("$.status").value(next));
        }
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

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }
}
