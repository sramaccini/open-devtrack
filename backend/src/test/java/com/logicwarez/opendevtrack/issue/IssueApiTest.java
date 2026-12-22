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

import com.logicwarez.authz.session.SessionAuthentication;
import com.logicwarez.authz.session.SessionContext;
import com.logicwarez.opendevtrack.TestInfrastructure;
import jakarta.persistence.EntityManagerFactory;
import jakarta.servlet.Filter;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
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
import org.springframework.web.context.WebApplicationContext;

/**
 * Issues over HTTP (users in {@code project/users.sql}): mario creates the project ODT and is its admin, luisa is a
 * developer, paola a viewer; ugo is in another tenant.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql("/project/users.sql")
class IssueApiTest {

    private static final String ORIGIN = "http://localhost:8090";
    private static final List<String> MEMBER = List.of("odt.project.browse", "odt.user.browse");
    private static final List<String> CREATOR = List.of("odt.project.browse", "odt.user.browse", "odt.project.create");
    /**
     * The history of the issues of this class: setUp empties the issues, not the history the other classes leave behind.
     */
    private static final String HISTORY = "odt_audit.issue_change JOIN odt_issue.issue ON issue.id = issue_change.issue_id";

    @Autowired
    WebApplicationContext context;

    @Autowired
    @Qualifier("springSecurityFilterChain")
    Filter security;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    EntityManagerFactory entities;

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
        jdbc.execute("TRUNCATE odt_project.project, odt_access.project_member, odt_issue.issue CASCADE");
        mvc.perform(as(post("/api/projects"), mario).content("{\"key\":\"ODT\",\"name\":\"OpenDevTrack\"}"))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/projects/ODT/members"), mario).content("{\"username\":\"luisa\",\"role\":\"developer\"}"))
                .andExpect(status().isOk());
        mvc.perform(as(post("/api/projects/ODT/members"), mario).content("{\"username\":\"paola\",\"role\":\"viewer\"}"))
                .andExpect(status().isOk());
    }

    /** How many times the names of the statuses are read while the request runs. */
    private long readsOfTheNames(MockHttpServletRequestBuilder request) throws Exception {
        Statistics statistics = entities.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        statistics.setStatisticsEnabled(true);
        try {
            mvc.perform(request).andExpect(status().isOk());
            return Arrays.stream(statistics.getQueries()).filter(q -> q.contains("StatusNameEntity"))
                    .mapToLong(q -> statistics.getQueryStatistics(q).getExecutionCount()).sum();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    private void createFirst() throws Exception {
        mvc.perform(as(post("/api/projects/ODT/issues"), luisa).content("""
                        {"type":"bug","summary":" Login fails ","description":"With **two** tenants",
                         "priority":"high","assignee":"luisa","labels":["Auth","auth","ui"]}"""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.key").value("ODT-1"))
                .andExpect(jsonPath("$.summary").value("Login fails"))
                .andExpect(jsonPath("$.status").value("todo"))
                .andExpect(jsonPath("$.reporter").value("luisa"))
                .andExpect(jsonPath("$.labels.length()").value(2))
                .andExpect(jsonPath("$.labels[0]").value("auth"))
                .andExpect(jsonPath("$._perm.edit").value(true))
                .andExpect(jsonPath("$._perm.delete").value(false));
    }

    @Test
    void aDeveloperCreatesAndTheIssuesAreNumbered() throws Exception {
        createFirst();
        mvc.perform(as(post("/api/projects/ODT/issues"), mario).content("{\"summary\":\"Board\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.key").value("ODT-2"))
                .andExpect(jsonPath("$.type").value("task"))
                .andExpect(jsonPath("$.priority").value("medium"));
        mvc.perform(as(get("/api/projects/ODT/issues"), paola))
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].key").value("ODT-2"));
        mvc.perform(as(get("/api/projects/ODT/issues").param("assignee", "me"), luisa))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].key").value("ODT-1"));
        mvc.perform(as(get("/api/projects/ODT/issues").param("q", "LOGIN").param("status", "todo"), luisa))
                .andExpect(jsonPath("$.length()").value(1));
        mvc.perform(as(get("/api/issues/ODT-1"), paola))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.description").value("With **two** tenants"))
                .andExpect(jsonPath("$._perm.edit").value(false));
    }

    @Test
    void theStatusComesWithWhatToShow() throws Exception {
        mvc.perform(as(post("/api/projects/ODT/issues"), luisa).header("Accept-Language", "it").content("{\"summary\":\"Board\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("todo"))
                .andExpect(jsonPath("$.statusLabel").value("Da fare"));
        mvc.perform(as(get("/api/issues/ODT-1"), paola).header("Accept-Language", "en"))
                .andExpect(jsonPath("$.statusLabel").value("To do"));
        mvc.perform(as(put("/api/projects/ODT/workflow/statuses/todo"), mario).content("{\"name\":\"Backlog\",\"version\":0}"))
                .andExpect(status().isOk());
        mvc.perform(as(patch("/api/issues/ODT-1"), luisa).header("Accept-Language", "it").content("{\"summary\":\"Boards\",\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("todo"))
                .andExpect(jsonPath("$.statusLabel").value("Backlog"));
        mvc.perform(as(get("/api/projects/ODT/issues"), paola))
                .andExpect(jsonPath("$[0].status").value("todo"))
                .andExpect(jsonPath("$[0].statusLabel").value("Backlog"));
        // The answer of a transition has the text of the new status.
        mvc.perform(as(post("/api/issues/ODT-1/transitions"), luisa).header("Accept-Language", "it")
                        .content("{\"transition\":\"start\",\"version\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("in_progress"))
                .andExpect(jsonPath("$.statusLabel").value("In corso"));
    }

    @Test
    void aListReadsTheNamesOnce() throws Exception {
        for (int rows : List.of(2, 6)) {
            while (jdbc.queryForObject("SELECT count(*) FROM odt_issue.issue", Integer.class) < rows) {
                mvc.perform(as(post("/api/projects/ODT/issues"), luisa).content("{\"summary\":\"One more\"}"))
                        .andExpect(status().isCreated());
            }
            assertThat(readsOfTheNames(as(get("/api/projects/ODT/issues"), luisa))).as("%s issues", rows).isEqualTo(1);
        }
    }

    @Test
    void theRoleInTheProjectDecides() throws Exception {
        createFirst();
        // A viewer neither creates nor edits; a developer does not delete.
        mvc.perform(as(post("/api/projects/ODT/issues"), paola).content("{\"summary\":\"Mine\"}")).andExpect(status().isForbidden());
        mvc.perform(as(put("/api/issues/ODT-1"), paola).content("{\"summary\":\"Mine\",\"version\":0}"))
                .andExpect(status().isForbidden());
        mvc.perform(as(delete("/api/issues/ODT-1"), luisa)).andExpect(status().isForbidden());
        // A user of the tenant who is not a member sees the project but not its issues.
        mvc.perform(as(delete("/api/projects/ODT/members/paola"), mario)).andExpect(status().isNoContent());
        mvc.perform(as(get("/api/projects/ODT/issues"), paola)).andExpect(status().isForbidden());
        mvc.perform(as(get("/api/issues/ODT-1"), paola)).andExpect(status().isForbidden());
        // The admin deletes.
        mvc.perform(as(delete("/api/issues/ODT-1"), mario)).andExpect(status().isNoContent());
        mvc.perform(as(get("/api/issues/ODT-1"), mario)).andExpect(status().isNotFound());
    }

    @Test
    void theLabelsUsedAreSuggested() throws Exception {
        createFirst();
        mvc.perform(as(post("/api/projects/ODT/issues"), luisa).content("{\"summary\":\"Board\",\"labels\":[\"ui\",\"backlog\"]}"))
                .andExpect(status().isCreated());
        mvc.perform(as(get("/api/projects/ODT/issues"), paola))
                .andExpect(jsonPath("$[0].labels[0]").value("ui"))
                .andExpect(jsonPath("$[1].labels[0]").value("auth"));
        // Each label once, in order; q is a prefix, in any case.
        mvc.perform(as(get("/api/projects/ODT/labels"), paola))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].name").value("auth"))
                .andExpect(jsonPath("$[1].name").value("backlog"))
                .andExpect(jsonPath("$[2].name").value("ui"));
        mvc.perform(as(get("/api/projects/ODT/labels").param("q", "B"), paola))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("backlog"));
        mvc.perform(as(get("/api/projects/ODT/labels").param("q", "%"), paola)).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(as(get("/api/projects/ODT/labels"), ugo)).andExpect(status().isNotFound());
    }

    @Test
    void anotherTenantDoesNotSeeTheIssues() throws Exception {
        createFirst();
        mvc.perform(as(get("/api/issues/ODT-1"), ugo)).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/projects/ODT/issues"), ugo)).andExpect(status().isNotFound());
        mvc.perform(as(post("/api/projects/ODT/issues"), ugo).content("{\"summary\":\"Here\"}")).andExpect(status().isNotFound());
        mvc.perform(as(delete("/api/issues/ODT-1"), ugo)).andExpect(status().isNotFound());
    }

    @Test
    void fieldsAreChecked() throws Exception {
        mvc.perform(as(post("/api/projects/ODT/issues"), luisa).content("{\"summary\":\" \"}")).andExpect(status().isBadRequest());
        mvc.perform(as(post("/api/projects/ODT/issues"), luisa).content("{\"summary\":\"A\",\"type\":\"chore\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(post("/api/projects/ODT/issues"), luisa).content("{\"summary\":\"A\",\"priority\":\"urgent\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(post("/api/projects/ODT/issues"), luisa).content("{\"summary\":\"A\",\"assignee\":\"ugo\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(post("/api/projects/ODT/issues"), luisa).content("{\"summary\":\"A\",\"labels\":[\"two words\"]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(get("/api/issues/odt-1"), luisa)).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/issues/ODT-0"), luisa)).andExpect(status().isNotFound());
    }

    @Test
    void anOldVersionIsRefused() throws Exception {
        createFirst();
        mvc.perform(as(put("/api/issues/ODT-1"), luisa).content("""
                        {"type":"bug","summary":"Login fails with two tenants","priority":"highest","assignee":"mario",
                         "labels":["auth"],"version":0}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assignee").value("mario"))
                .andExpect(jsonPath("$.priority").value("highest"))
                .andExpect(jsonPath("$.version").value(1));
        mvc.perform(as(put("/api/issues/ODT-1"), mario).content("{\"summary\":\"Stale\",\"version\":0}"))
                .andExpect(status().isPreconditionFailed());
        mvc.perform(as(put("/api/issues/ODT-1"), mario).content("{\"summary\":\"No version\"}"))
                .andExpect(status().isPreconditionFailed());
    }

    @Test
    void aCloneIsACopyLinkedToTheOriginal() throws Exception {
        createFirst();
        // The fields of the original, «CLONE - » before the summary, the user as reporter, linked as a clone.
        mvc.perform(as(post("/api/issues/ODT-1/clone"), mario))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.key").value("ODT-2"))
                .andExpect(jsonPath("$.summary").value("CLONE - Login fails"))
                .andExpect(jsonPath("$.type").value("bug"))
                .andExpect(jsonPath("$.priority").value("high"))
                .andExpect(jsonPath("$.assignee").value("luisa"))
                .andExpect(jsonPath("$.description").value("With **two** tenants"))
                .andExpect(jsonPath("$.labels.length()").value(2))
                .andExpect(jsonPath("$.reporter").value("mario"))
                .andExpect(jsonPath("$._perm.clone").value(true))
                .andExpect(jsonPath("$.status").value("todo"));
        mvc.perform(as(get("/api/issues/ODT-2/links"), luisa))
                .andExpect(jsonPath("$[0].relation").value("clones"))
                .andExpect(jsonPath("$[0].key").value("ODT-1"));
        mvc.perform(as(get("/api/issues/ODT-1/links"), luisa))
                .andExpect(jsonPath("$[0].relation").value("cloned_by"))
                .andExpect(jsonPath("$[0].key").value("ODT-2"));
        // A summary of its own, checked as any summary.
        mvc.perform(as(post("/api/issues/ODT-1/clone"), luisa).content("{\"summary\":\"Login fails on Safari\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.summary").value("Login fails on Safari"));
        mvc.perform(as(post("/api/issues/ODT-1/clone"), luisa).content("{\"summary\":\" \"}"))
                .andExpect(status().isBadRequest());
        // A viewer does not create issues; one not seen is not found.
        mvc.perform(as(post("/api/issues/ODT-1/clone"), paola)).andExpect(status().isForbidden());
        mvc.perform(as(post("/api/issues/ODT-9/clone"), luisa)).andExpect(status().isNotFound());
        assertThat(IssueController.cloneSummary("x".repeat(255))).hasSize(255).startsWith("CLONE - ");
    }

    @Test
    void aPatchChangesOnlyTheFieldsItNames() throws Exception {
        createFirst();
        // One field: the others keep their values, as when a field of the page is saved on its own.
        mvc.perform(as(patch("/api/issues/ODT-1"), luisa).content("{\"priority\":\"low\",\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priority").value("low"))
                .andExpect(jsonPath("$.summary").value("Login fails"))
                .andExpect(jsonPath("$.description").value("With **two** tenants"))
                .andExpect(jsonPath("$.assignee").value("luisa"))
                .andExpect(jsonPath("$.labels.length()").value(2))
                .andExpect(jsonPath("$.version").value(1));
        // Null clears a field that may be empty; the same checks as the full change.
        mvc.perform(as(patch("/api/issues/ODT-1"), luisa).content("{\"assignee\":null,\"labels\":null,\"version\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assignee").doesNotExist())
                .andExpect(jsonPath("$.labels.length()").value(0))
                .andExpect(jsonPath("$.type").value("bug"));
        mvc.perform(as(patch("/api/issues/ODT-1"), luisa).content("{\"summary\":\" \",\"version\":2}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(patch("/api/issues/ODT-1"), luisa).content("{\"type\":null,\"version\":2}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("The type is required"));
        mvc.perform(as(patch("/api/issues/ODT-1"), luisa).content("{\"status\":\"done\",\"version\":2}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(patch("/api/issues/ODT-1"), luisa).content("{\"labels\":\"ui\",\"version\":2}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(patch("/api/issues/ODT-1"), luisa).content("{\"reviewer\":\"ugo\",\"version\":2}"))
                .andExpect(status().isBadRequest());
        // From an older version, or without one: someone saved it in the meantime.
        mvc.perform(as(patch("/api/issues/ODT-1"), mario).content("{\"priority\":\"high\",\"version\":1}"))
                .andExpect(status().isPreconditionFailed());
        mvc.perform(as(patch("/api/issues/ODT-1"), mario).content("{\"priority\":\"high\"}"))
                .andExpect(status().isPreconditionFailed());
        // A viewer does not change issues; one that does not exist is not found.
        mvc.perform(as(patch("/api/issues/ODT-1"), paola).content("{\"priority\":\"high\",\"version\":2}"))
                .andExpect(status().isForbidden());
        mvc.perform(as(patch("/api/issues/ODT-9"), luisa).content("{\"priority\":\"high\",\"version\":0}"))
                .andExpect(status().isNotFound());
        // Only what changed goes in the history.
        TestInfrastructure.awaitListeners(jdbc);
        assertThat(jdbc.queryForList("SELECT field FROM " + HISTORY + " WHERE old_value IS NOT NULL"
                + " ORDER BY field",
                String.class)).contains("assignee", "labels", "priority").doesNotContain("summary", "description", "type");
    }

    @Test
    void anAdminChangesTheReporterToAMember() throws Exception {
        createFirst();
        // A developer edits the issue but not its reporter, as in Jira (Modify Reporter is for the admins).
        mvc.perform(as(get("/api/issues/ODT-1"), luisa)).andExpect(jsonPath("$._perm.reporter").value(false));
        mvc.perform(as(patch("/api/issues/ODT-1"), luisa).content("{\"reporter\":\"paola\",\"version\":0}"))
                .andExpect(status().isForbidden());
        mvc.perform(as(get("/api/issues/ODT-1"), mario)).andExpect(jsonPath("$._perm.reporter").value(true));
        mvc.perform(as(patch("/api/issues/ODT-1"), mario).content("{\"reporter\":\"ugo\",\"version\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("The reporter must be a member of the project"));
        mvc.perform(as(patch("/api/issues/ODT-1"), mario).content("{\"reporter\":null,\"version\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("The reporter is required"));
        mvc.perform(as(patch("/api/issues/ODT-1"), mario).content("{\"reporter\":\" paola \",\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reporter").value("paola"))
                .andExpect(jsonPath("$.assignee").value("luisa"))
                .andExpect(jsonPath("$.version").value(1));
        // The same reporter again is no change; the new one watches the issue, and the change is in the history.
        mvc.perform(as(patch("/api/issues/ODT-1"), mario).content("{\"reporter\":\"paola\",\"version\":1}"))
                .andExpect(jsonPath("$.version").value(1));
        mvc.perform(as(get("/api/issues/ODT-1/watchers"), mario))
                .andExpect(jsonPath("$[*].username").value(org.hamcrest.Matchers.hasItem("paola")));
        TestInfrastructure.awaitListeners(jdbc);
        assertThat(jdbc.queryForList("SELECT old_value || '>' || new_value FROM " + HISTORY
                + " WHERE field = 'reporter'", String.class)).containsExactly("luisa>paola");
    }

    @Test
    void aDueDateAndAReviewer() throws Exception {
        String yesterday = LocalDate.now(ZoneOffset.UTC).minusDays(1).toString();
        mvc.perform(as(post("/api/projects/ODT/issues"), luisa).content("""
                        {"summary":"Release notes","assignee":"luisa","reviewer":"mario","dueOn":"%s"}""".formatted(yesterday)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.dueOn").value(yesterday))
                .andExpect(jsonPath("$.reviewer").value("mario"));
        // The reviewer watches the issue, as the assignee does; the list marks it past its due date.
        TestInfrastructure.awaitListeners(jdbc);
        assertThat(jdbc.queryForList("SELECT username FROM odt_issue.watcher ORDER BY username", String.class))
                .containsExactly("luisa", "mario");
        mvc.perform(as(get("/api/projects/ODT/issues"), paola))
                .andExpect(jsonPath("$[0].dueOn").value(yesterday))
                .andExpect(jsonPath("$[0].overdue").value("overdue"));
        // A member, not the assignee; a day as YYYY-MM-DD.
        mvc.perform(as(put("/api/issues/ODT-1"), luisa).content("{\"summary\":\"R\",\"reviewer\":\"ugo\",\"version\":0}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(put("/api/issues/ODT-1"), luisa)
                        .content("{\"summary\":\"R\",\"assignee\":\"luisa\",\"reviewer\":\"luisa\",\"version\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("The reviewer cannot be the assignee"));
        mvc.perform(as(put("/api/issues/ODT-1"), luisa).content("{\"summary\":\"R\",\"dueOn\":\"tomorrow\",\"version\":0}"))
                .andExpect(status().isBadRequest());
        // Cleared: no longer overdue, and the changes are in the history.
        mvc.perform(as(put("/api/issues/ODT-1"), luisa).content("""
                        {"summary":"Release notes","assignee":"luisa","reviewer":"paola","version":0}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dueOn").doesNotExist());
        mvc.perform(as(get("/api/projects/ODT/issues"), paola))
                .andExpect(jsonPath("$[0].overdue").doesNotExist());
        TestInfrastructure.awaitListeners(jdbc);
        assertThat(jdbc.queryForList("SELECT field FROM " + HISTORY + " WHERE new_value IS NULL OR field = 'reviewer'"
                + " ORDER BY field", String.class)).contains("due", "reviewer");
    }

    @Test
    void aStartDateNeverAfterTheDueDate() throws Exception {
        mvc.perform(as(post("/api/projects/ODT/issues"), luisa).content("""
                        {"summary":"Release notes","startOn":"2026-12-01","dueOn":"2026-12-10"}"""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.startOn").value("2026-12-01"));
        mvc.perform(as(patch("/api/issues/ODT-1"), luisa).content("{\"startOn\":\"2026-12-11\",\"version\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("The start date cannot be after the due date"));
        mvc.perform(as(patch("/api/issues/ODT-1"), luisa).content("{\"startOn\":\"soon\",\"version\":0}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(patch("/api/issues/ODT-1"), luisa).content("{\"startOn\":\"2026-12-05\",\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.startOn").value("2026-12-05"))
                .andExpect(jsonPath("$.dueOn").value("2026-12-10"));
        TestInfrastructure.awaitListeners(jdbc);
        assertThat(jdbc.queryForList("SELECT old_value || '>' || new_value FROM " + HISTORY
                + " WHERE field = 'start' AND old_value IS NOT NULL", String.class))
                .containsExactly("2026-12-01>2026-12-05");
    }
}
