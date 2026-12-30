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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.logicwarez.authz.session.SessionAuthentication;
import com.logicwarez.authz.session.SessionContext;
import com.logicwarez.opendevtrack.TestInfrastructure;
import jakarta.persistence.EntityManagerFactory;
import jakarta.servlet.Filter;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * The read model of the reports and the reports themselves (ADR-17), through a sequence of events: issues created and
 * planned, a sprint started, an issue moved to done, the sprint completed, the issue reopened. Users of
 * {@code project/users.sql}: mario admin of ODT and WEB, luisa developer of ODT only, ugo of another tenant. Days in UTC.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql("/project/users.sql")
class ReportingApiTest {

    private static final String ORIGIN = "http://localhost:8090";
    private static final List<String> MEMBER = List.of("odt.project.browse", "odt.user.browse");
    private static final List<String> CREATOR = List.of("odt.project.browse", "odt.user.browse", "odt.project.create");

    @Autowired
    WebApplicationContext context;

    @Autowired
    @Qualifier("springSecurityFilterChain")
    Filter security;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    EntityManagerFactory entities;

    @Autowired
    ReportModel model;

    /** The zone of the days of the reports, not that of the database: its current_date differs near midnight. */
    @Value("${odt.reporting.zone:UTC}")
    String zone;

    MockMvc mvc;

    private final SessionAuthentication mario = session("mario", "ALPHA", CREATOR);
    private final SessionAuthentication luisa = session("luisa", "ALPHA", MEMBER);
    private final SessionAuthentication ugo = session("ugo", "BETA", CREATOR);
    private final LocalDate today = LocalDate.now(ZoneOffset.UTC);

    private static SessionAuthentication session(String username, String tenant, List<String> permissions) {
        Instant now = Instant.now();
        return new SessionAuthentication(new SessionContext(username, username, username + "@example.org", tenant,
                List.of(new SessionContext.Tenant(tenant, tenant)), List.of(), permissions, now, now.plus(10, ChronoUnit.HOURS)));
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, SessionAuthentication who) {
        return request.with(authentication(who)).with(csrf()).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON);
    }

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        TestInfrastructure.awaitListeners(jdbc);
        jdbc.execute("TRUNCATE odt_project.project, odt_access.project_member, odt_issue.issue, odt_agile.issue_plan, "
                + "odt_agile.sprint, odt_agile.sprint_issue, odt_agile.board, odt_agile.board_column, "
                + "odt_search.issue_doc, odt_search.filter, odt_reporting.issue_state, odt_reporting.daily_snapshot, "
                + "odt_reporting.sprint_result, odt_reporting.daily_snapshot_level, odt_reporting.sprint_result_level, "
                + "odt_reporting.worklog_day, odt_reporting.sprint_issue, odt_collaboration.worklog, "
                + "odt_access.security_level CASCADE");
        for (String project : List.of("ODT", "WEB")) {
            mvc.perform(as(post("/api/projects"), mario).content("{\"key\":\"" + project + "\",\"name\":\"" + project + "\"}"))
                    .andExpect(status().isCreated());
        }
        mvc.perform(as(post("/api/projects"), ugo).content("{\"key\":\"ODT\",\"name\":\"Other\"}"))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/projects/ODT/members"), mario).content("{\"username\":\"luisa\",\"role\":\"developer\"}"))
                .andExpect(status().isOk());
        issue("{\"summary\":\"Login fails\",\"type\":\"bug\",\"priority\":\"highest\",\"assignee\":\"luisa\"}");
        issue("{\"summary\":\"Checkout\",\"type\":\"story\"}");
        issue("{\"summary\":\"Banner\",\"type\":\"task\"}");
        points("ODT-1", 5);
        points("ODT-2", 3);
        points("ODT-3", 2);
        await(() -> count("SELECT count(*) FROM odt_reporting.issue_state WHERE points IS NOT NULL") == 3);
    }

    private void issue(String body) throws Exception {
        mvc.perform(as(post("/api/projects/ODT/issues"), mario).content(body)).andExpect(status().isCreated());
    }

    private void points(String key, int points) throws Exception {
        mvc.perform(as(put("/api/issues/" + key + "/plan"), mario).content("{\"points\":" + points + "}"))
                .andExpect(status().isOk());
    }

    private void transition(String key, String transition) throws Exception {
        String body = mvc.perform(as(get("/api/issues/" + key), mario)).andReturn().getResponse().getContentAsString();
        long version = ((Number) JsonPath.read(body, "$.version")).longValue();
        mvc.perform(as(post("/api/issues/" + key + "/transitions"), mario)
                        .content("{\"transition\":\"" + transition + "\",\"version\":" + version + "}"))
                .andExpect(status().isOk());
    }

    private void moveTo(String key, String column) throws Exception {
        mvc.perform(as(post("/api/projects/ODT/backlog/cards/" + key + "/move"), mario)
                .content("{\"column\":\"" + column + "\",\"beforeId\":null,\"afterId\":null}")).andExpect(status().isOk());
    }

    private int count(String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }

    private String state(String key, String column) {
        return jdbc.queryForObject("SELECT s." + column + "::text FROM odt_reporting.issue_state s "
                + "JOIN odt_issue.issue i ON i.id = s.issue_id JOIN odt_project.project p ON p.id = i.project_id "
                + "WHERE p.tenant_id = 'ALPHA' AND p.project_key || '-' || i.number = ?", String.class, key);
    }

    private Object read(SessionAuthentication who, String url, String path) throws Exception {
        String body = mvc.perform(as(get(url), who)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, path);
    }

    /** The read model is written after the commit, on another thread: wait until it shows what is expected. */
    private static void await(BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 100 && !done.getAsBoolean(); i++) {
            Thread.sleep(50);
        }
        assertThat(done.getAsBoolean()).isTrue();
    }

    @Test
    void theReportsFollowTheIssuesAndTheSprint() throws Exception {
        String reports = "/api/projects/ODT/reports/";
        String sprint = JsonPath.read(mvc.perform(as(post("/api/projects/ODT/sprints"), mario).content("{}"))
                .andReturn().getResponse().getContentAsString(), "$.id");
        moveTo("ODT-1", sprint);
        moveTo("ODT-2", sprint);
        mvc.perform(as(post("/api/sprints/" + sprint + "/start"), mario)
                        .content("{\"startsOn\":\"" + today.minusDays(2) + "\",\"endsOn\":\"" + today.plusDays(7) + "\"}"))
                .andExpect(status().isOk());
        await(() -> count("SELECT count(*) FROM odt_reporting.sprint_result WHERE committed_points = 8") == 1);

        // ODT-1 is started and finished today: in progress, then done, with its days.
        transition("ODT-1", "start");
        transition("ODT-1", "finish");
        await(() -> today.toString().equals(state("ODT-1", "resolved_on")));
        assertThat(state("ODT-1", "started_on")).isEqualTo(today.toString());
        assertThat(state("ODT-1", "category")).isEqualTo("done");

        mvc.perform(as(get(reports + "summary"), luisa))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.open").value(2))
                .andExpect(jsonPath("$.inProgress").value(0))
                .andExpect(jsonPath("$.resolved").value(1))
                .andExpect(jsonPath("$.cycleTime").value(0.0))
                .andExpect(jsonPath("$.sprint").value("ODT Sprint 1"));
        // Burndown: from the 8 points committed two days ago to the 3 left today; the ideal line to zero at the end.
        List<Map<String, Object>> burndown = JsonPath.read(mvc.perform(as(get(reports + "burndown"), luisa))
                .andReturn().getResponse().getContentAsString(), "$");
        assertThat(burndown).hasSize(10);
        assertThat(burndown.get(0)).containsEntry("remaining", 8).containsEntry("ideal", 8.0);
        assertThat(burndown.get(2)).containsEntry("day", today.toString()).containsEntry("remaining", 3);
        assertThat(burndown.get(3)).containsEntry("remaining", null);
        assertThat(burndown.get(9)).containsEntry("ideal", 0.0);
        // Cumulative flow and created vs resolved: 30 days, today last.
        assertThat((List<?>) read(luisa, reports + "flow", "$")).hasSize(30);
        assertThat(read(luisa, reports + "flow", "$[29]"))
                .isEqualTo(Map.of("day", today.toString(), "todo", 2, "inProgress", 0, "done", 1));
        assertThat(read(luisa, reports + "created-resolved", "$[29]"))
                .isEqualTo(Map.of("day", today.toString(), "created", 3, "resolved", 1));

        // Complete: velocity has the sprint; its burndown ends with the points carried.
        mvc.perform(as(post("/api/sprints/" + sprint + "/complete"), mario).content("{\"moveTo\":\"backlog\"}"))
                .andExpect(status().isOk());
        await(() -> count("SELECT count(*) FROM odt_reporting.sprint_result WHERE completed_at IS NOT NULL") == 1);
        assertThat(read(luisa, reports + "velocity", "$"))
                .isEqualTo(List.of(Map.of("sprint", "ODT Sprint 1", "committed", 8, "done", 5)));
        assertThat(read(luisa, reports + "burndown?sprint=" + sprint, "$[2].remaining")).isEqualTo(3);
        assertThat(read(luisa, reports + "sprints", "$[0].state")).isEqualTo("completed");
        // The choice of the burndown: the sprints whose name has the words typed.
        assertThat(read(luisa, reports + "sprints?q=sprint 1", "$[*].id")).isEqualTo(List.of(sprint));
        assertThat(read(luisa, reports + "sprints?q=nothing", "$")).isEqualTo(List.of());
        // The issues not done left the sprint, in the read model too.
        await(() -> count("SELECT count(*) FROM odt_reporting.issue_state WHERE sprint_id IS NOT NULL") == 0);

        // Reopened: no longer resolved, still started.
        transition("ODT-1", "reopen");
        await(() -> state("ODT-1", "resolved_on") == null);
        assertThat(state("ODT-1", "started_on")).isEqualTo(today.toString());
        assertThat(read(luisa, reports + "summary", "$.open")).isEqualTo(3);
    }

    @Test
    void theSummaryCountsAndListsWhatTheUserSees() throws Exception {
        String reports = "/api/projects/ODT/reports/";
        mvc.perform(as(post("/api/projects/ODT/security-levels"), mario)
                .content("{\"name\":\"Staff\",\"members\":\"role:admin\"}")).andExpect(status().isCreated());
        String body = mvc.perform(as(get("/api/issues/ODT-2"), mario)).andReturn().getResponse().getContentAsString();
        mvc.perform(as(patch("/api/issues/ODT-2"), mario).content("{\"securityLevel\":\"Staff\",\"dueOn\":\""
                        + today.plusDays(3) + "\",\"version\":" + JsonPath.read(body, "$.version") + "}"))
                .andExpect(status().isOk());
        mvc.perform(as(post("/api/issues/ODT-1/comments"), luisa).content("{\"body\":\"Seen with Chrome\"}"))
                .andExpect(status().isCreated());
        await(() -> count("SELECT count(*) FROM odt_reporting.issue_state WHERE due_on IS NOT NULL") == 1);
        TestInfrastructure.awaitListeners(jdbc);

        assertThat(read(mario, reports + "overview", "$")).isEqualTo(
                Map.of("completed", 0, "updated", 3, "created", 3, "dueSoon", 1, "total", 3));
        // ODT-2 is of the level Staff: luisa, a developer, does not see it.
        assertThat(read(luisa, reports + "overview", "$.total")).isEqualTo(2);
        assertThat(read(luisa, reports + "overview", "$.dueSoon")).isEqualTo(0);
        assertThat(read(mario, reports + "overview?assignee=luisa", "$.total")).isEqualTo(1);
        assertThat(read(mario, reports + "overview?assignee=", "$.total")).isEqualTo(2);
        // Every priority from the highest, the empty ones too; the shares in percent.
        assertThat(read(mario, reports + "breakdown?by=priority", "$[*].value"))
                .isEqualTo(List.of("highest", "high", "medium", "low", "lowest"));
        assertThat(read(mario, reports + "breakdown?by=priority", "$[0]"))
                .isEqualTo(Map.of("value", "highest", "count", 1, "percent", 33));
        assertThat(read(luisa, reports + "breakdown?by=type", "$[*].value")).isEqualTo(List.of("bug", "task"));
        assertThat(read(luisa, reports + "breakdown?by=type", "$[0].percent")).isEqualTo(50);
        assertThat(read(mario, reports + "breakdown?by=assignee", "$[0].count")).isEqualTo(2);
        assertThat(read(mario, reports + "breakdown?by=assignee", "$[0].percent")).isEqualTo(67);
        assertThat(read(mario, reports + "breakdown?by=assignee", "$[0].value")).isEqualTo("");
        assertThat(read(mario, reports + "breakdown?by=status", "$[0].count")).isEqualTo(3);
        // The status rows carry the category of their status, for the colour of the slice (the priority row above has none).
        assertThat(read(mario, reports + "breakdown?by=status", "$[0].category")).isEqualTo("todo");
        mvc.perform(as(get(reports + "breakdown?by=reporter"), mario)).andExpect(status().isBadRequest());

        // The activity: newest first, the comment of luisa, then the change of ODT-2 and the creations.
        String activity = "/api/projects/ODT/activity";
        assertThat(read(mario, activity, "$[0].kind")).isEqualTo("commented");
        assertThat(read(mario, activity, "$[0].key")).isEqualTo("ODT-1");
        assertThat(read(mario, activity, "$[0].author")).isEqualTo("luisa");
        // What the rows that are not changes say, for the feed, in the language of the request.
        assertThat(read(mario, activity, "$[0].text")).isEqualTo("commented");
        assertThat(read(mario, activity, "$[?(@.kind == 'created')].text")).isEqualTo(List.of("created the issue",
                "created the issue", "created the issue"));
        mvc.perform(as(get(activity), mario).header("Accept-Language", "it"))
                .andExpect(jsonPath("$[0].text").value("ha commentato"));
        assertThat(read(mario, activity, "$[?(@.kind == 'created')].key")).isEqualTo(List.of("ODT-3", "ODT-2", "ODT-1"));
        assertThat(read(mario, activity, "$[?(@.key == 'ODT-2' && @.kind == 'change')].field"))
                .isEqualTo(List.of("due", "securityLevel"));
        assertThat(read(luisa, activity, "$[?(@.key == 'ODT-2')]")).isEqualTo(List.of());
        mvc.perform(as(get(activity), ugo)).andExpect(status().isOk());
        mvc.perform(as(get(activity + "?days=0"), mario)).andExpect(status().isBadRequest());
        mvc.perform(as(get("/api/projects/NOPE/activity"), mario)).andExpect(status().isNotFound());
    }

    @Test
    void theSummaryReadsTheNamesOfTheStatuses() throws Exception {
        String statuses = "/api/projects/ODT/workflow/statuses";
        mvc.perform(as(post(statuses), mario).content("{\"code\":\"in_review\",\"name\":\"In review\","
                + "\"category\":\"in_progress\"}")).andExpect(status().isCreated());
        mvc.perform(as(post(statuses), mario).content("{\"code\":\"qa\",\"category\":\"in_progress\"}"))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/projects/ODT/workflow/transitions"), mario)
                .content("{\"code\":\"review\",\"to\":\"in_review\"}")).andExpect(status().isCreated());
        mvc.perform(as(post("/api/projects/ODT/workflow/transitions"), mario)
                .content("{\"code\":\"check\",\"to\":\"qa\"}")).andExpect(status().isCreated());
        transition("ODT-1", "review");
        transition("ODT-2", "check");
        await(() -> count("SELECT count(*) FROM odt_reporting.issue_state WHERE status IN ('in_review', 'qa')") == 2);
        TestInfrastructure.awaitListeners(jdbc);

        // The name, the text of a built-in status in the language of the request, else the code.
        String breakdown = "/api/projects/ODT/reports/breakdown?by=";
        assertThat(read(luisa, breakdown + "status", "$")).isEqualTo(List.of(
                Map.of("value", "todo", "label", "To do", "count", 1, "percent", 33, "category", "todo"),
                Map.of("value", "in_review", "label", "In review", "count", 1, "percent", 33, "category", "in_progress"),
                Map.of("value", "qa", "label", "qa", "count", 1, "percent", 33, "category", "in_progress")));
        mvc.perform(as(get(breakdown + "status"), luisa).header("Accept-Language", "it"))
                .andExpect(jsonPath("$[0].value").value("todo"))
                .andExpect(jsonPath("$[0].label").value("Da fare"))
                .andExpect(jsonPath("$[1].label").value("In review"));
        for (String by : List.of("priority", "type", "assignee")) {
            assertThat(read(luisa, breakdown + by, "$[*].label")).isEqualTo(List.of());
        }

        // The recent activity: the status of the issue now, and those of a change of status.
        String activity = "/api/projects/ODT/activity";
        assertThat(read(luisa, activity, "$[0]['key','status','statusLabel','field','from','fromLabel','to','toLabel']"))
                .isEqualTo(Map.of("key", "ODT-2", "status", "qa", "statusLabel", "qa", "field", "status",
                        "from", "todo", "fromLabel", "To do", "to", "qa", "toLabel", "qa"));
        assertThat(read(luisa, activity, "$[1]['key','status','statusLabel','field','from','fromLabel','to','toLabel']"))
                .isEqualTo(Map.of("key", "ODT-1", "status", "in_review", "statusLabel", "In review", "field", "status",
                        "from", "todo", "fromLabel", "To do", "to", "in_review", "toLabel", "In review"));
        mvc.perform(as(get(activity), luisa).header("Accept-Language", "it"))
                .andExpect(jsonPath("$[1].statusLabel").value("In review"))
                .andExpect(jsonPath("$[1].category").value("in_progress"))
                .andExpect(jsonPath("$[2].category").value("todo"))
                .andExpect(jsonPath("$[1].fromLabel").value("Da fare"))
                .andExpect(jsonPath("$[2].key").value("ODT-3"))
                .andExpect(jsonPath("$[2].kind").value("created"))
                .andExpect(jsonPath("$[2].statusLabel").value("Da fare"))
                .andExpect(jsonPath("$[2].fromLabel").isEmpty())
                .andExpect(jsonPath("$[2].toLabel").isEmpty());
        assertThat(readsOfTheNames(breakdown + "status")).isEqualTo(1);
        assertThat(readsOfTheNames(activity)).isEqualTo(1);
    }

    /** How many times the names of the statuses are read while mario gets the address. */
    private long readsOfTheNames(String url) throws Exception {
        Statistics statistics = entities.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        statistics.setStatisticsEnabled(true);
        try {
            mvc.perform(as(get(url), mario)).andExpect(status().isOk());
            return Arrays.stream(statistics.getQueries()).filter(q -> q.contains("StatusNameEntity"))
                    .mapToLong(q -> statistics.getQueryStatistics(q).getExecutionCount()).sum();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    @Test
    void theTotalsLeaveOutTheLevelsTheUserIsNotIn() throws Exception {
        String reports = "/api/projects/ODT/reports/";
        mvc.perform(as(post("/api/projects/ODT/security-levels"), mario)
                .content("{\"name\":\"Staff\",\"members\":\"role:admin\"}")).andExpect(status().isCreated());
        String body = mvc.perform(as(get("/api/issues/ODT-2"), mario)).andReturn().getResponse().getContentAsString();
        mvc.perform(as(patch("/api/issues/ODT-2"), mario).content(
                        "{\"securityLevel\":\"Staff\",\"version\":" + JsonPath.read(body, "$.version") + "}"))
                .andExpect(status().isOk());
        await(() -> count("SELECT count(*) FROM odt_reporting.issue_state WHERE security_level_id IS NOT NULL") == 1);
        String sprint = JsonPath.read(mvc.perform(as(post("/api/projects/ODT/sprints"), mario).content("{}"))
                .andReturn().getResponse().getContentAsString(), "$.id");
        moveTo("ODT-1", sprint);
        moveTo("ODT-2", sprint);
        mvc.perform(as(post("/api/sprints/" + sprint + "/start"), mario)
                        .content("{\"startsOn\":\"" + today + "\",\"endsOn\":\"" + today.plusDays(7) + "\"}"))
                .andExpect(status().isOk());
        await(() -> count("SELECT count(*) FROM odt_reporting.sprint_result_level WHERE committed_points = 3") == 1);
        // ODT-2, of the level Staff, is done: luisa, a developer, is not in it.
        transition("ODT-2", "start");
        transition("ODT-2", "finish");
        await(() -> today.toString().equals(state("ODT-2", "resolved_on")));
        TestInfrastructure.awaitListeners(jdbc);
        assertThat(read(mario, reports + "burndown", "$[0].remaining")).isEqualTo(5);
        assertThat(read(mario, reports + "burndown", "$[0].ideal")).isEqualTo(8.0);
        assertThat(read(luisa, reports + "burndown", "$[0].remaining")).isEqualTo(5);
        assertThat(read(luisa, reports + "burndown", "$[0].ideal")).isEqualTo(5.0);
        assertThat(read(mario, reports + "flow", "$[29].done")).isEqualTo(1);
        assertThat(read(luisa, reports + "flow", "$[29].done")).isEqualTo(0);
        assertThat(read(luisa, reports + "summary", "$.resolved")).isEqualTo(0);
        mvc.perform(as(post("/api/sprints/" + sprint + "/complete"), mario).content("{\"moveTo\":\"backlog\"}"))
                .andExpect(status().isOk());
        await(() -> count("SELECT count(*) FROM odt_reporting.sprint_result_level WHERE done_points = 3") == 1);
        assertThat(read(mario, reports + "velocity", "$"))
                .isEqualTo(List.of(Map.of("sprint", "ODT Sprint 1", "committed", 8, "done", 3)));
        assertThat(read(luisa, reports + "velocity", "$"))
                .isEqualTo(List.of(Map.of("sprint", "ODT Sprint 1", "committed", 5, "done", 0)));
        assertThat(read(luisa, reports + "burndown?sprint=" + sprint, "$[0].remaining")).isEqualTo(5);
    }

    private void estimate(String key, String original) throws Exception {
        String body = mvc.perform(as(get("/api/issues/" + key), mario)).andReturn().getResponse().getContentAsString();
        mvc.perform(as(patch("/api/issues/" + key), mario).content("{\"originalEstimate\":\"" + original
                        + "\",\"version\":" + JsonPath.read(body, "$.version") + "}"))
                .andExpect(status().isOk());
    }

    private String logWork(String key, String spent) throws Exception {
        return JsonPath.read(mvc.perform(as(post("/api/issues/" + key + "/worklogs"), mario)
                        .content("{\"timeSpent\":\"" + spent + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
    }

    @Test
    void theTimeReportsCountTheWorkOnTheIssuesTheUserSees() throws Exception {
        String reports = "/api/projects/ODT/reports/";
        assertThat(read(mario, reports + "time-tracking", "$")).isEqualTo(List.of());
        mvc.perform(as(post("/api/projects/ODT/security-levels"), mario)
                .content("{\"name\":\"Staff\",\"members\":\"role:admin\"}")).andExpect(status().isCreated());
        String body = mvc.perform(as(get("/api/issues/ODT-2"), mario)).andReturn().getResponse().getContentAsString();
        mvc.perform(as(patch("/api/issues/ODT-2"), mario).content(
                        "{\"securityLevel\":\"Staff\",\"version\":" + JsonPath.read(body, "$.version") + "}"))
                .andExpect(status().isOk());
        estimate("ODT-1", "4h");
        estimate("ODT-2", "2h");
        await(() -> count("SELECT count(*) FROM odt_reporting.issue_state WHERE original_estimate IS NOT NULL") == 2);
        String sprint = JsonPath.read(mvc.perform(as(post("/api/projects/ODT/sprints"), mario).content("{}"))
                .andReturn().getResponse().getContentAsString(), "$.id");
        moveTo("ODT-1", sprint);
        moveTo("ODT-2", sprint);
        mvc.perform(as(post("/api/sprints/" + sprint + "/start"), mario)
                        .content("{\"startsOn\":\"" + today + "\",\"endsOn\":\"" + today.plusDays(7) + "\"}"))
                .andExpect(status().isOk());
        await(() -> count("SELECT count(*) FROM odt_reporting.sprint_issue") == 2);
        logWork("ODT-1", "1h 30m");
        logWork("ODT-2", "3h");
        String other = logWork("ODT-3", "1h");
        await(() -> count("SELECT count(*) FROM odt_reporting.worklog_day") == 3);
        TestInfrastructure.awaitListeners(jdbc);
        // ODT-2 went beyond its estimate: it comes first. luisa is not in the level Staff of ODT-2.
        assertThat(read(mario, reports + "time-tracking", "$[*].key")).isEqualTo(List.of("ODT-2", "ODT-1"));
        assertThat(read(mario, reports + "time-tracking", "$[*].over")).isEqualTo(List.of(true, false));
        assertThat(read(mario, reports + "time-tracking", "$[0].timeSpent")).isEqualTo(180);
        assertThat(read(mario, reports + "time-tracking", "$[0].timeSpentInSprint")).isEqualTo(180);
        assertThat(read(mario, reports + "time-tracking", "$[0].originalEstimate")).isEqualTo(120);
        assertThat(read(mario, reports + "time-tracking", "$[1].spentHours")).isEqualTo(1.5);
        assertThat(read(luisa, reports + "time-tracking?sprint=" + sprint, "$[*].key")).isEqualTo(List.of("ODT-1"));
        String week = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toString();
        assertThat(read(mario, reports + "logged-time", "$"))
                .isEqualTo(List.of(Map.of("author", "mario", "week", week, "minutes", 330, "hours", 5.5)));
        assertThat(read(luisa, reports + "logged-time", "$[0].minutes")).isEqualTo(150);
        mvc.perform(as(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/api/issues/ODT-3/worklogs/" + other), mario)).andExpect(status().isNoContent());
        await(() -> count("SELECT count(*) FROM odt_reporting.worklog_day") == 2);
        assertThat(read(luisa, reports + "logged-time", "$[0].minutes")).isEqualTo(90);
        // The sprint completed: its issues stay those of its end, though they go back to the backlog.
        mvc.perform(as(post("/api/sprints/" + sprint + "/complete"), mario).content("{\"moveTo\":\"backlog\"}"))
                .andExpect(status().isOk());
        await(() -> count("SELECT count(*) FROM odt_reporting.sprint_result WHERE completed_at IS NOT NULL") == 1);
        TestInfrastructure.awaitListeners(jdbc);
        assertThat(read(mario, reports + "time-tracking?sprint=" + sprint, "$[*].key")).isEqualTo(List.of("ODT-2", "ODT-1"));
        mvc.perform(as(get(reports + "time-tracking?sprint=x"), luisa)).andExpect(status().isBadRequest());
    }

    /** A moved issue takes its time with it: luisa, who is not in WEB, reads neither its key nor its hours in ODT. */
    @Test
    void anIssueMovedToAnotherProjectLeavesTheTimeOfItsSprints() throws Exception {
        String sprint = JsonPath.read(mvc.perform(as(post("/api/projects/ODT/sprints"), mario).content("{}"))
                .andReturn().getResponse().getContentAsString(), "$.id");
        for (String key : List.of("ODT-1", "ODT-2", "ODT-3")) {
            moveTo(key, sprint);
        }
        mvc.perform(as(post("/api/sprints/" + sprint + "/start"), mario)
                        .content("{\"startsOn\":\"" + today + "\",\"endsOn\":\"" + today.plusDays(7) + "\"}"))
                .andExpect(status().isOk());
        logWork("ODT-1", "3h");
        logWork("ODT-2", "2h");
        logWork("ODT-3", "1h");
        TestInfrastructure.awaitListeners(jdbc);
        String report = "/api/projects/ODT/reports/time-tracking?sprint=" + sprint;
        assertThat(read(luisa, report, "$[*].key")).isEqualTo(List.of("ODT-1", "ODT-2", "ODT-3"));
        // Moved while the sprint is active.
        moveToWeb("ODT-1");
        assertThat(read(luisa, report, "$[*].key")).isEqualTo(List.of("ODT-2", "ODT-3"));
        // Moved after its completion; who is in both projects reads it in neither report of ODT.
        mvc.perform(as(post("/api/sprints/" + sprint + "/complete"), mario).content("{\"moveTo\":\"backlog\"}"))
                .andExpect(status().isOk());
        TestInfrastructure.awaitListeners(jdbc);
        moveToWeb("ODT-2");
        assertThat(read(luisa, report, "$[*].key")).isEqualTo(List.of("ODT-3"));
        assertThat(read(mario, report, "$[*].key")).isEqualTo(List.of("ODT-3"));
        assertThat(read(mario, "/api/projects/ODT/reports/logged-time", "$[0].minutes")).isEqualTo(60);
        assertThat(read(mario, "/api/projects/WEB/reports/logged-time", "$[0].minutes")).isEqualTo(300);
        // The read model may still be behind a move: the project the issue is in now decides.
        jdbc.update("UPDATE odt_reporting.issue_state SET project_id = "
                + "(SELECT id FROM odt_project.project WHERE project_key = 'ODT' AND tenant_id = 'ALPHA')");
        assertThat(read(luisa, report, "$[*].key")).isEqualTo(List.of("ODT-3"));
    }

    private void moveToWeb(String key) throws Exception {
        String body = mvc.perform(as(get("/api/issues/" + key), mario)).andReturn().getResponse().getContentAsString();
        mvc.perform(as(post("/api/issues/" + key + "/move"), mario)
                        .content("{\"project\":\"WEB\",\"version\":" + JsonPath.read(body, "$.version") + "}"))
                .andExpect(status().isOk());
        TestInfrastructure.awaitListeners(jdbc);
    }

    @Test
    void reportsAreForTheMembersOfTheProject() throws Exception {
        mvc.perform(as(get("/api/projects/WEB/reports/summary"), luisa)).andExpect(status().isForbidden());
        mvc.perform(as(get("/api/projects/NOPE/reports/summary"), luisa)).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/projects/ODT/reports/burndown?sprint=x"), luisa)).andExpect(status().isBadRequest());
        // ugo's ODT is the project of his tenant, with no issues.
        assertThat(read(ugo, "/api/projects/ODT/reports/summary", "$.open")).isEqualTo(0);
        assertThat(read(mario, "/api/projects/ODT/reports/summary", "$.open")).isEqualTo(3);
        assertThat(read(mario, "/api/projects/ODT/reports/burndown", "$")).isEqualTo(List.of());
        assertThat(read(mario, "/api/projects/ODT/reports/velocity", "$")).isEqualTo(List.of());
    }

    @Test
    void theNightlyJobWritesTheDayOfEveryProject() throws Exception {
        jdbc.execute("DELETE FROM odt_reporting.daily_snapshot");
        model.nightly();
        LocalDate day = LocalDate.now(ZoneId.of(zone));
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM odt_reporting.daily_snapshot WHERE sprint_id IS NULL AND day = ?", Integer.class, day))
                .isEqualTo(1);
        assertThat(count("SELECT todo FROM odt_reporting.daily_snapshot")).isEqualTo(3);
        assertThat(count("SELECT remaining_points FROM odt_reporting.daily_snapshot")).isEqualTo(10);
    }

    @Test
    void thePersonalDashboardCountsWhatTheUserSees() throws Exception {
        await(() -> count("SELECT count(*) FROM odt_search.issue_doc") == 3);
        mvc.perform(as(get("/api/me/summary"), luisa))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assigned").value(1))
                .andExpect(jsonPath("$.reported").value(0))
                .andExpect(jsonPath("$.critical").value(1))
                .andExpect(jsonPath("$.resolved").value(0));
        mvc.perform(as(get("/api/me/summary"), mario)).andExpect(jsonPath("$.reported").value(3));
        mvc.perform(as(get("/api/me/summary"), ugo)).andExpect(jsonPath("$.critical").value(0));
        // Only the user's own filters marked for the dashboard, with what each finds.
        mvc.perform(as(post("/api/filters"), luisa)
                .content("{\"name\":\"Bugs\",\"query\":\"type = bug\",\"onDashboard\":true}")).andExpect(status().isCreated());
        mvc.perform(as(post("/api/filters"), luisa)
                .content("{\"name\":\"All\",\"query\":\"project = ODT\",\"onDashboard\":false}")).andExpect(status().isCreated());
        mvc.perform(as(post("/api/filters"), mario)
                .content("{\"name\":\"Shared\",\"query\":\"project = ODT\",\"shared\":true,\"onDashboard\":true}"))
                .andExpect(status().isCreated());
        mvc.perform(as(get("/api/me/filters"), luisa))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("Bugs"))
                .andExpect(jsonPath("$[0].count").value(1));
    }
}
