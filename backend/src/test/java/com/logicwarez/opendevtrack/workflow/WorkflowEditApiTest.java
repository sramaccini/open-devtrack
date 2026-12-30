/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.hamcrest.Matchers.contains;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.logicwarez.authz.session.SessionAuthentication;
import com.logicwarez.authz.session.SessionContext;
import com.logicwarez.opendevtrack.TestInfrastructure;
import jakarta.servlet.Filter;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

/**
 * Editing the workflow of a project (ADR-20, A): statuses and transitions added, changed and removed by an admin of the
 * project, with the rules of A.2, the move of the issues of a removed status (A.3), the columns of a board (A.5) and the
 * names (ADR-38).
 * Users of {@code project/users.sql}: mario admin of ODT, luisa developer.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql("/project/users.sql")
class WorkflowEditApiTest {

    private static final String ORIGIN = "http://localhost:8090";
    private static final String STATUSES = "/api/projects/ODT/workflow/statuses";
    private static final String TRANSITIONS = "/api/projects/ODT/workflow/transitions";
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
    TransactionTemplate transactions;

    @Autowired
    WorkflowRepository workflowRepository;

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
    private final SessionAuthentication paola = session("paola", "ALPHA", MEMBER);
    private final SessionAuthentication ugo = session("ugo", "BETA", CREATOR);

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        TestInfrastructure.awaitListeners(jdbc);
        jdbc.execute("TRUNCATE odt_project.project, odt_access.project_member, odt_issue.issue, odt_audit.issue_change, "
                + "odt_workflow.workflow, odt_agile.board, odt_agile.board_column CASCADE");
        mvc.perform(as(post("/api/projects"), mario).content("{\"key\":\"ODT\",\"name\":\"OpenDevTrack\"}"))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/projects/ODT/members"), mario).content("{\"username\":\"luisa\",\"role\":\"developer\"}"))
                .andExpect(status().isOk());
        mvc.perform(as(post("/api/projects/ODT/issues"), luisa).content("{\"summary\":\"Login fails\",\"type\":\"bug\"}"))
                .andExpect(status().isCreated());
    }

    private void call(MockHttpServletRequestBuilder request, String body, int expected) throws Exception {
        mvc.perform(as(request, mario).content(body)).andExpect(status().is(expected));
    }

    /** The workflows, their statuses and their transitions are read by who sees the issues of the project (ADR-38). */
    @Test
    void onlyTheMembersOfTheProjectReadItsWorkflows() throws Exception {
        String workflows = "/api/projects/ODT/workflows";
        String id = JsonPath.read(mvc.perform(as(get(workflows), luisa)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$[0].id");
        call(put(STATUSES + "/in_progress"), "{\"name\":\"Secret gate\",\"version\":" + version() + "}", 200);

        // Paola is in the tenant but not in the project; ugo is in another tenant; the admin of the projects sees all.
        SessionAuthentication admin = session("nora", "ALPHA", List.of("odt.project.browse", "odt.project.admin"));
        for (String url : List.of(workflows, workflows + "/" + id, STATUSES, STATUSES + "?q=secret", TRANSITIONS,
                workflows + "/" + id + "/statuses", workflows + "/" + id + "/transitions")) {
            String refused = mvc.perform(as(get(url), paola)).andExpect(status().isForbidden())
                    .andReturn().getResponse().getContentAsString();
            assertThat(refused).as(url).doesNotContain("Secret gate");
            mvc.perform(as(get(url), ugo)).andExpect(status().isNotFound());
            mvc.perform(as(get(url), luisa)).andExpect(status().isOk());
            mvc.perform(as(get(url), admin)).andExpect(status().isOk());
        }

        // With the smallest role she reads them.
        call(post("/api/projects/ODT/members"), "{\"username\":\"paola\",\"role\":\"viewer\"}", 200);
        mvc.perform(as(get(STATUSES), paola)).andExpect(status().isOk())
                .andExpect(jsonPath("$[1].label").value("Secret gate"));
    }

    /** The version of the workflow, as the rows of its statuses carry it. */
    private int version() throws Exception {
        String body = mvc.perform(as(get(STATUSES), luisa)).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$[0].version");
    }

    private void move(String transition) throws Exception {
        String body = mvc.perform(as(get("/api/issues/ODT-1"), luisa)).andReturn().getResponse().getContentAsString();
        int version = JsonPath.read(body, "$.version");
        mvc.perform(as(post("/api/issues/ODT-1/transitions"), luisa)
                        .content("{\"transition\":\"" + transition + "\",\"version\":" + version + "}"))
                .andExpect(status().isOk());
    }

    @Test
    void statusesAreAddedAndChangedByTheAdmin() throws Exception {
        mvc.perform(as(post(STATUSES), luisa).content("{\"code\":\"in_review\",\"category\":\"in_progress\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(as(post(STATUSES), mario).content("{\"code\":\"in_review\",\"category\":\"in_progress\",\"position\":3}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.position").value(3))
                .andExpect(jsonPath("$.version").value(1));
        mvc.perform(as(get(STATUSES), luisa))
                .andExpect(jsonPath("$[*].code").value(contains("todo", "in_progress", "in_review", "done")))
                .andExpect(jsonPath("$[0].issues").value(1))
                .andExpect(jsonPath("$[2].issues").value(0))
                .andExpect(jsonPath("$[2]._perm.edit").value(false));
        // The lookups of the screens look for a part of the code.
        mvc.perform(as(get(STATUSES).param("q", "Progr"), luisa)).andExpect(jsonPath("$[*].code").value(contains("in_progress")));
        // The same code again; a code, a category or a position that cannot be; a first status that is not to do.
        call(post(STATUSES), "{\"code\":\"in_review\",\"category\":\"done\"}", 409);
        call(post(STATUSES), "{\"code\":\"In review\",\"category\":\"done\"}", 400);
        call(post(STATUSES), "{\"code\":\"waiting\",\"category\":\"blocked\"}", 400);
        call(post(STATUSES), "{\"code\":\"waiting\",\"category\":\"todo\",\"position\":9}", 400);
        call(post(STATUSES), "{\"code\":\"rejected\",\"category\":\"done\",\"position\":1}", 400);
        // A change made on an older copy; a category left without statuses; a first status out of to do.
        call(put(STATUSES + "/in_review"), "{\"category\":\"done\",\"version\":0}", 412);
        call(put(STATUSES + "/in_review"), "{\"category\":\"done\"}", 412);
        call(put(STATUSES + "/done"), "{\"category\":\"in_progress\",\"version\":1}", 400);
        call(put(STATUSES + "/todo"), "{\"position\":2,\"version\":1}", 400);
        call(put(STATUSES + "/nothing"), "{\"position\":2,\"version\":1}", 404);
        mvc.perform(as(put(STATUSES + "/in_review"), mario).content("{\"position\":4,\"version\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.position").value(4))
                .andExpect(jsonPath("$.version").value(2));
        mvc.perform(as(get(STATUSES), luisa))
                .andExpect(jsonPath("$[*].code").value(contains("todo", "in_progress", "done", "in_review")))
                .andExpect(jsonPath("$[*].position").value(contains(1, 2, 3, 4)));
        // The refused changes left nothing behind.
        mvc.perform(as(get(STATUSES), luisa)).andExpect(jsonPath("$[0].category").value("todo"));
    }

    @Test
    void aRemovedStatusMovesItsIssues() throws Exception {
        call(post(STATUSES), "{\"code\":\"in_review\",\"category\":\"in_progress\",\"position\":3}", 201);
        call(post(TRANSITIONS), "{\"code\":\"review\",\"from\":\"in_progress\",\"to\":\"in_review\"}", 201);
        call(post(TRANSITIONS), "{\"code\":\"approve\",\"from\":\"in_review\",\"to\":\"done\"}", 201);
        move("start");
        move("review");
        int version = version();
        call(post(STATUSES + "/in_review/remove"), "{\"moveTo\":\"nowhere\",\"version\":" + version + "}", 400);
        call(post(STATUSES + "/in_review/remove"), "{\"moveTo\":\"in_review\",\"version\":" + version + "}", 400);
        call(post(STATUSES + "/in_review/remove"), "{\"moveTo\":\"in_progress\"}", 412);
        call(post(STATUSES + "/todo/remove"), "{\"moveTo\":\"in_progress\",\"version\":" + version + "}", 400);
        mvc.perform(as(post(STATUSES + "/in_review/remove"), mario).content("{\"moveTo\":\"in_progress\",\"version\":" + version + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.moved").value(1));
        mvc.perform(as(get("/api/issues/ODT-1"), luisa)).andExpect(jsonPath("$.status").value("in_progress"));
        mvc.perform(as(get(STATUSES), luisa))
                .andExpect(jsonPath("$[*].code").value(contains("todo", "in_progress", "done")))
                .andExpect(jsonPath("$[*].position").value(contains(1, 2, 3)));
        mvc.perform(as(get(TRANSITIONS), luisa))
                .andExpect(jsonPath("$[*].code").value(contains("start", "finish", "reopen")));
        // The move is in the history of the issue, by the admin who removed the status.
        TestInfrastructure.awaitListeners(jdbc);
        assertThat(jdbc.queryForList("SELECT author || ' ' || old_value || ' ' || new_value FROM odt_audit.issue_change "
                + "WHERE field = 'status' ORDER BY changed_at", String.class))
                .last().isEqualTo("mario in_review in_progress");
    }

    @Test
    void transitionsAreAddedChangedAndRemoved() throws Exception {
        mvc.perform(as(post(TRANSITIONS), mario).content("{\"code\":\"cancel\",\"to\":\"done\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.from").doesNotExist());
        call(post(TRANSITIONS), "{\"code\":\"cancel\",\"to\":\"done\"}", 409);
        call(post(TRANSITIONS), "{\"code\":\"fly\",\"to\":\"nowhere\"}", 400);
        call(post(TRANSITIONS), "{\"code\":\"stay\",\"from\":\"todo\",\"to\":\"todo\"}", 400);
        call(post(TRANSITIONS), "{\"code\":\"wrong\",\"to\":\"done\",\"guard\":\"issue.assignee !=\"}", 400);
        mvc.perform(as(post(TRANSITIONS), luisa).content("{\"code\":\"skip\",\"to\":\"done\"}")).andExpect(status().isForbidden());
        // From every status: offered from to do.
        mvc.perform(as(get("/api/issues/ODT-1/transitions"), luisa))
                .andExpect(jsonPath("$[*].code").value(contains("start", "cancel")));
        // But not in the status it leads to: neither offered nor run.
        jdbc.update("UPDATE odt_issue.issue SET status = 'done' WHERE number = 1");
        mvc.perform(as(get("/api/issues/ODT-1/transitions"), luisa)).andExpect(jsonPath("$[*].code").value(contains("reopen")));
        mvc.perform(as(post("/api/issues/ODT-1/transitions"), luisa).content("{\"transition\":\"cancel\",\"version\":0}"))
                .andExpect(status().isConflict());
        jdbc.update("UPDATE odt_issue.issue SET status = 'todo' WHERE number = 1");
        int version = version();
        mvc.perform(as(put(TRANSITIONS + "/cancel"), mario)
                        .content("{\"from\":\"in_progress\",\"to\":\"done\",\"guard\":\"issue.assignee != null\",\"version\":" + version + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.from").value("in_progress"));
        mvc.perform(as(get("/api/issues/ODT-1/transitions"), luisa)).andExpect(jsonPath("$[*].code").value(contains("start")));
        mvc.perform(as(delete(TRANSITIONS + "/cancel").param("version", String.valueOf(version)), mario))
                .andExpect(status().isPreconditionFailed());
        mvc.perform(as(delete(TRANSITIONS + "/cancel").param("version", String.valueOf(version + 1)), mario))
                .andExpect(status().isNoContent());
        mvc.perform(as(get(TRANSITIONS), luisa)).andExpect(jsonPath("$[*].code").value(contains("start", "finish", "reopen")));
    }

    @Test
    void aNewStatusIsShownInTheColumnOfItsCategory() throws Exception {
        String body = mvc.perform(as(post("/api/projects/ODT/boards"), mario).content("""
                        {"name":"Team","kind":"kanban","lane":"none","columns":"Open: todo\\nDoing: in_progress\\nDone: done"}"""))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String board = JsonPath.read(body, "$.id");
        call(post(STATUSES), "{\"code\":\"in_review\",\"category\":\"in_progress\",\"position\":3}", 201);
        call(post(TRANSITIONS), "{\"code\":\"review\",\"from\":\"in_progress\",\"to\":\"in_review\"}", 201);
        move("start");
        move("review");
        // Shown in Doing, where in_progress is; no column is added.
        mvc.perform(as(get("/api/boards/" + board + "/columns"), luisa))
                .andExpect(jsonPath("$.length()").value(3));
        mvc.perform(as(get("/api/boards/" + board + "/cards"), luisa))
                .andExpect(jsonPath("$[0].key").value("ODT-1"))
                .andExpect(jsonPath("$[0].column").value("1"));
    }

    /** Names a status (JSON text, so that a hidden character is written as an escape), on the version read now. */
    private ResultActions rename(String code, String name) throws Exception {
        return mvc.perform(as(put(STATUSES + "/" + code), mario)
                .content("{\"name\":\"" + name + "\",\"version\":" + version() + "}"));
    }

    /** What the statuses of the workflow show, by code, in the language. */
    private Map<String, String> labels(String language) throws Exception {
        String body = mvc.perform(as(get(STATUSES), luisa).header("Accept-Language", language)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        Map<String, String> labels = new LinkedHashMap<>();
        for (Map<String, Object> row : JsonPath.<List<Map<String, Object>>>read(body, "$[*]")) {
            labels.put((String) row.get("code"), (String) row.get("label"));
        }
        return labels;
    }

    @Test
    void theNameOfAStatusIsReadOnTheIssue() throws Exception {
        mvc.perform(as(post(STATUSES), mario)
                        .content("{\"code\":\"in_review\",\"name\":\"In review\",\"category\":\"in_progress\",\"position\":3}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("In review"))
                .andExpect(jsonPath("$.label").value("In review"));
        call(post(TRANSITIONS), "{\"code\":\"review\",\"to\":\"in_review\"}", 201);
        mvc.perform(as(get("/api/issues/ODT-1/workflow"), luisa)).andExpect(jsonPath("$.statusLabel").value("To do"));
        mvc.perform(as(get("/api/issues/ODT-1/workflow"), luisa).header("Accept-Language", "it"))
                .andExpect(jsonPath("$.statusLabel").value("Da fare"));
        move("review");
        for (String language : List.of("en", "it")) {
            mvc.perform(as(get("/api/issues/ODT-1/workflow"), luisa).header("Accept-Language", language))
                    .andExpect(jsonPath("$.status").value("in_review"))
                    .andExpect(jsonPath("$.statusLabel").value("In review"));
        }
    }

    @Test
    void aStatusShowsItsNameElseTheBuiltInTextElseItsCode() throws Exception {
        call(post(STATUSES), "{\"code\":\"qa\",\"category\":\"in_progress\"}", 201);
        assertThat(labels("en")).containsExactly(entry("todo", "To do"), entry("in_progress", "In progress"),
                entry("done", "Done"), entry("qa", "qa"));
        assertThat(labels("it")).containsExactly(entry("todo", "Da fare"), entry("in_progress", "In corso"),
                entry("done", "Fatta"), entry("qa", "qa"));
        mvc.perform(as(get(STATUSES), luisa)).andExpect(jsonPath("$[0].name").isEmpty())
                .andExpect(jsonPath("$[3].name").isEmpty());

        // A built-in status with a name: one text for both languages, until the name is removed.
        rename("in_progress", "Doing").andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Doing"));
        assertThat(labels("en")).containsEntry("in_progress", "Doing");
        assertThat(labels("it")).containsEntry("in_progress", "Doing");
        // Left out, the name stays.
        call(put(STATUSES + "/in_progress"), "{\"position\":3,\"version\":" + version() + "}", 200);
        assertThat(labels("en")).containsEntry("in_progress", "Doing");
        rename("in_progress", "").andExpect(status().isOk()).andExpect(jsonPath("$.name").isEmpty());
        assertThat(labels("en")).containsEntry("in_progress", "In progress");
        assertThat(labels("it")).containsEntry("in_progress", "In corso");
    }

    @Test
    void aNameIsTrimmedAndHasNoHiddenCharacters() throws Exception {
        call(post(STATUSES), "{\"code\":\"in_review\",\"category\":\"in_progress\"}", 201);
        rename("in_review", "  In review  ").andExpect(status().isOk()).andExpect(jsonPath("$.name").value("In review"));
        // Too long, a line feed, a line separator, and what nobody sees: right to left, zero-width space, byte order mark;
        // and a name that shows nothing.
        for (String wrong : List.of("x".repeat(61), "In\\nreview", "In\\u2028review", "In \\u202Eweiver", "In\\u200B review",
                "In\\uFEFF review", "\\u200D", "\\u00A0\\u200C\\u00A0")) {
            rename("in_review", wrong).andExpect(status().isBadRequest());
        }
        call(post(STATUSES), "{\"code\":\"qa\",\"name\":\"" + "x".repeat(61) + "\",\"category\":\"in_progress\"}", 400);
        assertThat(labels("en")).containsEntry("in_review", "In review").doesNotContainKey("qa");
        // 60 characters, also of two code units each; the joiners that some scripts and emoji need.
        for (String right : List.of("x".repeat(60), "\uD83D\uDC1E".repeat(60), "Check \uD83D\uDC69\u200D\uD83D\uDCBB",
                "\u0645\u06CC\u200C\u0634\u0648\u062F")) {
            rename("in_review", right).andExpect(status().isOk()).andExpect(jsonPath("$.name").value(right));
            assertThat(labels("en")).containsEntry("in_review", right);
        }
    }

    @Test
    void aNameThatAnotherStatusShowsIsTaken() throws Exception {
        call(post(STATUSES), "{\"code\":\"in_review\",\"name\":\"In review\",\"category\":\"in_progress\"}", 201);
        call(post(STATUSES), "{\"code\":\"qa\",\"category\":\"in_progress\"}", 201);
        // The name of another status, a built-in text in either language, the code of a status without a name.
        for (String taken : List.of("in REVIEW", "da fare", "Done", "QA")) {
            rename(taken.equals("QA") ? "in_review" : "qa", taken).andExpect(status().isConflict());
        }
        call(post(STATUSES), "{\"code\":\"waiting\",\"name\":\"In Review\",\"category\":\"in_progress\"}", 409);
        assertThat(labels("en")).containsEntry("in_review", "In review").containsEntry("qa", "qa").doesNotContainKey("waiting");

        // Its own text is free, and so is a built-in one once its status has another name: then that name stays.
        rename("in_review", "In REVIEW").andExpect(status().isOk());
        rename("done", "Closed").andExpect(status().isOk());
        rename("qa", "Done").andExpect(status().isOk());
        rename("done", "").andExpect(status().isConflict());
        assertThat(labels("en")).containsEntry("done", "Closed").containsEntry("qa", "Done");
        // A status without a name whose code is the name of another.
        rename("qa", "waiting").andExpect(status().isOk());
        call(post(STATUSES), "{\"code\":\"waiting\",\"category\":\"in_progress\"}", 409);
        assertThat(labels("en")).doesNotContainKey("waiting");
    }

    @Test
    void onlyAnAdminNamesAStatus() throws Exception {
        rename("in_progress", "Doing").andExpect(status().isOk());
        for (int version : List.of(version(), 0)) {
            String body = "{\"name\":\"Mine\",\"version\":" + version + "}";
            mvc.perform(as(put(STATUSES + "/in_progress"), luisa).content(body)).andExpect(status().isForbidden());
            mvc.perform(as(put(STATUSES + "/in_progress"), ugo).content(body)).andExpect(status().isNotFound());
        }
        assertThat(labels("en")).containsEntry("in_progress", "Doing");
    }

    @Test
    void aStatusAddedAgainHasItsNameBack() throws Exception {
        String review = "{\"code\":\"in_review\",\"category\":\"in_progress\"}";
        call(post(STATUSES), "{\"code\":\"in_review\",\"name\":\"In review\",\"category\":\"in_progress\"}", 201);
        call(post(STATUSES + "/in_review/remove"), "{\"moveTo\":\"todo\",\"version\":" + version() + "}", 200);
        mvc.perform(as(post(STATUSES), mario).content(review)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("In review"));
        call(post(STATUSES + "/in_review/remove"), "{\"moveTo\":\"todo\",\"version\":" + version() + "}", 200);
        // Taken in the meantime by another status: it comes back only with another name.
        rename("in_progress", "In review").andExpect(status().isOk());
        call(post(STATUSES), review, 409);
        call(post(STATUSES), "{\"code\":\"in_review\",\"name\":\"Second look\",\"category\":\"in_progress\"}", 201);
        assertThat(labels("en")).containsEntry("in_progress", "In review").containsEntry("in_review", "Second look");
    }

    /** Names a transition, on the version read now; the rest of the transition is sent again, as the editor does. */
    private ResultActions renameTransition(String code, String body) throws Exception {
        return mvc.perform(as(put(TRANSITIONS + "/" + code), mario)
                .content("{" + body + ",\"version\":" + version() + "}"));
    }

    @Test
    void aTransitionHasANameOfItsOwn() throws Exception {
        mvc.perform(as(post(TRANSITIONS), mario).content("{\"code\":\"cancel\",\"name\":\" Give up \",\"to\":\"done\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Give up"))
                .andExpect(jsonPath("$.label").value("Give up"))
                .andExpect(jsonPath("$.fromLabel").isEmpty())
                .andExpect(jsonPath("$.toLabel").value("Done"));
        // Two transitions may have the same name.
        call(post(TRANSITIONS), "{\"code\":\"drop\",\"name\":\"Give up\",\"from\":\"todo\",\"to\":\"done\"}", 201);
        rename("in_progress", "Doing").andExpect(status().isOk());
        mvc.perform(as(get(TRANSITIONS), luisa))
                .andExpect(jsonPath("$[*].label").value(contains("Start", "Finish", "Reopen", "Give up", "Give up")))
                .andExpect(jsonPath("$[0].name").isEmpty())
                .andExpect(jsonPath("$[0].fromLabel").value("To do"))
                .andExpect(jsonPath("$[0].toLabel").value("Doing"));
        mvc.perform(as(get(TRANSITIONS), luisa).header("Accept-Language", "it"))
                .andExpect(jsonPath("$[0].label").value("Inizia"))
                .andExpect(jsonPath("$[0].fromLabel").value("Da fare"))
                .andExpect(jsonPath("$[0].toLabel").value("Doing"));

        String start = ",\"from\":\"todo\",\"to\":\"in_progress\"";
        renameTransition("start", "\"name\":\"Take it\"" + start).andExpect(status().isOk())
                .andExpect(jsonPath("$.label").value("Take it"));
        renameTransition("start", start.substring(1)).andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Take it"));
        for (String wrong : List.of("x".repeat(61), "Take\\nit")) {
            renameTransition("start", "\"name\":\"" + wrong + "\"" + start).andExpect(status().isBadRequest());
        }
        mvc.perform(as(get(TRANSITIONS), luisa)).andExpect(jsonPath("$[0].name").value("Take it"));
        renameTransition("start", "\"name\":\" \"" + start).andExpect(status().isOk())
                .andExpect(jsonPath("$.name").isEmpty())
                .andExpect(jsonPath("$.label").value("Start"));
    }

    @Test
    void theStatusesAreFoundByTheirLabelToo() throws Exception {
        call(post(STATUSES), "{\"code\":\"in_review\",\"name\":\"Under Review\",\"category\":\"in_progress\"}", 201);
        for (String q : List.of("review", "UNDER r", "in_rev")) {
            mvc.perform(as(get(STATUSES).param("q", q), luisa)).andExpect(jsonPath("$[*].code").value(contains("in_review")));
        }
        mvc.perform(as(get(STATUSES).param("q", "corso"), luisa).header("Accept-Language", "it"))
                .andExpect(jsonPath("$[*].code").value(contains("in_progress")));
    }

    @Test
    void aRenameIsInTheLogOfTheProject() throws Exception {
        rename("in_progress", "Doing").andExpect(status().isOk());
        rename("in_progress", "Under way").andExpect(status().isOk());
        renameTransition("start", "\"name\":\"Take it\",\"from\":\"todo\",\"to\":\"in_progress\"").andExpect(status().isOk());
        TestInfrastructure.awaitListeners(jdbc);
        mvc.perform(as(get("/api/projects/ODT/admin-events").param("action", "workflow."), mario))
                .andExpect(jsonPath("$[0].action").value("workflow.transition_changed"))
                .andExpect(jsonPath("$[0].before.name").isEmpty())
                .andExpect(jsonPath("$[0].after.name").value("Take it"))
                .andExpect(jsonPath("$[0].after.fromName").isEmpty())
                .andExpect(jsonPath("$[0].after.toName").value("Under way"))
                .andExpect(jsonPath("$[1].action").value("workflow.status_changed"))
                .andExpect(jsonPath("$[1].before.name").value("Doing"))
                .andExpect(jsonPath("$[1].after.name").value("Under way"));
    }

    @Test
    void theLogOfARemovedStatusNamesItAndWhereItsIssuesWent() throws Exception {
        rename("in_progress", "Doing").andExpect(status().isOk());
        call(post(STATUSES), "{\"code\":\"in_review\",\"name\":\"In review\",\"category\":\"in_progress\"}", 201);
        call(post(STATUSES + "/in_review/remove"), "{\"moveTo\":\"in_progress\",\"version\":" + version() + "}", 200);
        TestInfrastructure.awaitListeners(jdbc);
        mvc.perform(as(get("/api/projects/ODT/admin-events").param("action", "workflow.status_removed"), mario))
                .andExpect(jsonPath("$[0].before.name").value("In review"))
                .andExpect(jsonPath("$[0].after.movedTo").value("in_progress"))
                .andExpect(jsonPath("$[0].after.movedToName").value("Doing"));
    }

    @Test
    void aCodeThatReadsAsAnotherStatusIsRefused() throws Exception {
        // «Fatta» is done in Italian: a code without a name shows itself.
        call(post(STATUSES), "{\"code\":\"fatta\",\"category\":\"done\"}", 409);
        call(post(STATUSES), "{\"code\":\"fatta\",\"name\":\"Shipped\",\"category\":\"done\"}", 201);
    }

    /** A copy of the default workflow without in_progress, and with qa, which the default has not; its path. */
    private String withQa() throws Exception {
        String body = mvc.perform(as(post("/api/projects/ODT/workflows"), mario).content("{\"name\":\"Bugs\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String path = "/api/projects/ODT/workflows/" + JsonPath.<String>read(body, "$.id");
        call(post(path + "/statuses"), "{\"code\":\"qa\",\"category\":\"in_progress\"}", 201);
        call(post(path + "/statuses/in_progress/remove"), "{\"moveTo\":\"qa\",\"version\":" + version(path) + "}", 200);
        return path;
    }

    private int version(String workflow) throws Exception {
        String body = mvc.perform(as(get(workflow), luisa)).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.version");
    }

    private List<String> names() {
        return jdbc.queryForList("SELECT n.code || ' ' || n.name FROM odt_workflow.status_name n "
                + "JOIN odt_project.project p ON p.id = n.project_id WHERE p.project_key = 'ODT'", String.class);
    }

    @Test
    void twoStatusesCannotTakeOneNameAtOnce() throws Exception {
        String bugs = withQa();
        List<Integer> answers = twoAtOnce(
                () -> sent(STATUSES + "/in_progress", "In review", version(), mario),
                () -> sent(bugs + "/statuses/qa", "in review", version(bugs), paola));
        assertThat(answers).containsExactlyInAnyOrder(200, 409);
        assertThat(names()).hasSize(1);
        assertThat(names().getFirst()).isEqualTo(answers.getFirst() == 200 ? "in_progress In review" : "qa in review");
    }

    @Test
    void twoRenamesOnOneVersionCannotBothPass() throws Exception {
        int version = version();
        List<Integer> answers = twoAtOnce(
                () -> sent(STATUSES + "/in_progress", "Doing", version, mario),
                () -> sent(STATUSES + "/done", "Closed", version, paola));
        assertThat(answers).containsExactlyInAnyOrder(200, 412);
        assertThat(names()).containsExactly(answers.getFirst() == 200 ? "in_progress Doing" : "done Closed");
        assertThat(version()).isEqualTo(version + 1);
    }

    private int sent(String status, String name, int version, SessionAuthentication who) throws Exception {
        return mvc.perform(as(put(status), who).content("{\"name\":\"" + name + "\",\"version\":" + version + "}"))
                .andReturn().getResponse().getStatus();
    }

    /**
     * The answers to two changes of two admins, mario and paola, made to overlap on purpose: the lock of the project is
     * held by the test until both requests wait for it, then released.
     */
    private List<Integer> twoAtOnce(Callable<Integer> first, Callable<Integer> second) throws Exception {
        call(post("/api/projects/ODT/members"), "{\"username\":\"paola\",\"role\":\"admin\"}", 200);
        TestInfrastructure.awaitListeners(jdbc);
        UUID project = jdbc.queryForObject("SELECT id FROM odt_project.project WHERE project_key = 'ODT'", UUID.class);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> sent = transactions.execute(status -> {
                workflowRepository.lock(project);
                List<Future<Integer>> both = List.of(pool.submit(first), pool.submit(second));
                awaitWaiting(2);
                return both;
            });
            List<Integer> answers = new ArrayList<>();
            for (Future<Integer> one : sent) {
                answers.add(one.get(30, TimeUnit.SECONDS));
            }
            return answers;
        } finally {
            pool.shutdownNow();
            TestInfrastructure.awaitListeners(jdbc);
        }
    }

    /** Waits until {@code count} sessions wait for the advisory lock that this connection holds; fails after 10 seconds. */
    private void awaitWaiting(int count) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        Integer waiting = 0;
        while (System.nanoTime() < end) {
            waiting = jdbc.queryForObject("""
                    SELECT count(*) FROM pg_locks w JOIN pg_locks g ON g.locktype = 'advisory' AND g.granted
                        AND g.pid = pg_backend_pid() AND w.database = g.database AND w.classid = g.classid
                        AND w.objid = g.objid AND w.objsubid = g.objsubid
                    WHERE w.locktype = 'advisory' AND NOT w.granted""", Integer.class);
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
        throw new AssertionError("Only " + waiting + " of " + count + " requests wait for the lock of the project");
    }
}
