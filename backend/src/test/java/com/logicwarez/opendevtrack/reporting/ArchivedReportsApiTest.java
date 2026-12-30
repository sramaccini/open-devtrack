/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.reporting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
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
import com.logicwarez.opendevtrack.agile.PlanEvents.IssuePlanned;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueArchived;
import jakarta.servlet.Filter;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

/**
 * Archived issues and the reports (ADR-39, point 7; users in {@code project/users.sql}): what happened counts them, what
 * there is now does not. mario creates the project ODT and is its admin, who may archive; luisa is a developer. Every
 * report is read before an archive, after it and after the restore. Days in UTC.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql("/project/users.sql")
class ArchivedReportsApiTest {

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
    PermissionSchemes schemes;

    @Autowired
    ReportModel model;

    MockMvc mvc;

    private final SessionAuthentication mario = session("mario", "ALPHA", CREATOR);
    private final SessionAuthentication luisa = session("luisa", "ALPHA", MEMBER);
    private final LocalDate today = LocalDate.now(ZoneOffset.UTC);

    private static SessionAuthentication session(String username, String tenant, List<String> permissions) {
        Instant now = Instant.now();
        return new SessionAuthentication(new SessionContext(username, username, username + "@example.org", tenant,
                List.of(new SessionContext.Tenant(tenant, tenant)), List.of(), permissions, now, now.plus(10, ChronoUnit.HOURS)));
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, SessionAuthentication who) {
        return request.with(authentication(who)).with(csrf()).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON);
    }

    /** ODT-1 to ODT-5, the first three with story points, ODT-3 and ODT-4 due in three days. */
    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        TestInfrastructure.awaitListeners(jdbc);
        jdbc.execute("TRUNCATE odt_project.project, odt_access.project_member, odt_issue.issue, odt_agile.issue_plan, "
                + "odt_agile.sprint, odt_agile.sprint_issue, odt_agile.board, odt_agile.board_column, "
                + "odt_workflow.workflow, odt_search.issue_doc, odt_search.filter, odt_reporting.issue_state, "
                + "odt_reporting.daily_snapshot, odt_reporting.sprint_result, odt_reporting.daily_snapshot_level, "
                + "odt_reporting.sprint_result_level, odt_reporting.worklog_day, odt_reporting.sprint_issue, "
                + "odt_collaboration.worklog, odt_access.security_level CASCADE");
        ArchivePermission.give(schemes, jdbc, "ALPHA");
        for (String project : List.of("ODT", "WEB")) {
            call(mario, post("/api/projects"), "{\"key\":\"" + project + "\",\"name\":\"" + project + "\"}", 201);
        }
        call(mario, post("/api/projects/ODT/members"), "{\"username\":\"luisa\",\"role\":\"developer\"}", 200);
        String due = "\"dueOn\":\"" + today.plusDays(3) + "\"";
        issue("{\"summary\":\"Login fails\",\"type\":\"bug\",\"priority\":\"highest\",\"assignee\":\"luisa\"}");
        issue("{\"summary\":\"Checkout\",\"type\":\"story\",\"assignee\":\"luisa\"}");
        issue("{\"summary\":\"Banner\",\"type\":\"task\"," + due + "}");
        issue("{\"summary\":\"Footer\",\"type\":\"task\",\"assignee\":\"luisa\"," + due + "}");
        issue("{\"summary\":\"Header\",\"type\":\"task\"}");
        points("ODT-1", 5);
        points("ODT-2", 3);
        points("ODT-3", 2);
        TestInfrastructure.awaitListeners(jdbc);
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

    private void archive(String... keys) throws Exception {
        for (String key : keys) {
            call(mario, post("/api/issues/" + key + "/archive"), "{\"version\":" + version(key) + "}", 200);
        }
        TestInfrastructure.awaitListeners(jdbc);
    }

    private void restore(String... keys) throws Exception {
        for (String key : keys) {
            call(mario, post("/api/issues/" + key + "/restore"), "{\"version\":" + version(key) + "}", 200);
        }
        TestInfrastructure.awaitListeners(jdbc);
    }

    private void transition(String key, String transition) throws Exception {
        call(mario, post("/api/issues/" + key + "/transitions"),
                "{\"transition\":\"" + transition + "\",\"version\":" + version(key) + "}", 200);
        TestInfrastructure.awaitListeners(jdbc);
    }

    private void done(String key) throws Exception {
        transition(key, "start");
        transition(key, "finish");
    }

    private void points(String key, int points) throws Exception {
        call(mario, put("/api/issues/" + key + "/plan"), "{\"points\":" + points + "}", 200);
    }

    private void logWork(String key, String spent) throws Exception {
        call(mario, post("/api/issues/" + key + "/worklogs"), "{\"timeSpent\":\"" + spent + "\"}", 201);
        TestInfrastructure.awaitListeners(jdbc);
    }

    private void level(String... keys) throws Exception {
        call(mario, post("/api/projects/ODT/security-levels"), "{\"name\":\"Staff\",\"members\":\"role:admin\"}", 201);
        for (String key : keys) {
            call(mario, patch("/api/issues/" + key), "{\"securityLevel\":\"Staff\",\"version\":" + version(key) + "}", 200);
        }
        TestInfrastructure.awaitListeners(jdbc);
    }

    /** A sprint with these issues, started two days ago. */
    private String active(String... keys) throws Exception {
        String sprint = JsonPath.read(call(mario, post("/api/projects/ODT/sprints"), "{}", 201), "$.id");
        for (String key : keys) {
            call(mario, post("/api/projects/ODT/backlog/cards/" + key + "/move"), "{\"column\":\"" + sprint + "\"}", 200);
        }
        call(mario, post("/api/sprints/" + sprint + "/start"),
                "{\"startsOn\":\"" + today.minusDays(2) + "\",\"endsOn\":\"" + today.plusDays(7) + "\"}", 200);
        TestInfrastructure.awaitListeners(jdbc);
        return sprint;
    }

    private void complete(String sprint) throws Exception {
        call(mario, post("/api/sprints/" + sprint + "/complete"), "{\"moveTo\":\"backlog\"}", 200);
        TestInfrastructure.awaitListeners(jdbc);
    }

    private UUID id(String key) {
        return jdbc.queryForObject("SELECT i.id FROM odt_issue.issue i JOIN odt_project.project p ON p.id = i.project_id "
                + "WHERE p.tenant_id = 'ALPHA' AND p.project_key || '-' || i.number = ?", UUID.class, key);
    }

    private UUID project() {
        return jdbc.queryForObject("SELECT id FROM odt_project.project WHERE tenant_id = 'ALPHA' AND project_key = 'ODT'",
                UUID.class);
    }

    /** The day of the start of the work, in the read model: the archive and the restore keep it. */
    private void started(String key, int daysAgo) {
        jdbc.update("UPDATE odt_reporting.issue_state SET started_on = ? WHERE issue_id = ?",
                java.sql.Date.valueOf(today.minusDays(daysAgo)), id(key));
    }

    /**
     * A completed sprint with ODT-1 done and ODT-2 carried, ODT-5 done outside of it, time logged on three issues and a
     * row of the flow of yesterday.
     */
    private String history() throws Exception {
        String sprint = active("ODT-1", "ODT-2");
        logWork("ODT-1", "1h");
        logWork("ODT-2", "2h");
        logWork("ODT-4", "30m");
        done("ODT-1");
        transition("ODT-2", "start");
        done("ODT-5");
        complete(sprint);
        started("ODT-1", 4);
        started("ODT-5", 2);
        jdbc.update("INSERT INTO odt_reporting.daily_snapshot (project_id, sprint_id, day, todo, in_progress, done, "
                        + "remaining_points) VALUES (?, NULL, ?, 7, 6, 5, 4)",
                project(), java.sql.Date.valueOf(today.minusDays(1)));
        return sprint;
    }

    /** Every report of the project, by its address. */
    private Map<String, Object> reports(SessionAuthentication who, String sprint) throws Exception {
        Map<String, Object> all = new LinkedHashMap<>();
        for (String path : List.of("summary", "sprints", "burndown", "burndown?sprint=" + sprint, "velocity", "flow",
                "created-resolved", "time-tracking", "time-tracking?sprint=" + sprint, "logged-time", "overview",
                "overview?assignee=luisa", "overview?assignee=", "breakdown?by=status", "breakdown?by=priority",
                "breakdown?by=type", "breakdown?by=assignee")) {
            all.put(path, read(who, REPORTS + path, "$"));
        }
        return all;
    }

    private Map<String, Object> summary(int open, int inProgress) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("open", open);
        summary.put("inProgress", inProgress);
        summary.put("resolved", 2);
        summary.put("cycleTime", 3.0);
        summary.put("sprint", null);
        return summary;
    }

    private static Map<String, Object> overview(int completed, int updated, int created, int dueSoon, int total) {
        return Map.of("completed", completed, "updated", updated, "created", created, "dueSoon", dueSoon,
                "total", total);
    }

    private Map<String, Object> day(int daysAgo, int todo, int inProgress, int done) {
        return Map.of("day", today.minusDays(daysAgo).toString(), "todo", todo, "inProgress", inProgress, "done", done);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> column(Map<String, Object> all, String path, String field) {
        return ((List<Map<String, Object>>) all.get(path)).stream().map(row -> row.get(field)).toList();
    }

    @SuppressWarnings("unchecked")
    private static Object row(Map<String, Object> all, String path, int index) {
        return ((List<Object>) all.get(path)).get(index);
    }

    @Test
    void theNumbersOfThePastStayAndThoseOfTodayLeaveArchivedIssuesOut() throws Exception {
        String sprint = history();
        Map<String, Object> before = reports(mario, sprint);
        assertThat(before.get("summary")).isEqualTo(summary(3, 1));
        assertThat(before.get("overview")).isEqualTo(overview(2, 5, 5, 2, 5));
        assertThat(row(before, "flow", 28)).isEqualTo(day(1, 7, 6, 5));
        assertThat(row(before, "flow", 29)).isEqualTo(day(0, 2, 1, 2));
        assertThat(before.get("velocity")).isEqualTo(List.of(Map.of("sprint", "ODT Sprint 1", "committed", 8, "done", 5)));
        assertThat(row(before, "created-resolved", 29))
                .isEqualTo(Map.of("day", today.toString(), "created", 5, "resolved", 2));
        assertThat(column(before, "time-tracking", "key")).containsExactlyInAnyOrder("ODT-1", "ODT-2");
        assertThat(column(before, "logged-time", "minutes")).containsExactly(210);

        archive("ODT-1", "ODT-2", "ODT-3");
        Map<String, Object> after = reports(mario, sprint);
        // What happened: the same, row by row.
        for (String path : List.of("sprints", "burndown", "burndown?sprint=" + sprint, "velocity", "created-resolved",
                "time-tracking", "time-tracking?sprint=" + sprint, "logged-time")) {
            assertThat(after.get(path)).as(path).isEqualTo(before.get(path));
        }
        // What there is now: ODT-4, to do, and ODT-5, done. Resolved and cycle time are of what happened.
        assertThat(after.get("summary")).isEqualTo(summary(1, 0));
        assertThat(after.get("overview")).isEqualTo(overview(1, 2, 2, 1, 2));
        assertThat(after.get("overview?assignee=luisa")).isEqualTo(overview(0, 1, 1, 1, 1));
        assertThat(after.get("overview?assignee=")).isEqualTo(overview(1, 1, 1, 0, 1));
        assertThat(column(after, "breakdown?by=status", "value")).containsExactly("todo", "done");
        assertThat(column(after, "breakdown?by=status", "count")).containsExactly(1, 1);
        assertThat(column(after, "breakdown?by=priority", "count")).containsExactly(0, 0, 2, 0, 0);
        assertThat(column(after, "breakdown?by=type", "value")).containsExactly("task");
        assertThat(column(after, "breakdown?by=type", "count")).containsExactly(2);
        assertThat(column(after, "breakdown?by=assignee", "value")).containsExactly("luisa", "");
        assertThat(column(after, "breakdown?by=assignee", "count")).containsExactly(1, 1);
        // The flow: the days before keep them, today does not.
        assertThat(row(after, "flow", 28)).isEqualTo(row(before, "flow", 28));
        assertThat(row(after, "flow", 29)).isEqualTo(day(0, 1, 0, 1));

        restore("ODT-1", "ODT-2", "ODT-3");
        assertThat(reports(mario, sprint)).isEqualTo(before);
    }

    @Test
    void aMemberOutsideTheLevelOfTheArchivedIssuesSeesNoChange() throws Exception {
        level("ODT-2", "ODT-3");
        String sprint = history();
        Map<String, Object> hers = reports(luisa, sprint);
        assertThat(row(hers, "flow", 29)).isEqualTo(day(0, 1, 0, 2));
        assertThat(read(mario, REPORTS + "summary", "$.open")).isEqualTo(3);

        archive("ODT-2", "ODT-3");
        // The totals and the parts of the level lose them together: taken away twice, hers would go down.
        assertThat(reports(luisa, sprint)).isEqualTo(hers);
        assertThat(read(mario, REPORTS + "summary", "$.open")).isEqualTo(1);
        assertThat(read(mario, REPORTS + "flow", "$[29]")).isEqualTo(day(0, 1, 0, 2));

        restore("ODT-2", "ODT-3");
        assertThat(reports(luisa, sprint)).isEqualTo(hers);
        assertThat(read(mario, REPORTS + "summary", "$.open")).isEqualTo(3);
    }

    /** The row of today of the active sprint: to do, in progress, done, remaining points. */
    private List<Object> ofSprint(String sprint) {
        return jdbc.queryForObject("SELECT todo, in_progress, done, remaining_points FROM odt_reporting.daily_snapshot "
                        + "WHERE sprint_id = ?::uuid AND day = ?",
                (r, n) -> List.of(r.getInt(1), r.getInt(2), r.getInt(3), r.getInt(4)), sprint,
                java.sql.Date.valueOf(today));
    }

    @Test
    void theSprintCountsItsDoneIssuesAndKeepsTheTimeOfThoseThatLeftIt() throws Exception {
        points("ODT-4", 4);
        String sprint = active("ODT-2", "ODT-3", "ODT-4", "ODT-5");
        logWork("ODT-2", "2h");
        logWork("ODT-3", "1h");
        logWork("ODT-5", "1h");
        done("ODT-3");
        Object logged = read(mario, REPORTS + "logged-time", "$");
        assertThat(read(mario, REPORTS + "burndown", "$[2].remaining")).isEqualTo(7);
        assertThat(ofSprint(sprint)).containsExactly(3, 0, 1, 7);

        // ODT-2, open, leaves the sprint and its time does not; ODT-3, done, stays. ODT-5 is back before the completion:
        // out of the sprint, as one taken out by hand.
        archive("ODT-3", "ODT-2", "ODT-5");
        restore("ODT-5");
        assertThat(read(mario, REPORTS + "burndown", "$[2].remaining")).isEqualTo(4);
        assertThat(ofSprint(sprint)).containsExactly(1, 0, 1, 4);
        assertThat(read(mario, REPORTS + "time-tracking", "$[*].key"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .containsExactlyInAnyOrder("ODT-2", "ODT-3", "ODT-4");
        assertThat(read(mario, REPORTS + "logged-time", "$")).isEqualTo(logged);
        Object tracked = read(mario, REPORTS + "time-tracking", "$");

        complete(sprint);
        assertThat(read(mario, REPORTS + "velocity", "$"))
                .isEqualTo(List.of(Map.of("sprint", "ODT Sprint 1", "committed", 9, "done", 2)));
        assertThat(read(mario, REPORTS + "time-tracking?sprint=" + sprint, "$")).isEqualTo(tracked);
        assertThat(read(mario, REPORTS + "logged-time", "$")).isEqualTo(logged);
        assertThat(read(mario, REPORTS + "burndown?sprint=" + sprint, "$[2].remaining")).isEqualTo(4);
        Object burndown = read(mario, REPORTS + "burndown?sprint=" + sprint, "$");

        restore("ODT-2", "ODT-3");
        assertThat(read(mario, REPORTS + "time-tracking?sprint=" + sprint, "$")).isEqualTo(tracked);
        assertThat(read(mario, REPORTS + "burndown?sprint=" + sprint, "$")).isEqualTo(burndown);
        assertThat(read(mario, REPORTS + "velocity", "$[0].done")).isEqualTo(2);
    }

    /** What the listeners of an archive write: the issues of the sprints, the rows of the issues, the rows of today. */
    private List<Object> written() {
        return List.of(
                jdbc.queryForList("SELECT * FROM odt_reporting.sprint_issue ORDER BY sprint_id, issue_id"),
                jdbc.queryForList("SELECT issue_id, archived, sprint_id, points, category FROM odt_reporting.issue_state "
                        + "ORDER BY issue_id"),
                jdbc.queryForList("SELECT * FROM odt_reporting.daily_snapshot ORDER BY sprint_id NULLS FIRST, day"));
    }

    @Test
    void theListenersOfAnArchiveWriteTheSameRowsInAnyOrder() throws Exception {
        String sprint = active("ODT-2", "ODT-4");
        UUID issue = id("ODT-2");
        archive("ODT-2");
        List<Object> expected = written();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_reporting.sprint_issue WHERE issue_id = ?",
                Integer.class, issue)).isEqualTo(1);

        ReportModel listeners = AopTestUtils.getUltimateTargetObject(model);
        Runnable archived = () -> transactions.executeWithoutResult(t -> listeners.on(
                new IssueArchived(issue, project(), "ODT-2", "mario", Instant.now(), null)));
        Runnable planned = () -> transactions.executeWithoutResult(t -> listeners.on(new IssuePlanned(issue, project())));
        for (List<Runnable> order : List.of(List.of(archived, planned), List.of(planned, archived))) {
            // As before the listeners of the archive: the row of the issue still in the sprint.
            jdbc.update("UPDATE odt_reporting.issue_state SET archived = false, sprint_id = ?::uuid WHERE issue_id = ?",
                    sprint, issue);
            order.forEach(Runnable::run);
            assertThat(written()).isEqualTo(expected);
        }

        // The completion handled before them: the read model does not know yet that the issue is archived.
        jdbc.update("UPDATE odt_reporting.issue_state SET archived = false WHERE issue_id = ?", issue);
        complete(sprint);
        assertThat(jdbc.queryForList("SELECT issue_id FROM odt_reporting.sprint_issue", UUID.class))
                .containsExactlyInAnyOrder(issue, id("ODT-4"));
    }

    @Test
    void anArchivedIssueNoLongerDoneAtTheCompletionKeepsItsTimeAndGivesNoPoints() throws Exception {
        String sprint = active("ODT-3", "ODT-4");
        logWork("ODT-3", "1h");
        done("ODT-3");
        archive("ODT-3");
        // As a change of the settings that reaches an archived issue: its status is not one of done any more.
        jdbc.update("UPDATE odt_issue.issue SET status = 'todo' WHERE id = ?", id("ODT-3"));
        complete(sprint);
        assertThat(read(mario, REPORTS + "velocity", "$"))
                .isEqualTo(List.of(Map.of("sprint", "ODT Sprint 1", "committed", 2, "done", 0)));
        assertThat(read(mario, REPORTS + "time-tracking?sprint=" + sprint, "$[?(@.key == 'ODT-3')].timeSpent"))
                .isEqualTo(List.of(60));
    }

    @Test
    void anArchivedSubtaskMovedToAnotherProjectLeavesTheSprintAtItsCompletion() throws Exception {
        issue("{\"type\":\"subtask\",\"summary\":\"Form\",\"parent\":\"ODT-2\"}");
        String sprint = active("ODT-2", "ODT-4", "ODT-6");
        done("ODT-6");
        archive("ODT-6");
        call(mario, post("/api/issues/ODT-2/move"), "{\"project\":\"WEB\",\"version\":" + version("ODT-2") + "}", 200);
        TestInfrastructure.awaitListeners(jdbc);
        complete(sprint);
        // Neither the parent nor the subtask that went with it: their keys are of WEB now.
        assertThat(read(mario, REPORTS + "time-tracking?sprint=" + sprint, "$[*].key")).isEqualTo(List.of("ODT-4"));
    }

    @Test
    void aProjectWithEveryIssueArchivedHasZerosNowAndThePersonalDashboardToo() throws Exception {
        String sprint = history();
        Map<String, Object> before = reports(mario, sprint);
        Object mine = read(mario, "/api/me/summary", "$");
        Object hers = read(luisa, "/api/me/summary", "$");
        assertThat(read(mario, "/api/me/summary", "$.reported")).isEqualTo(3);
        assertThat(read(mario, "/api/me/summary", "$.resolved")).isEqualTo(2);
        assertThat(read(luisa, "/api/me/summary", "$.assigned")).isEqualTo(2);

        archive("ODT-1", "ODT-2", "ODT-3", "ODT-4", "ODT-5");
        Map<String, Object> after = reports(mario, sprint);
        assertThat(after.get("summary")).isEqualTo(summary(0, 0));
        for (String path : List.of("overview", "overview?assignee=luisa", "overview?assignee=")) {
            assertThat(after.get(path)).as(path).isEqualTo(overview(0, 0, 0, 0, 0));
        }
        for (String by : List.of("status", "type", "assignee")) {
            assertThat(after.get("breakdown?by=" + by)).as(by).isEqualTo(List.of());
        }
        // Every priority is listed, as in a project without issues.
        assertThat(column(after, "breakdown?by=priority", "count")).containsExactly(0, 0, 0, 0, 0);
        assertThat(row(after, "flow", 29)).isEqualTo(day(0, 0, 0, 0));
        assertThat(after.get("velocity")).isEqualTo(before.get("velocity"));
        assertThat(after.get("logged-time")).isEqualTo(before.get("logged-time"));
        assertThat(read(mario, "/api/me/summary", "$.reported")).isEqualTo(0);
        assertThat(read(mario, "/api/me/summary", "$.resolved")).isEqualTo(0);
        assertThat(read(luisa, "/api/me/summary", "$.assigned")).isEqualTo(0);

        restore("ODT-1", "ODT-2", "ODT-3", "ODT-4", "ODT-5");
        assertThat(reports(mario, sprint)).isEqualTo(before);
        assertThat(read(mario, "/api/me/summary", "$")).isEqualTo(mine);
        assertThat(read(luisa, "/api/me/summary", "$")).isEqualTo(hers);
    }
}
