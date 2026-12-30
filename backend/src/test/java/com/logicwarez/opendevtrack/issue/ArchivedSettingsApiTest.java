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
import org.springframework.context.ApplicationEventPublisher;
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
 * the admin; rosa, of {@code privacy/users.sql}, is the user removed, and the one who watches. A change that reaches an
 * archived issue is in its history and in the webhooks, runs no rule and tells nobody.
 */
@SpringBootTest(properties = {"odt.webhooks.allow-private=true", "odt.webhooks.delay=PT1H"})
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

    @Autowired
    ApplicationEventPublisher publisher;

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
                + "odt_agile.board, odt_agile.board_column, odt_integration.webhook, odt_integration.delivery, "
                + "odt_notification.message, odt_automation.rule, odt_automation.run, odt_access.security_level CASCADE");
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

    /**
     * ODT-3 is another story in progress, never archived; rosa watches the three, a rule waits for any change and a
     * webhook for {@code issue.changed}. Then the story and its subtask are archived, and what was sent so far is
     * forgotten.
     */
    private void followedAndArchived() throws Exception {
        send(as(post("/api/projects/ODT/issues"), mario).content("{\"type\":\"story\",\"summary\":\"Other\"}"), 201);
        send(as(post("/api/issues/ODT-3/transitions"), mario)
                .content("{\"transition\":\"start\",\"version\":" + version("ODT-3") + "}"), 200);
        for (String key : List.of("ODT-1", "ODT-2", "ODT-3")) {
            send(as(post("/api/issues/" + key + "/watchers"), session("rosa", "odt.project.browse")), 204);
        }
        send(as(post("/api/projects/ODT/rules"), mario)
                .content("{\"name\":\"Seen\",\"trigger\":\"issue.changed\",\"actions\":\"add label seen\"}"), 201);
        send(as(post("/api/projects/ODT/webhooks"), mario)
                .content("{\"name\":\"Bot\",\"url\":\"http://127.0.0.1:9/hook\",\"events\":[\"issue.changed\"]}"), 201);
        send(archive(), 200);
        forgetWhatWasSent();
    }

    private void forgetWhatWasSent() {
        TestInfrastructure.awaitListeners(jdbc);
        jdbc.execute("TRUNCATE odt_notification.message, odt_integration.delivery, odt_automation.run");
    }

    private List<String> messages() {
        return jdbc.queryForList("SELECT recipient || ' ' || issue_key || ' ' || kind FROM odt_notification.message "
                + "ORDER BY 1", String.class);
    }

    /** How many changes of the field to the value the history of the issue has. */
    private int inHistory(String key, String field, String to) {
        return jdbc.queryForObject("SELECT count(*) FROM odt_audit.issue_change WHERE issue_id = ? AND field = ? "
                + "AND new_value IS NOT DISTINCT FROM ?", Integer.class, id(key), field, to);
    }

    /** How many webhook events issue.changed have the field of the issue. */
    private int inWebhooks(String key, String field) {
        return jdbc.queryForObject("SELECT count(*) FROM odt_integration.delivery WHERE event = 'issue.changed' "
                        + "AND payload LIKE ? AND payload LIKE ?", Integer.class, "%\"key\":\"" + key + "\"%",
                "%\"field\":\"" + field + "\"%");
    }

    private List<String> outcomes(String key) {
        return jdbc.queryForList("SELECT DISTINCT outcome FROM odt_automation.run WHERE issue_id = ?", String.class, id(key));
    }

    /** ODT-1 and ODT-2 moved to fixing while archived, ODT-3 while active. */
    private void movedQuietly() throws Exception {
        TestInfrastructure.awaitListeners(jdbc);
        for (String key : List.of("ODT-1", "ODT-2")) {
            assertThat(statusOf(key)).as(key).isEqualTo("fixing");
            assertThat(archived(key)).as(key).isTrue();
            assertThat(inHistory(key, "status", "fixing")).as(key).isEqualTo(1);
            assertThat(inWebhooks(key, "status")).as(key).isEqualTo(1);
            assertThat(outcomes(key)).as(key).containsExactly("skipped");
        }
        assertThat(outcomes("ODT-3")).contains("success");
        assertThat(messages()).containsExactly("rosa ODT-3 transitioned");
    }

    @Test
    void aStatusRemovedReachesAnArchivedIssueAndTellsNobody() throws Exception {
        followedAndArchived();
        send(removal(), 200);
        movedQuietly();

        // The restore gives it back with the status it has now.
        send(as(post("/api/issues/ODT-1/restore"), mario).content("{\"version\":" + version("ODT-1") + "}"), 200);
        bothIn("fixing", false);
    }

    @Test
    void aSchemeWithAnotherWorkflowReachesAnArchivedIssueAndTellsNobody() throws Exception {
        followedAndArchived();
        send(remap(), 200);
        movedQuietly();
    }

    /** A team tells nobody, also of an active issue: what is left is the history, the webhook and the rule. */
    @Test
    void aTeamDeletedLeavesAnArchivedIssueWithoutATeam() throws Exception {
        String team = JsonPath.read(mvc.perform(as(post("/api/teams"), mario).content("{\"name\":\"Core\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        for (String key : List.of("ODT-1", "ODT-2")) {
            send(as(patch("/api/issues/" + key), mario)
                    .content("{\"team\":\"Core\",\"version\":" + version(key) + "}"), 200);
        }
        followedAndArchived();

        send(as(delete("/api/teams/" + team), mario), 204);
        TestInfrastructure.awaitListeners(jdbc);

        for (String key : List.of("ODT-1", "ODT-2")) {
            assertThat(jdbc.queryForObject("SELECT team_id FROM odt_issue.issue WHERE id = ?", UUID.class, id(key)))
                    .as(key).isNull();
            assertThat(archived(key)).as(key).isTrue();
            assertThat(inHistory(key, "team", null)).as(key).isEqualTo(1);
            assertThat(inWebhooks(key, "team")).as(key).isEqualTo(1);
            assertThat(outcomes(key)).as(key).containsExactly("skipped");
        }
        assertThat(messages()).isEmpty();
    }

    /** The messages are written after the commit: an archive may come first, and the change before it is still told. */
    @Test
    void aChangeMadeBeforeTheArchiveAndHandledAfterItStillSendsItsMessage() throws Exception {
        Instant before = Instant.now();
        followedAndArchived();
        UUID project = jdbc.queryForObject("SELECT project_id FROM odt_issue.issue WHERE id = ?", UUID.class,
                id("ODT-1"));

        transactions.executeWithoutResult(s -> publisher.publishEvent(new IssueChanged(id("ODT-1"), project, "ODT-1",
                "mario", before, List.of(new FieldChange("status", "todo", "in_progress")))));
        TestInfrastructure.awaitListeners(jdbc);

        assertThat(messages()).containsExactly("rosa ODT-1 transitioned");
    }

    @Test
    void aSecurityLevelThatOnlyArchivedIssuesUseIsNotDeleted() throws Exception {
        String level = JsonPath.read(mvc.perform(as(post("/api/projects/ODT/security-levels"), mario)
                        .content("{\"name\":\"Staff\",\"members\":\"role:admin\\nreporter\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        send(as(patch("/api/issues/ODT-1"), mario)
                .content("{\"securityLevel\":\"Staff\",\"version\":" + version("ODT-1") + "}"), 200);
        send(archive(), 200);

        send(as(delete("/api/projects/ODT/security-levels/" + level), mario), 409);
    }

    /**
     * Here the story is rosa's only because she archived it: the rows of the removal are taken with it too, or the
     * delete would hold it while the removal holds the subtask.
     */
    @Test
    void aUserRemovedAndTheDeleteOfAnIssueTheyArchivedBothEnd() throws Exception {
        send(as(patch("/api/issues/ODT-2"), mario)
                .content("{\"assignee\":\"rosa\",\"version\":" + version("ODT-2") + "}"), 200);
        send(archive(), 200);
        TestInfrastructure.awaitListeners(jdbc);
        jdbc.update("UPDATE odt_issue.issue SET archived_by = 'rosa' WHERE archived_at IS NOT NULL");

        assertThat(atOnce(as(post("/api/admin/users/rosa/remove"), mario).content("{\"confirm\":\"rosa\"}"),
                deletion())).containsExactly(200, 204);

        assertThat(issues()).isZero();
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
