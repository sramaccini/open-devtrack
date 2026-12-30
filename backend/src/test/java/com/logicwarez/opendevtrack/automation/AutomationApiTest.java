/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.automation;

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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

/**
 * The automation rules of a project (ADR-33). Users of {@code project/users.sql}: mario admin of ODT, luisa
 * developer. The default workflow: todo, in_progress, done, with start and finish.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql("/project/users.sql")
class AutomationApiTest {
    private static final String ORIGIN = "http://localhost:8090";
    private static final List<String> MEMBER = List.of("odt.project.browse", "odt.user.browse");
    private static final List<String> CREATOR = List.of("odt.project.browse", "odt.user.browse", "odt.project.create");
    private static final String RULES = "/api/projects/ODT/rules";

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
    RuleRunner runner;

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
        jdbc.execute("TRUNCATE odt_project.project, odt_access.project_member, odt_issue.issue, odt_automation.rule, "
                + "odt_automation.run, odt_collaboration.comment, odt_audit.issue_change, odt_audit.admin_event CASCADE");
        mvc.perform(as(post("/api/projects"), mario).content("{\"key\":\"ODT\",\"name\":\"OpenDevTrack\"}"))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/projects/ODT/members"), mario).content("{\"username\":\"luisa\",\"role\":\"developer\"}"))
                .andExpect(status().isOk());
    }

    /** Given by the tests of the archive only: no role holds it yet. */
    @AfterEach
    void takeBack() {
        TestInfrastructure.awaitListeners(jdbc);
        ArchivePermission.take(schemes, jdbc);
    }

    private static String json(String text) {
        return text == null ? "null" : "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    private static String rule(String name, String trigger, String fields, String condition, String actions) {
        return "{\"name\":" + json(name) + ",\"trigger\":" + json(trigger) + ",\"fields\":[" + fields + "],"
                + "\"condition\":" + json(condition) + ",\"actions\":" + json(actions) + "}";
    }

    private String add(String body) throws Exception {
        return JsonPath.read(mvc.perform(as(post(RULES), mario).content(body)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(), "$.id");
    }

    private void issue(String body) throws Exception {
        mvc.perform(as(post("/api/projects/ODT/issues"), luisa).content(body)).andExpect(status().isCreated());
    }

    private int runs(String outcome) {
        return jdbc.queryForObject("SELECT count(*) FROM odt_automation.run WHERE outcome = ?", Integer.class, outcome);
    }

    private String field(String key, String path) throws Exception {
        return JsonPath.read(mvc.perform(as(get("/api/issues/" + key), mario)).andReturn().getResponse()
                .getContentAsString(), path).toString();
    }

    private static void await(BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 200 && !done.getAsBoolean(); i++) {
            Thread.sleep(50);
        }
        assertThat(done.getAsBoolean()).isTrue();
    }

    @Test
    void theAdminsKeepTheRulesOfTheProject() throws Exception {
        String id = add(rule("Triage", "issue.created", "", "issue.type == 'bug'", "add label triage\nset priority high"));
        mvc.perform(as(get(RULES), mario)).andExpect(jsonPath("$[0].name").value("Triage"))
                .andExpect(jsonPath("$[0].enabled").value(true))
                .andExpect(jsonPath("$[0].actions").value("add label triage\nset priority high"));
        mvc.perform(as(get(RULES), luisa)).andExpect(status().isForbidden());
        mvc.perform(as(post(RULES), luisa).content(rule("Mine", "issue.created", "", null, "add label x")))
                .andExpect(status().isForbidden());
        // what cannot run is refused when it is saved
        for (String wrong : List.of(
                rule("A", "issue.moved", "", null, "add label x"),
                rule("B", "issue.created", "", "issue.type ==", "add label x"),
                rule("C", "issue.created", "", null, "transition nowhere"),
                rule("D", "issue.created", "", null, "assign ugo"),
                rule("E", "issue.created", "", null, "set priority urgent"),
                rule("F", "issue.created", "", null, "launch rockets"),
                rule("G", "issue.created", "", null, ""),
                rule("H", "issue.created", "\"status\"", null, "add label x"))) {
            mvc.perform(as(post(RULES), mario).content(wrong)).andExpect(status().isBadRequest());
        }
        mvc.perform(as(post(RULES), mario).content(rule("triage", "issue.created", "", null, "add label x")))
                .andExpect(status().isConflict());
        mvc.perform(as(put(RULES + "/" + id), mario).content(
                        "{\"name\":\"Triage\",\"enabled\":false,\"trigger\":\"issue.created\",\"actions\":\"add label t\",\"version\":3}"))
                .andExpect(status().isPreconditionFailed());
        mvc.perform(as(put(RULES + "/" + id), mario).content(
                        "{\"name\":\"Triage\",\"enabled\":false,\"trigger\":\"issue.created\",\"actions\":\"add label t\",\"version\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false));
        mvc.perform(as(delete(RULES + "/" + id), mario)).andExpect(status().isNoContent());
        await(() -> jdbc.queryForObject("SELECT count(*) FROM odt_audit.admin_event WHERE action LIKE 'automation.%'",
                Integer.class) == 3);
    }

    @Test
    void aRuleActsOnTheIssuesThatMatchItsCondition() throws Exception {
        add(rule("Bug triage", "issue.created", "", "issue.type == 'bug'",
                "add label triage\nset priority high\ncomment Thanks {actor}, {key} is in triage."));
        issue("{\"summary\":\"Checkout fails\",\"type\":\"bug\"}");
        issue("{\"summary\":\"Write docs\",\"type\":\"task\"}");
        await(() -> runs("success") == 1 && runs("no-match") == 1);
        assertThat(field("ODT-1", "$.labels")).contains("triage");
        assertThat(field("ODT-1", "$.priority")).isEqualTo("high");
        assertThat(field("ODT-2", "$.priority")).isEqualTo("medium");
        assertThat(jdbc.queryForList("SELECT author || '|' || body FROM odt_collaboration.comment", String.class))
                .containsExactly("automation: Bug triage|Thanks luisa, ODT-1 is in triage.");
        // its changes are in the history under its name
        await(() -> jdbc.queryForObject("SELECT count(*) FROM odt_audit.issue_change WHERE author = 'automation: Bug triage'",
                Integer.class) >= 2);
        // the admins see its runs on the issue; the others nothing
        mvc.perform(as(get("/api/issues/ODT-1/rule-runs"), mario))
                .andExpect(jsonPath("$[0].rule").value("Bug triage"))
                .andExpect(jsonPath("$[0].outcome").value("success"))
                .andExpect(jsonPath("$[0].actor").value("luisa"));
        mvc.perform(as(get("/api/issues/ODT-1/rule-runs"), luisa)).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void aChangeOrATransitionStartsTheRulesThatWaitForIt() throws Exception {
        add(rule("Start assigns", "issue.changed", "\"status\"", "change.to == 'in_progress'", "assign actor"));
        add(rule("Highest is done", "issue.changed", "\"priority\"", "change.to == 'highest'", "transition done"));
        add(rule("Commented", "comment.posted", "", "comment.text.contains('please')", "add label asked"));
        issue("{\"summary\":\"Checkout fails\",\"type\":\"bug\"}");
        mvc.perform(as(post("/api/issues/ODT-1/transitions"), luisa).content("{\"transition\":\"start\",\"version\":0}"))
                .andExpect(status().isOk());
        await(() -> runs("success") == 1);
        assertThat(field("ODT-1", "$.assignee")).isEqualTo("luisa");
        mvc.perform(as(patch("/api/issues/ODT-1"), luisa).content("{\"priority\":\"highest\",\"version\":"
                        + field("ODT-1", "$.version") + "}"))
                .andExpect(status().isOk());
        await(() -> runs("success") == 2);
        assertThat(field("ODT-1", "$.status")).isEqualTo("done");
        mvc.perform(as(post("/api/issues/ODT-1/comments"), luisa).content("{\"body\":\"Could you please check?\"}"))
                .andExpect(status().isCreated());
        await(() -> runs("success") == 3);
        assertThat(field("ODT-1", "$.labels")).contains("asked");
    }

    /** Rules read and write codes, whatever a project calls its statuses (ADR-38, point 7). */
    @Test
    void aStatusWithANameIsACodeInTheRules() throws Exception {
        mvc.perform(as(post("/api/projects/ODT/workflow/statuses"), mario).content("""
                        {"code":"in_review","name":"In review","category":"in_progress","position":3,"version":0}"""))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/projects/ODT/workflow/transitions"), mario).content("""
                        {"code":"review","from":"todo","to":"in_review","version":1}"""))
                .andExpect(status().isCreated());
        add(rule("Reviews", "issue.changed", "\"status\"", "issue.status == \"in_review\" && change.to == \"in_review\"",
                "comment {key} is {status}"));
        add(rule("By name", "issue.changed", "\"status\"", "issue.status == \"In review\" || change.to == \"In review\"",
                "add label named"));
        add(rule("Highest is reviewed", "issue.changed", "\"priority\"", "change.to == 'highest'", "transition in_review"));
        mvc.perform(as(post(RULES), mario).content(rule("Name", "issue.created", "", null, "transition In review")))
                .andExpect(status().isBadRequest());

        issue("{\"summary\":\"Checkout fails\",\"type\":\"bug\"}");
        mvc.perform(as(post("/api/issues/ODT-1/transitions"), luisa).content("{\"transition\":\"review\",\"version\":0}"))
                .andExpect(status().isOk());
        await(() -> runs("success") == 1 && runs("no-match") == 1);
        assertThat(jdbc.queryForList("SELECT author || '|' || body FROM odt_collaboration.comment", String.class))
                .containsExactly("automation: Reviews|ODT-1 is in_review");

        issue("{\"summary\":\"Payment fails\",\"type\":\"bug\"}");
        mvc.perform(as(patch("/api/issues/ODT-2"), luisa).content("{\"priority\":\"highest\",\"version\":0}"))
                .andExpect(status().isOk());
        await(() -> runs("success") == 2);
        assertThat(field("ODT-2", "$.status")).isEqualTo("in_review");
    }

    @Test
    void aFailedActionUndoesItsRuleAndAChangeOfARuleStartsNone() throws Exception {
        add(rule("Too fast", "issue.created", "", null, "add label fast\ntransition done"));
        add(rule("Says hello", "issue.created", "", null, "comment Hello"));
        add(rule("Answers", "comment.posted", "", null, "add label answered"));
        add(rule("Relabels", "issue.changed", "\"labels\"", null, "set priority lowest"));
        issue("{\"summary\":\"Checkout fails\",\"type\":\"bug\"}");
        await(() -> runs("failed") == 1 && runs("success") == 1);
        TestInfrastructure.awaitListeners(jdbc);
        // todo has no transition to done: the label of the same rule is not kept either
        assertThat(field("ODT-1", "$.labels")).doesNotContain("fast");
        assertThat(jdbc.queryForObject("SELECT message FROM odt_automation.run WHERE outcome = 'failed'", String.class))
                .contains("No transition from todo to done");
        // the comment of a rule starts no rule: nothing answered, nothing relabelled
        assertThat(field("ODT-1", "$.labels")).doesNotContain("answered");
        assertThat(field("ODT-1", "$.priority")).isEqualTo("medium");
        assertThat(runs("success")).isEqualTo(1);
    }

    private UUID id(String key) {
        return jdbc.queryForObject("SELECT id FROM odt_issue.issue WHERE number = ?", UUID.class,
                Integer.parseInt(key.substring(key.indexOf('-') + 1)));
    }

    private void archive(String key, String way) throws Exception {
        mvc.perform(as(post("/api/issues/" + key + "/" + way), mario)
                .content("{\"version\":" + field(key, "$.version") + "}")).andExpect(status().isOk());
    }

    /** ODT-1 blocks ODT-2; then a rule that waits for the links: it labels and comments the issue. */
    private String linkedIssuesAndARuleOnLinks() throws Exception {
        ArchivePermission.give(schemes, jdbc, "ALPHA");
        issue("{\"summary\":\"Checkout fails\"}");
        issue("{\"summary\":\"Basket\"}");
        mvc.perform(as(post("/api/issues/ODT-1/links"), luisa).content("{\"relation\":\"blocks\",\"issue\":\"ODT-2\"}"))
                .andExpect(status().isCreated());
        TestInfrastructure.awaitListeners(jdbc);
        add(rule("Seen", "issue.changed", "\"links\"", null, "add label seen\ncomment Seen"));
        return JsonPath.read(mvc.perform(as(get("/api/issues/ODT-2/links"), luisa)).andReturn().getResponse()
                .getContentAsString(), "$[0].id");
    }

    private int commentsOf(String key) {
        return jdbc.queryForObject("SELECT count(*) FROM odt_collaboration.comment WHERE issue_id = ?", Integer.class,
                id(key));
    }

    private String messageOf(String key, String outcome) {
        return jdbc.queryForObject("SELECT message FROM odt_automation.run WHERE issue_id = ? AND outcome = ?",
                String.class, id(key), outcome);
    }

    @Test
    void aRuleSkipsAnArchivedIssueAndRunsAgainAfterTheRestore() throws Exception {
        String link = linkedIssuesAndARuleOnLinks();
        archive("ODT-1", "archive");
        TestInfrastructure.awaitListeners(jdbc);
        String version = field("ODT-1", "$.version");

        // The link removed from the other side changes the archived issue too: the rule reaches it.
        mvc.perform(as(delete("/api/issues/ODT-2/links/" + link), luisa)).andExpect(status().isNoContent());
        await(() -> runs("skipped") == 1 && runs("success") == 1);
        TestInfrastructure.awaitListeners(jdbc);
        assertThat(messageOf("ODT-1", "skipped")).isEqualTo("The issue is archived");
        assertThat(field("ODT-1", "$.labels")).doesNotContain("seen");
        assertThat(field("ODT-1", "$.version")).isEqualTo(version);
        assertThat(commentsOf("ODT-1")).isZero();
        assertThat(runs("failed")).isZero();
        mvc.perform(as(get(RULES), mario)).andExpect(jsonPath("$[0].enabled").value(true));
        mvc.perform(as(get("/api/issues/ODT-1/rule-runs"), mario)).andExpect(jsonPath("$[0].outcome").value("skipped"));

        archive("ODT-1", "restore");
        mvc.perform(as(post("/api/issues/ODT-1/links"), luisa).content("{\"relation\":\"blocks\",\"issue\":\"ODT-2\"}"))
                .andExpect(status().isCreated());
        await(() -> runs("success") == 3);
        assertThat(field("ODT-1", "$.labels")).contains("seen");
        assertThat(commentsOf("ODT-1")).isEqualTo(1);
    }

    @Test
    void theRunsSkippedForTheArchiveDoNotCountInTheRunsOfAMinute() throws Exception {
        linkedIssuesAndARuleOnLinks();
        archive("ODT-1", "archive");
        TestInfrastructure.awaitListeners(jdbc);
        UUID project = jdbc.queryForObject("SELECT project_id FROM odt_issue.issue WHERE id = ?", UUID.class,
                id("ODT-1"));
        List<FieldChange> changes = List.of(new FieldChange("links", "blocks ODT-2", null));

        for (int i = 0; i <= RuleRunner.MAX_RUNS_A_MINUTE; i++) {
            runner.on(new IssueChanged(id("ODT-1"), project, "ODT-1", "luisa", Instant.now(), changes));
        }
        await(() -> runs("skipped") == RuleRunner.MAX_RUNS_A_MINUTE + 1);
        runner.on(new IssueChanged(id("ODT-2"), project, "ODT-2", "luisa", Instant.now(), changes));
        await(() -> runs("success") == 1);
        assertThat(jdbc.queryForList("SELECT DISTINCT message FROM odt_automation.run WHERE outcome = 'skipped'",
                String.class)).containsExactly("The issue is archived");
    }

    /** The rule has read the issue while it was active, and waits for its row while it is being archived. */
    @Test
    void anIssueArchivedBetweenTheConditionsAndTheActionsIsSkipped() throws Exception {
        String link = linkedIssuesAndARuleOnLinks();
        UUID issue = id("ODT-1");
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            transactions.executeWithoutResult(status -> {
                // What a write of the issue takes: the checks of the foreign keys of what is beside it go through.
                jdbc.queryForObject("SELECT id FROM odt_issue.issue WHERE id = ? FOR NO KEY UPDATE", UUID.class, issue);
                try {
                    // The link removed from the other side does not take the row of ODT-1.
                    pool.submit(() -> mvc.perform(as(delete("/api/issues/ODT-2/links/" + link), luisa))
                            .andExpect(status().isNoContent())).get(10, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new AssertionError("The link was not removed", e);
                }
                try {
                    await(this::somebodyWaits);
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                jdbc.update("UPDATE odt_issue.issue SET archived_at = now(), archived_by = 'mario', "
                        + "version = version + 1 WHERE id = ?", issue);
            });
        } finally {
            pool.shutdownNow();
        }
        await(() -> runs("skipped") + runs("failed") == 1 && runs("success") == 1);
        TestInfrastructure.awaitListeners(jdbc);
        assertThat(runs("failed")).isZero();
        assertThat(messageOf("ODT-1", "skipped")).isEqualTo("The issue is archived");
        assertThat(field("ODT-1", "$.labels")).doesNotContain("seen");
        assertThat(commentsOf("ODT-1")).isZero();
    }

    private boolean somebodyWaits() {
        // Inside a transaction the statistics stay as first read, without this.
        jdbc.execute("SELECT pg_stat_clear_snapshot()");
        return jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity "
                + "WHERE datname = current_database() AND wait_event_type = 'Lock'", Integer.class) > 0;
    }
}
