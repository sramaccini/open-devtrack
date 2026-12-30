/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.issue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import com.logicwarez.authz.session.SessionAuthentication;
import com.logicwarez.authz.session.SessionContext;
import com.logicwarez.opendevtrack.TestInfrastructure;
import jakarta.servlet.Filter;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

/**
 * A write on an issue that waits for another request to finish with it, or with its parent or the other end of a link,
 * decides on what that request leaves: the security level of now, the project of now. The overlaps are made by holding
 * the row of a subtask. mario is the admin of ODT and WEB, luisa a developer of both. Each test makes the stories it
 * needs, each with a subtask.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql("/project/users.sql")
class WritesAtOnceTest {

    private static final String ORIGIN = "http://localhost:8090";
    private static final String CHANGED = "Someone else changed it in the meantime: reload and try again";
    private static final String NO_PARENT = "The parent is an issue of the same project";

    @Autowired
    WebApplicationContext context;

    @Autowired
    @Qualifier("springSecurityFilterChain")
    Filter security;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TransactionTemplate transactions;

    MockMvc mvc;

    private final SessionAuthentication mario = session("mario", "odt.project.browse", "odt.user.browse",
            "odt.project.create");
    private final SessionAuthentication luisa = session("luisa", "odt.project.browse", "odt.user.browse");

    private static SessionAuthentication session(String username, String... permissions) {
        Instant now = Instant.now();
        return new SessionAuthentication(new SessionContext(username, username, username + "@example.org", "ALPHA",
                List.of(new SessionContext.Tenant("ALPHA", "ALPHA")), List.of(), List.of(permissions), now,
                now.plus(10, ChronoUnit.HOURS)));
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, SessionAuthentication who) {
        return request.with(authentication(who)).with(csrf()).header("Origin", ORIGIN)
                .contentType(MediaType.APPLICATION_JSON);
    }

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        TestInfrastructure.awaitListeners(jdbc);
        jdbc.execute("TRUNCATE odt_project.project, odt_access.project_member, odt_issue.issue, "
                + "odt_access.security_level, odt_search.issue_doc CASCADE");
        for (String key : List.of("ODT", "WEB")) {
            sent(as(post("/api/projects"), mario).content("{\"key\":\"" + key + "\",\"name\":\"" + key + "\"}"), 201);
            sent(as(post("/api/projects/" + key + "/members"), mario)
                    .content("{\"username\":\"luisa\",\"role\":\"developer\"}"), 200);
        }
        sent(as(post("/api/projects/ODT/security-levels"), mario)
                .content("{\"name\":\"Mario\",\"members\":\"user:mario\"}"), 201);
    }

    /** What a request answers: its status, and the title of the Problem or the key of the issue. */
    private record Answer(int status, String text) {
    }

    private Answer answer(MockHttpServletRequestBuilder request) throws Exception {
        var response = mvc.perform(request).andReturn().getResponse();
        String body = response.getContentAsString();
        Map<String, Object> json = body.startsWith("{") ? JsonPath.read(body, "$") : Map.of();
        return new Answer(response.getStatus(), String.valueOf(json.getOrDefault("title", json.get("key"))));
    }

    private String sent(MockHttpServletRequestBuilder request, int expected) throws Exception {
        Answer answer = answer(request);
        assertThat(answer.status()).as(answer.text()).isEqualTo(expected);
        return answer.text();
    }

    private String issue(String type, String parent) throws Exception {
        return sent(create(type, parent, mario), 201);
    }

    /** A story with a subtask, whose row the tests hold. */
    private String story() throws Exception {
        String story = issue("story", null);
        issue("subtask", story);
        return story;
    }

    private String subtaskOf(String story) {
        return jdbc.queryForObject("SELECT 'ODT-' || number FROM odt_issue.issue WHERE parent_id = ? ORDER BY number LIMIT 1",
                String.class, id(story));
    }

    private MockHttpServletRequestBuilder create(String type, String parent, SessionAuthentication who) {
        return as(post("/api/projects/ODT/issues"), who).content("{\"type\":\"" + type + "\",\"summary\":\"A " + type
                + "\"" + (parent == null ? "" : ",\"parent\":\"" + parent + "\"") + "}");
    }

    private MockHttpServletRequestBuilder clone(String key, SessionAuthentication who) {
        return as(post("/api/issues/" + key + "/clone"), who).content("{}");
    }

    private MockHttpServletRequestBuilder patched(String key, String parent, SessionAuthentication who) {
        return as(patch("/api/issues/" + key), who)
                .content("{\"parent\":\"" + parent + "\",\"version\":" + version(key) + "}");
    }

    private MockHttpServletRequestBuilder saved(String key, String parent) {
        return as(put("/api/issues/" + key), mario)
                .content("{\"type\":\"subtask\",\"summary\":\"Changed\",\"parent\":\"" + parent + "\",\"version\":"
                        + version(key) + "}");
    }

    private MockHttpServletRequestBuilder epic(String issue, String epic) {
        return as(post("/api/projects/ODT/epic"), mario)
                .content("{\"issues\":[\"" + issue + "\"],\"epic\":\"" + epic + "\"}");
    }

    private MockHttpServletRequestBuilder secured(String key) {
        return as(patch("/api/issues/" + key), mario)
                .content("{\"securityLevel\":\"Mario\",\"version\":" + version(key) + "}");
    }

    private MockHttpServletRequestBuilder move(String key) {
        return as(post("/api/issues/" + key + "/move"), mario)
                .content("{\"project\":\"WEB\",\"version\":" + version(key) + "}");
    }

    private MockHttpServletRequestBuilder deletion(String key) {
        return as(delete("/api/issues/" + key), mario);
    }

    private MockHttpServletRequestBuilder link(String from, String to) {
        return as(post("/api/issues/" + from + "/links"), mario)
                .content("{\"relation\":\"relates\",\"issue\":\"" + to + "\"}");
    }

    private MockHttpServletRequestBuilder unlink(String from) throws Exception {
        String links = mvc.perform(as(get("/api/issues/" + from + "/links"), mario)).andReturn().getResponse()
                .getContentAsString();
        return as(delete("/api/issues/" + from + "/links/" + JsonPath.read(links, "$[0].id")), mario);
    }

    private UUID id(String key) {
        return jdbc.queryForObject("SELECT i.id FROM odt_issue.issue i JOIN odt_project.project p ON p.id = i.project_id "
                + "WHERE p.tenant_id = 'ALPHA' AND p.project_key || '-' || i.number = ?", UUID.class, key);
    }

    private long version(String key) {
        return jdbc.queryForObject("SELECT version FROM odt_issue.issue WHERE id = ?", Long.class, id(key));
    }

    private String level(String key) {
        return jdbc.queryForObject("SELECT coalesce((SELECT l.name FROM odt_access.security_level l "
                + "WHERE l.id = i.security_level_id), 'none') FROM odt_issue.issue i WHERE i.id = ?", String.class, id(key));
    }

    private int count(String what) {
        return jdbc.queryForObject("SELECT count(*) FROM odt_issue." + what, Integer.class);
    }

    /**
     * Sends {@code first} while the test holds the row of {@code held}, then {@code second} once the first waits, and
     * lets them go when the second waits too, or has answered without waiting: what both answer.
     */
    private List<Answer> atOnce(MockHttpServletRequestBuilder first, MockHttpServletRequestBuilder second, String held)
            throws Exception {
        TestInfrastructure.awaitListeners(jdbc);
        UUID row = id(held);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Answer>> both = transactions.execute(status -> {
                jdbc.queryForObject("SELECT id FROM odt_issue.issue WHERE id = ? FOR NO KEY UPDATE", UUID.class, row);
                Future<Answer> one = pool.submit(() -> answer(first));
                awaitWaiting(1, one);
                assertThat(one).as("the first request waits").isNotDone();
                Future<Answer> two = pool.submit(() -> answer(second));
                awaitWaiting(2, two);
                return List.of(one, two);
            });
            return List.of(both.get(0).get(30, TimeUnit.SECONDS), both.get(1).get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
            TestInfrastructure.awaitListeners(jdbc);
        }
    }

    /** Waits until {@code count} sessions wait for a lock, or the last request is done; fails after 10 seconds. */
    private void awaitWaiting(int count, Future<Answer> last) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        Integer waiting = 0;
        while (System.nanoTime() < end) {
            // Inside a transaction the statistics stay as first read, without this.
            jdbc.execute("SELECT pg_stat_clear_snapshot()");
            waiting = jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity "
                    + "WHERE datname = current_database() AND wait_event_type = 'Lock'", Integer.class);
            if (last.isDone() || waiting != null && waiting >= count) {
                return;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("Only " + waiting + " of " + count + " requests wait for a row");
    }

    /** The story gets a level that luisa is not in while {@code second} waits: what this one answers. */
    private Answer whileSecured(String story, MockHttpServletRequestBuilder second) throws Exception {
        List<Answer> answers = atOnce(secured(story), second, subtaskOf(story));
        assertThat(answers.get(0).status()).as(answers.get(0).text()).isEqualTo(200);
        return answers.get(1);
    }

    /** The issue moves to WEB while {@code second} waits for it: that one asks to read again. */
    private void refusedWhileMoved(String moved, String held, MockHttpServletRequestBuilder second) throws Exception {
        List<Answer> answers = atOnce(move(moved), second, held);
        assertThat(answers.get(0).status()).as(answers.get(0).text()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_issue.issue i JOIN odt_issue.issue p "
                + "ON p.id = i.parent_id WHERE p.project_id <> i.project_id", Integer.class))
                .as("issues whose parent is in another project").isZero();
        assertThat(answers.get(1)).isEqualTo(new Answer(412, CHANGED));
    }

    @Test
    void aSubtaskCreatedWhileItsParentGetsASecurityLevelHasIt() throws Exception {
        String story = story();
        Answer created = whileSecured(story, create("subtask", story, mario));
        assertThat(created.status()).as(created.text()).isEqualTo(201);
        assertThat(level(created.text())).isEqualTo("Mario");

        // Who does not see the parent any more is told the same as for a key that does not exist.
        story = story();
        int before = count("issue");
        assertThat(whileSecured(story, create("subtask", story, luisa))).isEqualTo(new Answer(400, NO_PARENT));
        assertThat(answer(create("subtask", "ODT-999", luisa))).isEqualTo(new Answer(400, NO_PARENT));
        assertThat(count("issue")).isEqualTo(before);
    }

    @Test
    void aSubtaskGivenAParentThatGetsASecurityLevelHasIt() throws Exception {
        String story = story();
        String given = issue("subtask", story());
        Answer changed = whileSecured(story, patched(given, story, mario));
        assertThat(changed.status()).as(changed.text()).isEqualTo(200);
        assertThat(level(given)).isEqualTo("Mario");

        story = story();
        given = issue("subtask", story());
        changed = whileSecured(story, saved(given, story));
        assertThat(changed.status()).as(changed.text()).isEqualTo(200);
        assertThat(level(given)).isEqualTo("Mario");

        story = story();
        given = issue("subtask", story());
        assertThat(whileSecured(story, patched(given, story, luisa))).isEqualTo(new Answer(400, NO_PARENT));
        assertThat(level(given)).isEqualTo("none");
    }

    @Test
    void aCloneOfWhatGetsASecurityLevelHasIt() throws Exception {
        String story = story();
        Answer clone = whileSecured(story, clone(subtaskOf(story), mario));
        assertThat(clone.status()).as(clone.text()).isEqualTo(201);
        assertThat(level(clone.text())).as("the clone of the subtask").isEqualTo("Mario");

        story = story();
        clone = whileSecured(story, clone(story, mario));
        assertThat(clone.status()).as(clone.text()).isEqualTo(201);
        assertThat(level(clone.text())).as("the clone of the story").isEqualTo("Mario");

        // Who does not see the original any more does not get a copy of it.
        story = story();
        int before = count("issue");
        assertThat(whileSecured(story, clone(story, luisa))).isEqualTo(new Answer(404, "Issue not found"));
        story = story();
        assertThat(whileSecured(story, clone(subtaskOf(story), luisa))).isEqualTo(new Answer(404, "Issue not found"));
        assertThat(count("issue")).isEqualTo(before + 2);
    }

    @Test
    void aParentMovedMeanwhileTakesNoIssueOfTheProjectItLeft() throws Exception {
        String story = story();
        refusedWhileMoved(story, subtaskOf(story), create("subtask", story, mario));

        story = story();
        refusedWhileMoved(story, subtaskOf(story), patched(issue("subtask", story()), story, mario));

        story = story();
        refusedWhileMoved(story, subtaskOf(story), saved(issue("subtask", story()), story));
    }

    @Test
    void anEpicMovedMeanwhileTakesNoIssueOfTheProjectItLeft() throws Exception {
        for (int way = 0; way < 4; way++) {
            String epic = issue("epic", null);
            String child = issue("story", epic);
            String other = issue("story", null);
            refusedWhileMoved(epic, child, switch (way) {
                case 0 -> epic(other, epic);
                case 1 -> create("story", epic, mario);
                case 2 -> patched(other, epic, mario);
                default -> clone(child, mario);
            });
        }
    }

    @Test
    void aCloneOfAnIssueMovedMeanwhileIsRefused() throws Exception {
        String story = story();
        refusedWhileMoved(story, subtaskOf(story), clone(subtaskOf(story), mario));
        story = story();
        refusedWhileMoved(story, subtaskOf(story), clone(story, mario));
        assertThat(count("issue WHERE summary LIKE 'CLONE%'")).isZero();
    }

    @Test
    void aParentOrAnOriginalDeletedMeanwhileIsNotTaken() throws Exception {
        for (int way = 0; way < 5; way++) {
            String story = story();
            String subtask = subtaskOf(story);
            String other = issue("subtask", story());
            int before = count("issue");
            List<Answer> answers = atOnce(deletion(story), switch (way) {
                case 0 -> create("subtask", story, mario);
                case 1 -> patched(other, story, mario);
                case 2 -> saved(other, story);
                case 3 -> clone(story, mario);
                default -> clone(subtask, mario);
            }, subtask);
            assertThat(answers.get(0).status()).isEqualTo(204);
            assertThat(answers.get(1)).as("way " + way).isEqualTo(new Answer(412, CHANGED));
            assertThat(count("issue")).isEqualTo(before - 2);
        }
        String epic = issue("epic", null);
        String child = issue("story", epic);
        List<Answer> answers = atOnce(deletion(epic), epic(issue("story", null), epic), child);
        assertThat(answers).containsExactly(new Answer(204, "null"), new Answer(412, CHANGED));
    }

    @Test
    void aLinkOfAnIssueMovedMeanwhileIsNeitherAddedNorRemoved() throws Exception {
        String other = issue("story", null);
        String story = story();
        refusedWhileMoved(story, subtaskOf(story), link(story, other));
        story = story();
        refusedWhileMoved(story, subtaskOf(story), link(other, story));
        assertThat(count("issue_link")).isZero();

        story = story();
        sent(link(story, other), 201);
        refusedWhileMoved(story, subtaskOf(story), unlink(story));
        assertThat(count("issue_link")).isOne();

        // Removing a link is a change of the issue that asks it: where the other end is does not count.
        story = story();
        String own = issue("story", null);
        sent(link(own, story), 201);
        List<Answer> answers = atOnce(move(story), unlink(own), subtaskOf(story));
        assertThat(answers).extracting(Answer::status).containsExactly(200, 204);
        assertThat(count("issue_link")).isOne();
    }

    @Test
    void aLinkOfAnIssueDeletedMeanwhileIsRefused() throws Exception {
        String other = issue("story", null);
        for (int way = 0; way < 3; way++) {
            String story = story();
            if (way > 1) {
                sent(link(story, other), 201);
            }
            List<Answer> answers = atOnce(deletion(story), switch (way) {
                case 0 -> link(story, other);
                case 1 -> link(other, story);
                default -> unlink(story);
            }, subtaskOf(story));
            assertThat(answers.get(0).status()).isEqualTo(204);
            assertThat(answers.get(1)).as("way " + way).isEqualTo(new Answer(412, CHANGED));
            assertThat(count("issue_link")).isZero();
        }
    }

    /** The link goes with the issue at its other end, whose row the removal of a link does not take. */
    @Test
    void aLinkThatGoesWithTheOtherIssueMeanwhileIsNotRemovedTwice() throws Exception {
        String own = issue("story", null);
        String other = issue("story", null);
        sent(link(own, other), 201);
        MockHttpServletRequestBuilder unlink = unlink(own);
        TestInfrastructure.awaitListeners(jdbc);
        UUID gone = id(other);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Answer> removal = transactions.execute(status -> {
                jdbc.update("DELETE FROM odt_issue.issue WHERE id = ?", gone);
                Future<Answer> waiting = pool.submit(() -> answer(unlink));
                awaitWaiting(1, waiting);
                assertThat(waiting).as("the removal waits").isNotDone();
                return waiting;
            });
            assertThat(removal.get(30, TimeUnit.SECONDS)).isEqualTo(new Answer(412, CHANGED));
        } finally {
            pool.shutdownNow();
            TestInfrastructure.awaitListeners(jdbc);
        }
        assertThat(count("issue_link")).isZero();
    }

    @Test
    void aVoteForAnIssueMovedOrDeletedMeanwhileIsRefused() throws Exception {
        String story = story();
        refusedWhileMoved(story, subtaskOf(story), as(post("/api/issues/" + story + "/votes"), luisa));
        assertThat(count("vote")).isZero();

        story = story();
        sent(as(post("/api/issues/" + story + "/votes"), luisa), 204);
        refusedWhileMoved(story, subtaskOf(story), as(delete("/api/issues/" + story + "/votes/me"), luisa));
        assertThat(count("vote")).isOne();

        for (boolean vote : List.of(true, false)) {
            story = story();
            String votes = "/api/issues/" + story + "/votes";
            List<Answer> answers = atOnce(deletion(story),
                    as(vote ? post(votes) : delete(votes + "/me"), luisa), subtaskOf(story));
            assertThat(answers).containsExactly(new Answer(204, "null"), new Answer(404, "Issue not found"));
        }
        assertThat(count("vote")).isOne();
    }
}
