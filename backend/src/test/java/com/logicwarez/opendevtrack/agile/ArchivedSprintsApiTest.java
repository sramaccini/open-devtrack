/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.agile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.logicwarez.authz.session.SessionAuthentication;
import com.logicwarez.authz.session.SessionContext;
import com.logicwarez.opendevtrack.TestInfrastructure;
import com.logicwarez.opendevtrack.access.ArchivePermission;
import com.logicwarez.opendevtrack.access.PermissionSchemes;
import com.logicwarez.opendevtrack.agile.SprintEvents.SprintCompleted;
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
 * Archived issues and the sprints, the boards and the velocity (ADR-39, point 5; users in {@code project/users.sql}):
 * mario creates the project ODT with ODT-1 to ODT-4 and is its admin, who may archive; luisa is a developer. The
 * backlog, the order and the sprints of an issue are read from the tables of the plans.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql("/project/users.sql")
@RecordApplicationEvents
class ArchivedSprintsApiTest {

    private static final String ORIGIN = "http://localhost:8090";
    private static final List<String> MEMBER = List.of("odt.project.browse", "odt.user.browse");
    private static final List<String> CREATOR = List.of("odt.project.browse", "odt.user.browse", "odt.project.create");
    private static final String REPORTS = "/api/projects/ODT/reports/";

    @Autowired
    WebApplicationContext context;

    @Autowired
    @Qualifier("springSecurityFilterChain")
    Filter security;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    PlanRepository planRepository;

    @Autowired
    PermissionSchemes schemes;

    @Autowired
    ApplicationEvents published;

    MockMvc mvc;

    private static SessionAuthentication session(String username, String tenant, List<String> permissions) {
        Instant now = Instant.now();
        return new SessionAuthentication(new SessionContext(username, username, username + "@example.org", tenant,
                List.of(new SessionContext.Tenant(tenant, tenant)), List.of(), permissions, now, now.plus(10, ChronoUnit.HOURS)));
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, SessionAuthentication who) {
        return request.with(authentication(who)).with(csrf()).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON);
    }

    private final SessionAuthentication mario = session("mario", "ALPHA", CREATOR);
    private final SessionAuthentication luisa = session("luisa", "ALPHA", MEMBER);

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        TestInfrastructure.awaitListeners(jdbc);
        jdbc.execute("TRUNCATE odt_project.project, odt_access.project_member, odt_issue.issue, odt_agile.issue_plan, "
                + "odt_agile.sprint, odt_agile.sprint_issue, odt_agile.board, odt_agile.board_column, "
                + "odt_workflow.workflow, odt_search.issue_doc, odt_reporting.issue_state, "
                + "odt_reporting.daily_snapshot, odt_reporting.sprint_result, odt_reporting.daily_snapshot_level, "
                + "odt_reporting.sprint_result_level, odt_reporting.sprint_issue, odt_access.security_level CASCADE");
        ArchivePermission.give(schemes, jdbc, "ALPHA");
        call(mario, post("/api/projects"), "{\"key\":\"ODT\",\"name\":\"OpenDevTrack\"}", 201);
        call(mario, post("/api/projects/ODT/members"), "{\"username\":\"luisa\",\"role\":\"developer\"}", 200);
        for (String summary : List.of("One", "Two", "Three", "Four")) {
            issue("{\"summary\":\"" + summary + "\"}");
        }
    }

    @AfterEach
    void takeBack() {
        TestInfrastructure.awaitListeners(jdbc);
        ArchivePermission.take(schemes, jdbc);
    }

    private String call(SessionAuthentication who, MockHttpServletRequestBuilder request, String body, int expected)
            throws Exception {
        return mvc.perform(as(request, who).content(body)).andExpect(status().is(expected))
                .andReturn().getResponse().getContentAsString();
    }

    private Object read(SessionAuthentication who, String url, String path) throws Exception {
        return JsonPath.read(mvc.perform(as(get(url), who)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(), path);
    }

    private void issue(String body) throws Exception {
        call(mario, post("/api/projects/ODT/issues"), body, 201);
    }

    private int version(String key) throws Exception {
        return (int) read(mario, "/api/issues/" + key, "$.version");
    }

    private String withVersion(String key) throws Exception {
        return "{\"version\":" + version(key) + "}";
    }

    private void archive(String key) throws Exception {
        call(mario, post("/api/issues/" + key + "/archive"), withVersion(key), 200);
    }

    private void restore(String key) throws Exception {
        call(mario, post("/api/issues/" + key + "/restore"), withVersion(key), 200);
    }

    private void transition(String key, String transition) throws Exception {
        call(mario, post("/api/issues/" + key + "/transitions"),
                "{\"transition\":\"" + transition + "\",\"version\":" + version(key) + "}", 200);
    }

    private void done(String key) throws Exception {
        transition(key, "start");
        transition(key, "finish");
    }

    private void points(String key, int points) throws Exception {
        call(mario, put("/api/issues/" + key + "/plan"), "{\"points\":" + points + "}", 200);
    }

    private String planned() throws Exception {
        return JsonPath.read(call(luisa, post("/api/projects/ODT/sprints"), "{}", 201), "$.id");
    }

    private void into(String sprint, String... keys) throws Exception {
        for (String key : keys) {
            call(mario, post("/api/projects/ODT/backlog/cards/" + key + "/move"), "{\"column\":\"" + sprint + "\"}", 200);
        }
    }

    private void start(String sprint) throws Exception {
        call(mario, post("/api/sprints/" + sprint + "/start"), "{}", 200);
    }

    private String active(String... keys) throws Exception {
        String sprint = planned();
        into(sprint, keys);
        start(sprint);
        return sprint;
    }

    private String complete(SessionAuthentication who, String sprint, String moveTo) throws Exception {
        TestInfrastructure.awaitListeners(jdbc);
        String body = call(who, post("/api/sprints/" + sprint + "/complete"), "{\"moveTo\":\"" + moveTo + "\"}", 200);
        TestInfrastructure.awaitListeners(jdbc);
        return body;
    }

    /** What the completion told the other modules: the issues done and carried, then the points of each. */
    private List<Integer> told() {
        SprintCompleted event = published.stream(SprintCompleted.class).reduce((first, last) -> last).orElseThrow();
        return List.of(event.done(), event.carried(), event.donePoints(), event.carriedPoints());
    }

    private UUID id(String key) {
        return jdbc.queryForObject("SELECT i.id FROM odt_issue.issue i JOIN odt_project.project p ON p.id = i.project_id "
                + "WHERE p.project_key || '-' || i.number = ?", UUID.class, key);
    }

    /** The sprint of the plan of the issue; null in the backlog. */
    private String sprintOf(String key) {
        return jdbc.queryForObject("SELECT sprint_id::text FROM odt_agile.issue_plan WHERE issue_id = ?", String.class,
                id(key));
    }

    private Integer pointsOf(String key) {
        return jdbc.queryForObject("SELECT points FROM odt_agile.issue_plan WHERE issue_id = ?", Integer.class, id(key));
    }

    private String rankOf(String key) {
        return jdbc.queryForObject("SELECT rank FROM odt_agile.issue_plan WHERE issue_id = ?", String.class, id(key));
    }

    /** Every issue with a plan, in the order of the project, archived or not. */
    private List<String> order() {
        return jdbc.queryForList("SELECT p.project_key || '-' || i.number FROM odt_agile.issue_plan l "
                + "JOIN odt_issue.issue i ON i.id = l.issue_id JOIN odt_project.project p ON p.id = i.project_id "
                + "ORDER BY l.rank", String.class);
    }

    /** What the history of the sprint says of the issue: null while it is in the sprint. */
    private String outcome(String sprint, String key) {
        return jdbc.queryForObject("SELECT outcome FROM odt_agile.sprint_issue WHERE sprint_id = ?::uuid "
                + "AND issue_id = ?", String.class, sprint, id(key));
    }

    private Map<String, Object> result(String sprint) {
        return jdbc.queryForMap("SELECT committed_points, done_points, carried_points FROM odt_reporting.sprint_result "
                + "WHERE sprint_id = ?::uuid", sprint);
    }

    private String board(String body) throws Exception {
        return JsonPath.read(call(mario, post("/api/projects/ODT/boards"), body, 201), "$.id");
    }

    @SuppressWarnings("unchecked")
    private List<String> cards(String board) throws Exception {
        return (List<String>) read(luisa, "/api/boards/" + board + "/cards", "$[*].key");
    }

    @Test
    void anArchivedIssueLeavesTheActiveSprintUnlessItIsDone() throws Exception {
        points("ODT-1", 3);
        points("ODT-2", 5);
        points("ODT-3", 2);
        String sprint = active("ODT-1", "ODT-2", "ODT-3");
        done("ODT-2");
        transition("ODT-3", "start");
        String scrum = board("{\"name\":\"Sprint\",\"kind\":\"scrum\"}");
        String kanban = (String) read(luisa, "/api/projects/ODT/boards", "$[0].id");
        String filtered = board("{\"name\":\"Old\",\"kind\":\"kanban\",\"filter\":\"archived = true\"}");
        archive("ODT-1");
        archive("ODT-2");

        // The one not done has left the sprint; the done one stays, out of sight.
        assertThat(sprintOf("ODT-1")).isNull();
        assertThat(outcome(sprint, "ODT-1")).isEqualTo("removed");
        assertThat(sprintOf("ODT-2")).isEqualTo(sprint);
        assertThat(outcome(sprint, "ODT-2")).isNull();
        assertThat(cards(scrum)).containsExactly("ODT-3");
        assertThat(cards(kanban)).containsExactly("ODT-3", "ODT-4");
        assertThat(cards(filtered)).isEmpty();
        // It is still in the sprint, which counts it in its row too.
        assertThat(read(luisa, "/api/projects/ODT/sprints", "$[0].issues")).isEqualTo(2);
        assertThat(read(luisa, "/api/projects/ODT/sprints", "$[0].points")).isEqualTo(7);

        complete(luisa, sprint, "backlog");
        // done 1 (ODT-2), carried 1 (ODT-3), nothing for ODT-1.
        assertThat(told()).containsExactly(1, 1, 5, 2);
        assertThat(jdbc.queryForList("SELECT outcome FROM odt_agile.sprint_issue ORDER BY outcome", String.class))
                .containsExactly("carried", "done", "removed");
        assertThat(outcome(sprint, "ODT-2")).isEqualTo("done");
        assertThat(sprintOf("ODT-2")).isNull();
        assertThat(result(sprint)).containsEntry("done_points", 5).containsEntry("carried_points", 2);
        assertThat(read(luisa, REPORTS + "velocity", "$"))
                .isEqualTo(List.of(Map.of("sprint", "ODT Sprint 1", "committed", 10, "done", 5)));
    }

    @Test
    void anArchivedIssueLeavesAPlannedSprintDoneOrNot() throws Exception {
        String sprint = planned();
        into(sprint, "ODT-1", "ODT-2");
        done("ODT-1");
        archive("ODT-1");
        archive("ODT-2");
        assertThat(sprintOf("ODT-1")).isNull();
        assertThat(sprintOf("ODT-2")).isNull();
        assertThat(read(luisa, "/api/projects/ODT/sprints", "$[0].issues")).isEqualTo(0);
    }

    @Test
    void aStoryAndItsSubtaskEachFollowTheSameRule() throws Exception {
        issue("{\"summary\":\"Open\",\"type\":\"story\"}");
        issue("{\"summary\":\"Done under open\",\"type\":\"subtask\",\"parent\":\"ODT-5\"}");
        issue("{\"summary\":\"Done\",\"type\":\"story\"}");
        issue("{\"summary\":\"Open under done\",\"type\":\"subtask\",\"parent\":\"ODT-7\"}");
        String sprint = active("ODT-5", "ODT-6", "ODT-7", "ODT-8");
        done("ODT-6");
        done("ODT-7");
        archive("ODT-5");
        archive("ODT-7");
        assertThat(sprintOf("ODT-5")).isNull();
        assertThat(sprintOf("ODT-6")).isEqualTo(sprint);
        assertThat(sprintOf("ODT-7")).isEqualTo(sprint);
        assertThat(sprintOf("ODT-8")).isNull();
        complete(luisa, sprint, "backlog");
        assertThat(outcome(sprint, "ODT-5")).isEqualTo("removed");
        assertThat(outcome(sprint, "ODT-6")).isEqualTo("done");
        assertThat(outcome(sprint, "ODT-7")).isEqualTo("done");
        assertThat(outcome(sprint, "ODT-8")).isEqualTo("removed");
    }

    @Test
    void aRestoredIssueIsInTheBacklogAtItsPlaceWithItsPoints() throws Exception {
        points("ODT-2", 5);
        String sprint = active("ODT-2");
        String rank = rankOf("ODT-2");
        archive("ODT-2");
        // Others are moved meanwhile, also to the ends and into the gap before the archived one: no one takes its key.
        call(luisa, post("/api/projects/ODT/backlog/cards/ODT-4/move"), "{\"to\":\"top\"}", 200);
        call(luisa, post("/api/projects/ODT/backlog/cards/ODT-3/move"), "{\"to\":\"bottom\"}", 200);
        assertThat(order()).containsExactly("ODT-4", "ODT-1", "ODT-2", "ODT-3");
        restore("ODT-2");
        assertThat(order()).containsExactly("ODT-4", "ODT-1", "ODT-2", "ODT-3");
        assertThat(rankOf("ODT-2")).isEqualTo(rank);
        assertThat(pointsOf("ODT-2")).isEqualTo(5);
        assertThat(sprintOf("ODT-2")).isNull();
        assertThat(outcome(sprint, "ODT-2")).isEqualTo("removed");

        archive("ODT-2");
        call(luisa, post("/api/projects/ODT/backlog/cards/ODT-4/move"),
                "{\"column\":\"backlog\",\"beforeId\":\"ODT-1\"}", 200);
        assertThat(rankOf("ODT-4")).isNotEqualTo(rank);
        restore("ODT-2");
        assertThat(order()).containsExactly("ODT-1", "ODT-4", "ODT-2", "ODT-3");
    }

    @Test
    void aDoneIssueRestoredBeforeTheCompletionIsStillInTheSprint() throws Exception {
        String sprint = active("ODT-1", "ODT-2");
        done("ODT-1");
        String scrum = board("{\"name\":\"Sprint\",\"kind\":\"scrum\"}");
        archive("ODT-1");
        assertThat(cards(scrum)).containsExactly("ODT-2");
        restore("ODT-1");
        assertThat(sprintOf("ODT-1")).isEqualTo(sprint);
        assertThat(cards(scrum)).containsExactly("ODT-1", "ODT-2");
    }

    @Test
    void anIssueWithoutAPlanGetsNone() throws Exception {
        TestInfrastructure.awaitListeners(jdbc);
        jdbc.update("DELETE FROM odt_agile.issue_plan WHERE issue_id = ?", id("ODT-1"));
        String count = "SELECT count(*) FROM odt_agile.issue_plan WHERE issue_id = '" + id("ODT-1") + "'";
        archive("ODT-1");
        assertThat(jdbc.queryForObject(count, Integer.class)).isZero();
        restore("ODT-1");
        assertThat(jdbc.queryForObject(count, Integer.class)).isZero();
    }

    @Test
    void aCompletedSprintDoesNotChange() throws Exception {
        points("ODT-1", 3);
        points("ODT-2", 5);
        String sprint = active("ODT-1", "ODT-2");
        done("ODT-1");
        complete(luisa, sprint, "backlog");
        String history = "SELECT issue_id::text || ' ' || coalesce(points, 0) || ' ' || outcome || ' ' || removed_at "
                + "FROM odt_agile.sprint_issue ORDER BY issue_id";
        List<String> held = jdbc.queryForList(history, String.class);
        Map<String, Object> result = result(sprint);
        Object velocity = read(luisa, REPORTS + "velocity", "$");
        Object rows = read(luisa, "/api/projects/ODT/sprints", "$");
        archive("ODT-1");
        archive("ODT-2");
        TestInfrastructure.awaitListeners(jdbc);
        assertThat(jdbc.queryForList(history, String.class)).isEqualTo(held);
        assertThat(result(sprint)).isEqualTo(result);
        assertThat(read(luisa, REPORTS + "velocity", "$")).isEqualTo(velocity);
        assertThat(read(luisa, "/api/projects/ODT/sprints", "$")).isEqualTo(rows);
    }

    @Test
    void anArchivedIssueNoLongerDoneGoesToTheBacklogAndCountsNowhere() throws Exception {
        points("ODT-1", 3);
        points("ODT-2", 5);
        String sprint = active("ODT-1", "ODT-2");
        done("ODT-1");
        archive("ODT-1");
        String next = planned();
        // The status of ODT-1 is no longer of the category done; another one is.
        String statuses = "/api/projects/ODT/workflow/statuses";
        call(mario, post(statuses), "{\"code\":\"closed\",\"category\":\"done\"}", 201);
        call(mario, put(statuses + "/done"), "{\"category\":\"in_progress\",\"version\":"
                + read(mario, statuses, "$[0].version") + "}", 200);
        complete(luisa, sprint, next);
        assertThat(told()).containsExactly(0, 1, 0, 5);
        assertThat(sprintOf("ODT-1")).isNull();
        assertThat(outcome(sprint, "ODT-1")).isEqualTo("removed");
        assertThat(sprintOf("ODT-2")).isEqualTo(next);
        assertThat(outcome(sprint, "ODT-2")).isEqualTo("carried");
        assertThat(result(sprint)).containsEntry("done_points", 0).containsEntry("carried_points", 5);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_agile.sprint_issue WHERE outcome = 'done'",
                Integer.class)).isZero();
    }

    @Test
    void theCompletionCountsTheDoneIssuesThatWhoCompletesDoesNotSee() throws Exception {
        points("ODT-1", 5);
        points("ODT-2", 3);
        points("ODT-3", 2);
        call(mario, post("/api/projects/ODT/security-levels"), "{\"name\":\"Staff\",\"members\":\"role:admin\"}", 201);
        for (String key : List.of("ODT-1", "ODT-2")) {
            call(mario, patch("/api/issues/" + key),
                    "{\"securityLevel\":\"Staff\",\"version\":" + version(key) + "}", 200);
        }
        TestInfrastructure.awaitListeners(jdbc);
        String sprint = active("ODT-1", "ODT-2", "ODT-3");
        done("ODT-1");
        done("ODT-2");
        archive("ODT-2");
        String next = planned();
        call(luisa, get("/api/issues/ODT-1"), "", 404);
        String answer = complete(luisa, sprint, next);
        assertThat(told()).containsExactly(2, 1, 8, 2);

        assertThat(outcome(sprint, "ODT-1")).isEqualTo("done");
        assertThat(outcome(sprint, "ODT-2")).isEqualTo("done");
        assertThat(sprintOf("ODT-1")).isNull();
        assertThat(sprintOf("ODT-2")).isNull();
        assertThat(sprintOf("ODT-3")).isEqualTo(next);
        assertThat(JsonPath.<Map<String, Object>>read(answer, "$").keySet()).containsExactlyInAnyOrder("id", "name",
                "goal", "state", "startsOn", "endsOn", "startedAt", "completedAt", "issues", "points", "version", "_perm");
        assertThat(answer).doesNotContain("ODT-");
        assertThat(result(sprint)).containsEntry("done_points", 8).containsEntry("carried_points", 2);
        // Each reader has the velocity without the levels they are not in.
        assertThat(read(mario, REPORTS + "velocity", "$[0].done")).isEqualTo(8);
        assertThat(read(luisa, REPORTS + "velocity", "$[0].done")).isEqualTo(0);
        assertThat(read(luisa, REPORTS + "velocity", "$[0].committed")).isEqualTo(2);
    }

    @Test
    void theCompletionCountsTheDoneIssuesBeyondWhatABoardReads() throws Exception {
        TestInfrastructure.awaitListeners(jdbc);
        // 2,000 more issues before the one of the sprint: a board and the backlog read no further.
        jdbc.update("UPDATE odt_project.project SET issue_seq = issue_seq + 2000 WHERE project_key = 'ODT'");
        jdbc.update("""
                INSERT INTO odt_issue.issue (tenant_id, project_id, number, type, summary, status, priority, reporter,
                                             created_at, updated_at)
                SELECT p.tenant_id, p.id, g, 'TASK', 'Many ' || g, 'todo', 'MEDIUM', 'mario', now(), now()
                FROM odt_project.project p, generate_series(5, 2004) g WHERE p.project_key = 'ODT'""");
        issue("{\"summary\":\"Last\"}");
        points("ODT-2005", 3);
        String sprint = active("ODT-2005");
        done("ODT-2005");
        complete(luisa, sprint, "backlog");
        assertThat(told()).containsExactly(1, 0, 3, 0);
        assertThat(outcome(sprint, "ODT-2005")).isEqualTo("done");
        assertThat(result(sprint)).containsEntry("done_points", 3).containsEntry("carried_points", 0);
    }

    @Test
    void aStoryArchivedAndDeletedAtOnceLeavesNoPlan() throws Exception {
        for (boolean deleteFirst : List.of(true, false)) {
            issue("{\"summary\":\"Story\",\"type\":\"story\"}");
            String key = deleteFirst ? "ODT-5" : "ODT-6";
            if (deleteFirst) {
                active(key);
            } else {
                into((String) read(luisa, "/api/projects/ODT/sprints", "$[0].id"), key);
            }
            UUID issue = id(key);
            MockHttpServletRequestBuilder removal = delete("/api/issues/" + key);
            MockHttpServletRequestBuilder archival = post("/api/issues/" + key + "/archive");
            String version = withVersion(key);
            List<Integer> answers = deleteFirst ? atOnce(removal, "", archival, version)
                    : atOnce(archival, version, removal, "");
            assertThat(answers).containsExactly(deleteFirst ? new Integer[] {204, 404} : new Integer[] {200, 204});
            assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_agile.issue_plan WHERE issue_id = ?",
                    Integer.class, issue)).isZero();
        }
    }

    @Test
    void anArchiveAndTheCompletionOfTheSprintAtOnceLeaveTheIssueInNoOpenSprint() throws Exception {
        for (boolean completionFirst : List.of(true, false)) {
            String key = completionFirst ? "ODT-1" : "ODT-2";
            String sprint = active(key);
            String next = planned();
            MockHttpServletRequestBuilder completion = post("/api/sprints/" + sprint + "/complete");
            MockHttpServletRequestBuilder archival = post("/api/issues/" + key + "/archive");
            String move = "{\"moveTo\":\"" + next + "\"}";
            String version = withVersion(key);
            List<Integer> answers = completionFirst ? atOnce(completion, move, archival, version)
                    : atOnce(archival, version, completion, move);
            assertThat(answers).containsExactly(200, 200);
            assertThat(sprintOf(key)).isNull();
            assertThat(outcome(sprint, key)).isEqualTo(completionFirst ? "carried" : "removed");
            call(luisa, delete("/api/sprints/" + next), "", 204);
        }
    }

    /**
     * Sends two requests of mario made to overlap on purpose: the test holds the lock of the project, sends the first,
     * waits until it waits for it, sends the second, waits until it waits too (for the lock, or for a row that the
     * first holds), and releases. Their answers, in that order.
     */
    private List<Integer> atOnce(MockHttpServletRequestBuilder first, String firstBody,
                                 MockHttpServletRequestBuilder second, String secondBody) throws Exception {
        TestInfrastructure.awaitListeners(jdbc);
        UUID project = jdbc.queryForObject("SELECT id FROM odt_project.project WHERE project_key = 'ODT'", UUID.class);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> sent = transactions.execute(status -> {
                planRepository.lock(project);
                Future<Integer> one = send(pool, first, firstBody);
                awaitWaiting(1);
                Future<Integer> two = send(pool, second, secondBody);
                awaitWaiting(2);
                return List.of(one, two);
            });
            return List.of(sent.get(0).get(30, TimeUnit.SECONDS), sent.get(1).get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
            TestInfrastructure.awaitListeners(jdbc);
        }
    }

    private Future<Integer> send(ExecutorService pool, MockHttpServletRequestBuilder request, String body) {
        return pool.submit(() -> mvc.perform(as(request, mario).content(body)).andReturn().getResponse().getStatus());
    }

    /** Waits until {@code count} locks are waited for in the database; fails after 10 seconds. */
    private void awaitWaiting(int count) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        Integer waiting = 0;
        while (System.nanoTime() < end) {
            waiting = jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Integer.class);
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
        throw new AssertionError("Only " + waiting + " of " + count + " requests wait for a lock");
    }
}
