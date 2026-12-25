package com.devpulsex.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.devpulsex.model.*;
import com.devpulsex.repository.*;
import com.sun.net.httpserver.HttpServer;

/** The Trello integration against a local server that answers the way Trello does. */
class TrelloIntegrationTest extends BaseIntegrationTest {

    private record Reply(int status, String body) {}

    private static final String TOKEN = "ATTAgoodtoken";
    // Contains 401 and 429: errors used to be recognised by searching the message, which includes the URL.
    private static final String BOARD = "5f401a429c403b";
    private static final Map<String, Reply> replies = new ConcurrentHashMap<>();
    private static final List<String> requests = new CopyOnWriteArrayList<>();
    private static final HttpServer trello = startTrello();

    @Autowired private UserRepository users;
    @Autowired private TeamRepository teams;
    @Autowired private ProjectRepository projects;
    @Autowired private TaskRepository tasks;

    private final String id = UUID.randomUUID().toString().substring(0, 8);
    private final String email = "trello-" + id + "@example.com";
    private Project project;
    private String jwt;

    private static HttpServer startTrello() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/1", exchange -> {
                String path = exchange.getRequestURI().getPath().substring(2);
                requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
                String auth = exchange.getRequestHeaders().getFirst("Authorization");
                boolean valid = ("OAuth oauth_consumer_key=\"test-key\", oauth_token=\"" + TOKEN + "\"").equals(auth);
                Reply reply = valid ? replies.getOrDefault(path, new Reply(404, "not found")) : new Reply(401, "invalid token");
                byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", reply.status() == 200 ? "application/json" : "text/plain");
                exchange.sendResponseHeaders(reply.status(), body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @DynamicPropertySource
    static void trelloUrl(DynamicPropertyRegistry registry) {
        registry.add("trello.api.base-url", () -> "http://127.0.0.1:" + trello.getAddress().getPort() + "/1");
    }

    @AfterAll
    static void stopTrello() {
        trello.stop(0);
    }

    @BeforeEach
    void setUp() throws Exception {
        replies.clear();
        requests.clear();
        replies.put("/members/me", new Reply(200, "{\"id\":\"m1\",\"username\":\"harsha\",\"fullName\":\"H\"}"));
        TestUtils.registerUser(mockMvc, email, "Admin@123");
        TestUtils.promoteUser(users, email, Role.MANAGER);
        jwt = TestUtils.loginUser(mockMvc, email, "Admin@123");
        User manager = users.findByEmail(email).orElseThrow();
        Team team = teams.save(Team.builder().name("trello-" + id).members(new HashSet<>(Set.of(manager))).build());
        project = projects.save(Project.builder().name("trello-" + id).team(team).trelloBoardId(BOARD).build());
    }

    @Test
    void linkingStoresAnEncryptedTokenAndUnlinkingRevokesIt() throws Exception {
        link(TOKEN).andExpect(status().isOk())
                .andExpect(jsonPath("$.user.trelloUsername").value("harsha"))
                .andExpect(jsonPath("$.token").isNotEmpty());
        assertThat(users.findByEmail(email).orElseThrow().getTrelloAccessToken()).isNotBlank().doesNotContain(TOKEN);

        mockMvc.perform(auth(post("/api/auth/trello/unlink"))).andExpect(status().isNoContent());
        assertThat(requests).contains("DELETE /1/tokens/" + TOKEN);
        User user = users.findByEmail(email).orElseThrow();
        assertThat(user.getTrelloAccessToken()).isNull();
        assertThat(user.getTrelloUsername()).isNull();
    }

    @Test
    void anAccountIsNotLinkedUnlessTrelloAcceptsTheToken() throws Exception {
        link("wrong").andExpect(status().isBadRequest()).andExpect(jsonPath("$.message", containsString("re-link")));
        link("a\\\"b").andExpect(status().isBadRequest());
        replies.put("/members/me", new Reply(503, "down"));
        link(TOKEN).andExpect(status().isBadGateway());
        assertThat(users.findByEmail(email).orElseThrow().getTrelloId()).isNull();

        mockMvc.perform(post("/api/auth/trello/link").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + TOKEN + "\",\"state\":\"s\"}")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/trello/unlink")).andExpect(status().isUnauthorized());
    }

    @Test
    void aBoardIsReadInOneRequestWithNamesInsteadOfIds() throws Exception {
        link(TOKEN);
        requests.clear();
        board(list("l2", "Done", 2) + "," + list("l1", "To Do", 1),
                card("c2", "Second", "", "l1", 20) + "," + card("c1", "First", "d", "l1", 10));

        mockMvc.perform(auth(get("/api/trello/boards/" + BOARD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lists[*].listName", contains("To Do", "Done")))
                .andExpect(jsonPath("$.lists[0].cards[*].name", contains("First", "Second")))
                .andExpect(jsonPath("$.lists[0].cards[0].members", contains("Harsha T")))
                .andExpect(jsonPath("$.lists[0].cards[0].labels", contains("red")))
                .andExpect(jsonPath("$.lists[1].cards.length()").value(0));
        assertThat(requests).hasSize(1);
        assertThat(requests.getFirst()).doesNotContain(TOKEN);
        mockMvc.perform(auth(get("/api/dashboard/trello/" + project.getId()))).andExpect(status().isOk());
    }

    @Test
    void trelloErrorsSayWhatToDo() throws Exception {
        link(TOKEN);
        String url = "/api/trello/boards/" + BOARD;
        mockMvc.perform(auth(get(url))).andExpect(status().isNotFound()).andExpect(jsonPath("$.message", containsString("board")));
        replies.put("/boards/" + BOARD, new Reply(401, "unauthorized permission requested"));
        mockMvc.perform(auth(get(url))).andExpect(status().isNotFound());
        replies.put("/boards/" + BOARD, new Reply(401, "expired token"));
        mockMvc.perform(auth(get(url))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.message", containsString("re-link")));
        replies.put("/boards/" + BOARD, new Reply(401, "invalid key"));
        mockMvc.perform(auth(get(url))).andExpect(status().isBadGateway());
        replies.put("/boards/" + BOARD, new Reply(500, "oops"));
        requests.clear();
        mockMvc.perform(auth(get(url))).andExpect(status().isBadGateway());
        assertThat(requests).hasSize(1);
    }

    @Test
    void syncFollowsCardsAndKeepsLocalWork() throws Exception {
        link(TOKEN);
        String lists = list("l1", "To Do", 1) + "," + list("l2", "In Progress", 2) + "," + list("l3", "Done", 3);
        // Two different cards with the same text are two tasks.
        board(lists, card("c1", "Same", "", "l1", 1) + "," + card("c2", "Same", "", "l1", 2) + "," + card("c3", "Ship", "", "l2", 1));
        sync(3, 0, 0);
        sync(0, 0, 3);

        // Work done here survives a sync while the card stays as it was.
        Task ship = task("c3");
        ship.setStatus(TaskStatus.REVIEW);
        ship.setTitle("Ship it (local)");
        tasks.save(ship);
        sync(0, 0, 3);
        assertThat(task("c3").getStatus()).isEqualTo(TaskStatus.REVIEW);

        // Moving a card updates the status only; renaming it updates the text only.
        board(lists, card("c1", "Renamed", "new", "l1", 1) + "," + card("c2", "Same", "", "l1", 2) + "," + card("c3", "Ship", "", "l3", 1));
        sync(0, 2, 1);
        assertThat(task("c3").getStatus()).isEqualTo(TaskStatus.DONE);
        assertThat(task("c3").getTitle()).isEqualTo("Ship it (local)");
        assertThat(task("c1").getTitle()).isEqualTo("Renamed");
        assertThat(tasks.findByProject_Id(project.getId())).hasSize(3);
    }

    @Test
    void tasksImportedBeforeCardsWereTrackedAreNotDuplicated() throws Exception {
        link(TOKEN);
        tasks.save(Task.builder().title("Old").description("").project(project).status(TaskStatus.IN_PROGRESS).build());
        String lists = list("l1", "To Do", 1) + "," + list("l3", "Done", 3);
        board(lists, card("c1", "Old", "", "l1", 1));
        sync(0, 0, 1);
        assertThat(task("c1").getStatus()).isEqualTo(TaskStatus.IN_PROGRESS);
        board(lists, card("c1", "Old", "", "l3", 1));
        sync(0, 1, 0);
        assertThat(task("c1").getStatus()).isEqualTo(TaskStatus.DONE);
    }

    @Test
    void listNamesBecomeStatusesAndLongTextIsCut() throws Exception {
        link(TOKEN);
        String[] names = {"Done", "Abandoned", "Incomplete", "Not done", "IN_PROGRESS", "Code Review", "Blocked", "Backlog"};
        StringBuilder lists = new StringBuilder();
        StringBuilder cards = new StringBuilder();
        for (int i = 0; i < names.length; i++) {
            lists.append(i == 0 ? "" : ",").append(list("l" + i, names[i], i));
            cards.append(i == 0 ? "" : ",").append(card("n" + i, i == 0 ? "x".repeat(254) + "😀" : "card" + i, "y".repeat(2500), "l" + i, 1));
        }
        board(lists.toString(), cards.toString());
        sync(names.length, 0, 0);
        sync(0, 0, names.length);
        TaskStatus[] expected = {TaskStatus.DONE, TaskStatus.TODO, TaskStatus.TODO, TaskStatus.TODO,
                TaskStatus.IN_PROGRESS, TaskStatus.REVIEW, TaskStatus.BLOCKED, TaskStatus.TODO};
        for (int i = 0; i < names.length; i++) {
            assertThat(task("n" + i).getStatus()).as(names[i]).isEqualTo(expected[i]);
        }
        assertThat(task("n0").getTitle()).isEqualTo("x".repeat(254));
        assertThat(task("n0").getDescription()).hasSize(2000);
    }

    private Task task(String cardId) {
        return tasks.findByProject_Id(project.getId()).stream()
                .filter(task -> cardId.equals(task.getTrelloCardId())).findFirst().orElseThrow();
    }

    private void sync(int created, int updated, int ignored) throws Exception {
        mockMvc.perform(auth(post("/api/trello/project/" + project.getId() + "/sync-tasks")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(created))
                .andExpect(jsonPath("$.updated").value(updated))
                .andExpect(jsonPath("$.ignored").value(ignored));
    }

    private org.springframework.test.web.servlet.ResultActions link(String token) throws Exception {
        return mockMvc.perform(auth(post("/api/auth/trello/link")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\",\"state\":\"s\"}"));
    }

    private MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder request) {
        return request.header("Authorization", "Bearer " + jwt);
    }

    private static void board(String lists, String cards) {
        replies.put("/boards/" + BOARD, new Reply(200, "{\"id\":\"" + BOARD + "\",\"lists\":[" + lists + "],\"cards\":[" + cards
                + "],\"members\":[{\"id\":\"m1\",\"fullName\":\"Harsha T\",\"username\":\"harsha\"}]}"));
    }

    private static String list(String id, String name, int pos) {
        return "{\"id\":\"%s\",\"name\":\"%s\",\"pos\":%d}".formatted(id, name, pos);
    }

    private static String card(String id, String name, String desc, String list, int pos) {
        return "{\"id\":\"%s\",\"name\":\"%s\",\"desc\":\"%s\",\"idList\":\"%s\",\"pos\":%d,\"idMembers\":[\"m1\"],\"labels\":[{\"name\":\"\",\"color\":\"red\"}]}"
                .formatted(id, name, desc, list, pos);
    }
}
