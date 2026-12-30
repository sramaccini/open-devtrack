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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.logicwarez.authz.session.SessionAuthentication;
import com.logicwarez.authz.session.SessionContext;
import com.logicwarez.opendevtrack.TestInfrastructure;
import com.logicwarez.opendevtrack.access.ArchivePermission;
import com.logicwarez.opendevtrack.access.PermissionSchemes;
import com.logicwarez.opendevtrack.issue.IssueEvents.FieldChange;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueChanged;
import jakarta.servlet.Filter;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

/**
 * The changes of the settings reach archived issues (ADR-39, question B), and they never stop an archive or a delete
 * of the same issues, nor are stopped by one: each takes the rows of its issues first, in the order of the others. The
 * overlaps are made by holding the row of the subtask. ODT-1 is a story, ODT-2 its subtask, both in progress. mario is
 * the admin; rosa, of {@code privacy/users.sql}, is the user removed.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql({"/project/users.sql", "/privacy/users.sql"})
@RecordApplicationEvents
class ArchivedSettingsApiTest {

    private static final String ORIGIN = "http://localhost:8090";
    private static final String WORKFLOW = "/api/projects/ODT/workflow";
    private static final String WORKFLOWS = "/api/projects/ODT/workflows";

    @Autowired
    WebApplicationContext context;

    @Autowired
    @Qualifier("springSecurityFilterChain")
    Filter security;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PermissionSchemes schemes;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    ArchivedIssues archivedIssues;

    @Autowired
    ApplicationEvents events;

    MockMvc mvc;

    private final SessionAuthentication mario = session("mario", "odt.project.browse", "odt.user.browse",
            "odt.project.create", "odt.project.admin", "authz.rbac.manage");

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
        jdbc.execute("TRUNCATE odt_project.project, odt_access.project_member, odt_access.team, odt_issue.issue, "
                + "odt_audit.issue_change, odt_search.issue_doc, odt_workflow.workflow, odt_workflow.workflow_scheme, "
                + "odt_agile.board, odt_agile.board_column CASCADE");
        ArchivePermission.give(schemes, jdbc, "ALPHA");
        send(as(post("/api/projects"), mario).content("{\"key\":\"ODT\",\"name\":\"OpenDevTrack\"}"), 201);
        send(as(post("/api/projects/ODT/members"), mario)
                .content("{\"username\":\"rosa\",\"role\":\"developer\"}"), 200);
        send(as(post("/api/projects/ODT/issues"), mario).content("{\"type\":\"story\",\"summary\":\"Login\"}"), 201);
        send(as(post("/api/projects/ODT/issues"), mario)
                .content("{\"type\":\"subtask\",\"summary\":\"Form\",\"parent\":\"ODT-1\"}"), 201);
        for (String key : List.of("ODT-1", "ODT-2")) {
            send(as(post("/api/issues/" + key + "/transitions"), mario)
                    .content("{\"transition\":\"start\",\"version\":" + version(key) + "}"), 200);
        }
        TestInfrastructure.awaitListeners(jdbc);
    }

    @AfterEach
    void takeBack() {
        TestInfrastructure.awaitListeners(jdbc);
        ArchivePermission.take(schemes, jdbc);
    }

    private void send(MockHttpServletRequestBuilder request, int expected) throws Exception {
        mvc.perform(request).andExpect(status().is(expected));
    }

    private String read(String url) throws Exception {
        return mvc.perform(as(get(url), mario)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private int version(String key) throws Exception {
        return JsonPath.read(read("/api/issues/" + key), "$.version");
    }

    private String statusOf(String key) throws Exception {
        return JsonPath.read(read("/api/issues/" + key), "$.status");
    }

    private boolean archived(String key) throws Exception {
        return JsonPath.read(read("/api/issues/" + key), "$.archived");
    }

    private UUID id(String key) {
        return jdbc.queryForObject("SELECT id FROM odt_issue.issue WHERE number = ?", UUID.class,
                Integer.parseInt(key.substring(key.indexOf('-') + 1)));
    }

    private int issues() {
        return jdbc.queryForObject("SELECT count(*) FROM odt_issue.issue", Integer.class);
    }

    private MockHttpServletRequestBuilder archive() throws Exception {
        return as(post("/api/issues/ODT-1/archive"), mario).content("{\"version\":" + version("ODT-1") + "}");
    }

    private MockHttpServletRequestBuilder deletion() {
        return as(delete("/api/issues/ODT-1"), mario);
    }

    /** A copy of the default workflow without in_progress, whose issues go to fixing, of the same category. */
    private String withoutInProgress() throws Exception {
        String id = JsonPath.read(mvc.perform(as(post(WORKFLOWS), mario).content("{\"name\":\"Small\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        String statuses = WORKFLOWS + "/" + id + "/statuses";
        send(as(post(statuses), mario)
                .content("{\"code\":\"fixing\",\"category\":\"in_progress\",\"position\":2}"), 201);
        send(as(post(statuses + "/in_progress/remove"), mario)
                .content("{\"moveTo\":\"fixing\",\"version\":" + versionOf(WORKFLOWS + "/" + id) + "}"), 200);
        return WORKFLOWS + "/" + id;
    }

    private int versionOf(String workflow) throws Exception {
        return JsonPath.read(read(workflow), "$.version");
    }

    private int defaultVersion() throws Exception {
        return JsonPath.read(read(WORKFLOW + "/statuses"), "$[0].version");
    }

    /** The subtask first: a request that moved one type after the other would hold it and ask for its story. */
    private MockHttpServletRequestBuilder remap() throws Exception {
        String workflow = withoutInProgress();
        return as(put(workflow), mario)
                .content("{\"types\":[\"subtask\",\"story\"],\"version\":" + versionOf(workflow) + "}");
    }

    /** The removal of in_progress from the default workflow, its issues moved to fixing. */
    private MockHttpServletRequestBuilder removal() throws Exception {
        send(as(post(WORKFLOW + "/statuses"), mario)
                .content("{\"code\":\"fixing\",\"category\":\"in_progress\",\"position\":2,\"version\":"
                        + defaultVersion() + "}"), 201);
        return as(post(WORKFLOW + "/statuses/in_progress/remove"), mario)
                .content("{\"moveTo\":\"fixing\",\"version\":" + defaultVersion() + "}");
    }

    /**
     * Sends the two requests one after the other while the test holds the row of the subtask, each one only when the
     * one before waits, then lets it go: they overlap.
     */
    private List<Integer> atOnce(MockHttpServletRequestBuilder first, MockHttpServletRequestBuilder second)
            throws Exception {
        TestInfrastructure.awaitListeners(jdbc);
        UUID subtask = id("ODT-2");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> sent = transactions.execute(status -> {
                // What a write of the issue takes: the checks of the foreign keys of what is beside it go through.
                jdbc.queryForObject("SELECT id FROM odt_issue.issue WHERE id = ? FOR NO KEY UPDATE", UUID.class,
                        subtask);
                Future<Integer> one = sent(pool, first);
                awaitWaiting(1);
                Future<Integer> two = sent(pool, second);
                awaitWaiting(2);
                return List.of(one, two);
            });
            return List.of(sent.get(0).get(30, TimeUnit.SECONDS), sent.get(1).get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
            TestInfrastructure.awaitListeners(jdbc);
        }
    }

    private Future<Integer> sent(ExecutorService pool, MockHttpServletRequestBuilder request) {
        return pool.submit(() -> mvc.perform(request).andReturn().getResponse().getStatus());
    }

    /** Waits until {@code count} sessions wait for a lock; fails after 10 seconds. */
    private void awaitWaiting(int count) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        Integer waiting = 0;
        while (System.nanoTime() < end) {
            // Inside a transaction the statistics stay as first read, without this.
            jdbc.execute("SELECT pg_stat_clear_snapshot()");
            waiting = jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity "
                    + "WHERE datname = current_database() AND wait_event_type = 'Lock'", Integer.class);
            if (waiting != null && waiting >= count) {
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

    private void bothIn(String status, boolean archived) throws Exception {
        for (String key : List.of("ODT-1", "ODT-2")) {
            assertThat(statusOf(key)).as(key).isEqualTo(status);
            assertThat(archived(key)).as(key).isEqualTo(archived);
        }
    }

    @Test
    void aRemapSentBeforeTheArchiveMovesBothAndTheArchiveHasAnOldVersion() throws Exception {
        assertThat(atOnce(remap(), archive())).containsExactly(200, 412);
        bothIn("fixing", false);
    }

    @Test
    void aRemapSentAfterTheArchiveMovesTheArchivedIssuesToo() throws Exception {
        MockHttpServletRequestBuilder remap = remap();
        assertThat(atOnce(archive(), remap)).containsExactly(200, 200);
        bothIn("fixing", true);
    }

    @Test
    void aRemapAndTheDeleteOfTheStoryEndInBothOrders() throws Exception {
        assertThat(atOnce(remap(), deletion())).containsExactly(200, 204);
        assertThat(issues()).isZero();
    }

    @Test
    void theDeleteOfTheStoryAndARemapEndInBothOrders() throws Exception {
        MockHttpServletRequestBuilder remap = remap();
        assertThat(atOnce(deletion(), remap)).containsExactly(204, 200);
        assertThat(issues()).isZero();
    }

    @Test
    void aStatusRemovedBeforeTheArchiveMovesBothAndTheArchiveHasAnOldVersion() throws Exception {
        assertThat(atOnce(removal(), archive())).containsExactly(200, 412);
        bothIn("fixing", false);
    }

    @Test
    void aStatusRemovedAfterTheArchiveMovesTheArchivedIssuesToo() throws Exception {
        MockHttpServletRequestBuilder removal = removal();
        assertThat(atOnce(archive(), removal)).containsExactly(200, 200);
        bothIn("fixing", true);
    }

    @Test
    void aStatusRemovedAndTheDeleteOfTheStoryEndInBothOrders() throws Exception {
        assertThat(atOnce(removal(), deletion())).containsExactly(200, 204);
        assertThat(issues()).isZero();
    }

    @Test
    void theDeleteOfTheStoryAndAStatusRemovedEndInBothOrders() throws Exception {
        MockHttpServletRequestBuilder removal = removal();
        assertThat(atOnce(deletion(), removal)).containsExactly(204, 200);
        assertThat(issues()).isZero();
    }

    /** Each issue has its one change of status, with its event; an archived one like the others. */
    @Test
    void aRemapAndAStatusRemovedWriteOneChangeForEachIssue() throws Exception {
        send(as(post("/api/projects/ODT/issues"), mario).content("{\"summary\":\"Other\"}"), 201);
        send(as(post("/api/issues/ODT-3/transitions"), mario)
                .content("{\"transition\":\"start\",\"version\":" + version("ODT-3") + "}"), 200);
        send(archive(), 200);
        String workflow = withoutInProgress();
        TestInfrastructure.awaitListeners(jdbc);
        events.clear();

        send(as(put(workflow), mario)
                .content("{\"types\":[\"subtask\",\"story\"],\"version\":" + versionOf(workflow) + "}"), 200);
        assertThat(changes()).containsExactlyInAnyOrder("ODT-1 status in_progress fixing",
                "ODT-2 status in_progress fixing");

        // The default workflow serves the tasks: the status removed there counts its one issue.
        events.clear();
        mvc.perform(removal()).andExpect(status().isOk()).andExpect(jsonPath("$.moved").value(1));
        assertThat(changes()).containsExactly("ODT-3 status in_progress fixing");

        // And the other way, an archived issue among them: moved counts them as the others.
        events.clear();
        mvc.perform(as(post(workflow + "/statuses"), mario)
                .content("{\"code\":\"waiting\",\"category\":\"in_progress\",\"position\":2,\"version\":"
                        + versionOf(workflow) + "}")).andExpect(status().isCreated());
        mvc.perform(as(post(workflow + "/statuses/fixing/remove"), mario)
                        .content("{\"moveTo\":\"waiting\",\"version\":" + versionOf(workflow) + "}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.moved").value(2));
        assertThat(changes()).containsExactlyInAnyOrder("ODT-1 status fixing waiting", "ODT-2 status fixing waiting");
    }

    private List<String> changes() {
        List<String> all = new ArrayList<>();
        events.stream(IssueChanged.class).forEach(e -> {
            for (FieldChange c : e.changes()) {
                all.add(e.key() + " " + c.field() + " " + c.from() + " " + c.to());
            }
        });
        return all;
    }

    @Test
    void aTeamDeletedAndTheArchiveOfItsIssuesBothEnd() throws Exception {
        String team = JsonPath.read(mvc.perform(as(post("/api/teams"), mario).content("{\"name\":\"Core\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        // The subtask first: its row is then the first one that a query by team finds.
        for (String key : List.of("ODT-2", "ODT-1")) {
            send(as(patch("/api/issues/" + key), mario)
                    .content("{\"team\":\"Core\",\"version\":" + version(key) + "}"), 200);
        }

        // The issues lose the team after the commit of its removal: they wait first, and the archive after them.
        assertThat(atOnce(as(delete("/api/teams/" + team), mario), archive())).containsExactly(204, 412);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_issue.issue WHERE team_id IS NOT NULL", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt.event_publication WHERE completion_date IS NULL",
                Integer.class)).as("listeners that failed").isZero();
    }

    /** The story has the user in a custom field of type user only, the subtask as its assignee. */
    @Test
    void aUserRemovedAndTheArchiveOfTheirIssuesBothEnd() throws Exception {
        send(as(post("/api/projects/ODT/field-definitions"), mario)
                .content("{\"key\":\"tester\",\"label\":\"Tester\",\"type\":\"user\"}"), 201);
        send(as(patch("/api/issues/ODT-1"), mario)
                .content("{\"custom\":{\"tester\":\"rosa\"},\"version\":" + version("ODT-1") + "}"), 200);
        send(as(patch("/api/issues/ODT-2"), mario)
                .content("{\"assignee\":\"rosa\",\"version\":" + version("ODT-2") + "}"), 200);

        assertThat(atOnce(as(post("/api/admin/users/rosa/remove"), mario).content("{\"confirm\":\"rosa\"}"),
                archive())).containsExactly(200, 412);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_issue.issue WHERE assignee = 'rosa' "
                + "OR custom ->> 'tester' = 'rosa'", Integer.class)).isZero();
    }

    /** More than the 65,535 parameters of one statement: the issues of a status or of a team can be that many. */
    @Test
    void theRowsOfAVeryLargeProjectAreTakenInOneCall() throws Exception {
        send(archive(), 200);
        List<UUID> ids = new ArrayList<>(List.of(id("ODT-1"), id("ODT-2")));
        for (int i = 0; i < 70_000; i++) {
            ids.add(UUID.randomUUID());
        }

        Set<UUID> archived = transactions.execute(status -> archivedIssues.among(ArchivedIssues.Lock.CHANGE, ids));

        assertThat(archived).containsExactlyInAnyOrder(id("ODT-1"), id("ODT-2"));
    }
}
