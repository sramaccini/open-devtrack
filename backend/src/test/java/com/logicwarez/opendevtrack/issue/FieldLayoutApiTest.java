/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.issue;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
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
import jakarta.servlet.Filter;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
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
 * The field layouts per issue type (ADR-32). Users of {@code project/users.sql}: mario admin of ODT, luisa developer,
 * paola viewer, ugo of another tenant.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql("/project/users.sql")
class FieldLayoutApiTest {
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
        jdbc.execute("TRUNCATE odt_project.project, odt_access.project_member, odt_issue.issue, odt_issue.field_definition, "
                + "odt_issue.field_layout, odt_audit.issue_change, odt_audit.admin_event CASCADE");
        mvc.perform(as(post("/api/projects"), mario).content("{\"key\":\"ODT\",\"name\":\"OpenDevTrack\"}"))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/projects/ODT/members"), mario).content("{\"username\":\"luisa\",\"role\":\"developer\"}"))
                .andExpect(status().isOk());
        mvc.perform(as(post("/api/projects/ODT/members"), mario).content("{\"username\":\"paola\",\"role\":\"viewer\"}"))
                .andExpect(status().isOk());
        define("{\"key\":\"customer\",\"label\":\"Customer\",\"type\":\"text\",\"requiredIf\":\"issue.type == 'bug'\"}", 201);
        define("{\"key\":\"severity\",\"label\":\"Severity\",\"type\":\"select\",\"options\":\"low: Low\\nhigh: High\"}", 201);
        define("{\"key\":\"reviewer\",\"label\":\"Reviewer\",\"type\":\"user\"}", 201);
        define("{\"key\":\"points\",\"label\":\"Points\",\"type\":\"number\"}", 201);
        define("{\"key\":\"due\",\"label\":\"Due\",\"type\":\"date\"}", 201);
        define("{\"key\":\"platforms\",\"label\":\"Platforms\",\"type\":\"multiselect\",\"options\":\"web\\nandroid\"}", 201);
    }

    private void define(String body, int expected) throws Exception {
        mvc.perform(as(post("/api/projects/ODT/field-definitions"), mario).content(body)).andExpect(status().is(expected));
    }

    private void issue(String body, int expected) throws Exception {
        mvc.perform(as(post("/api/projects/ODT/issues"), luisa).content(body)).andExpect(status().is(expected));
    }

    private static final String TEMPLATE = "## Steps to reproduce\n\n## Expected\n\n## Actual";

    private void layout(String type, String body, int expected) throws Exception {
        mvc.perform(as(put("/api/projects/ODT/layouts/" + type), mario).content(body))
                .andExpect(status().is(expected));
    }

    /** A bug requires the due date, hides the labels, shows severity before customer and starts from a template. */
    private void bugLayout() throws Exception {
        layout("bug", """
                {"hidden":["labels"],"required":["dueOn","points"],"allCustom":false,"custom":["severity","customer"],
                 "template":"%s","version":0}""".formatted(TEMPLATE.replace("\n", "\\n")), 200);
    }

    @Test
    void everyTypeHasALayoutAndOnlyTheAdminsChangeThem() throws Exception {
        mvc.perform(as(get("/api/projects/ODT/layouts"), paola))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].type").value(contains("task", "bug", "story", "epic", "subtask")))
                .andExpect(jsonPath("$[0].allCustom").value(true))
                .andExpect(jsonPath("$[0].version").value(0))
                .andExpect(jsonPath("$[0]._perm.edit").value(false));
        mvc.perform(as(get("/api/projects/ODT/layouts"), ugo)).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/projects/ODT/layouts/feature"), paola)).andExpect(status().isNotFound());
        mvc.perform(as(put("/api/projects/ODT/layouts/bug"), luisa).content("{\"version\":0}"))
                .andExpect(status().isForbidden());
        layout("bug", "{\"hidden\":[\"summary\"],\"version\":0}", 400);
        layout("bug", "{\"hidden\":[\"dueOn\"],\"required\":[\"dueOn\"],\"version\":0}", 400);
        layout("subtask", "{\"required\":[\"points\"],\"version\":0}", 400);
        layout("bug", "{\"allCustom\":false,\"custom\":[\"colour\"],\"version\":0}", 400);
        layout("bug", "{\"template\":\"" + "x".repeat(10_001) + "\",\"version\":0}", 400);
        layout("bug", "{\"version\":3}", 412);
        bugLayout();
        // The fields in the order of the page, whatever the order given; the version moved on.
        mvc.perform(as(get("/api/projects/ODT/layouts/bug"), paola))
                .andExpect(jsonPath("$.hidden").value(contains("labels")))
                .andExpect(jsonPath("$.required").value(contains("dueOn", "points")))
                .andExpect(jsonPath("$.allCustom").value(false))
                .andExpect(jsonPath("$.custom").value(contains("severity", "customer")))
                .andExpect(jsonPath("$.template").value(TEMPLATE));
        layout("bug", "{\"version\":0}", 412);
        TestInfrastructure.awaitListeners(jdbc);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_audit.admin_event WHERE action = "
                + "'customfield.layout_changed' AND target = 'bug'", Integer.class)).isEqualTo(1);
        // The custom fields of a new bug in the order of its layout; those of a task are all of the project.
        mvc.perform(as(get("/api/projects/ODT/fields").param("type", "bug"), luisa))
                .andExpect(jsonPath("$[*].key").value(contains("severity", "customer")));
        mvc.perform(as(get("/api/projects/ODT/fields").param("type", "task"), luisa))
                .andExpect(jsonPath("$[*].key").value(contains("customer", "severity", "reviewer", "points", "due",
                        "platforms")));
    }

    @Test
    void theRequiredFieldsOfTheTypeAreChecked() throws Exception {
        bugLayout();
        mvc.perform(as(post("/api/projects/ODT/issues"), luisa).content("""
                        {"summary":"Login fails","type":"bug","custom":{"customer":"ACME"}}"""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("/dueOn"))
                .andExpect(jsonPath("$.errors[0].code").value("fieldRequired"));
        // A hidden field is only hidden: its value is kept.
        issue("""
                {"summary":"Login fails","type":"bug","dueOn":"2026-12-01","labels":["auth"],
                 "custom":{"customer":"ACME"}}""", 201);
        mvc.perform(as(get("/api/issues/ODT-1"), paola))
                .andExpect(jsonPath("$.labels").value(contains("auth")))
                .andExpect(jsonPath("$.description").value(TEMPLATE))
                .andExpect(jsonPath("$.layout.hidden").value(contains("labels")))
                .andExpect(jsonPath("$.layout.required").value(contains("dueOn", "points")))
                .andExpect(jsonPath("$.layout.template").value(TEMPLATE));
        mvc.perform(as(get("/api/issues/ODT-1/fields"), paola))
                .andExpect(jsonPath("$[*].key").value(contains("severity", "customer")));
        // Clearing a required field is refused, on the field.
        mvc.perform(as(patch("/api/issues/ODT-1"), luisa).content("{\"dueOn\":null,\"version\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("/dueOn"));
        // The story points are kept by Planning, which refuses to clear them on a bug.
        mvc.perform(as(put("/api/issues/ODT-1/plan"), luisa).content("{\"points\":3}"))
                .andExpect(status().isOk());
        mvc.perform(as(put("/api/issues/ODT-1/plan"), luisa).content("{\"points\":null}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("/points"));
        // A task becoming a bug needs what a bug requires.
        issue("{\"summary\":\"Export\",\"description\":\"As it is\"}", 201);
        mvc.perform(as(patch("/api/issues/ODT-2"), luisa).content("""
                        {"type":"bug","custom":{"customer":"ACME"},"version":0}"""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("/dueOn"));
        mvc.perform(as(patch("/api/issues/ODT-2"), luisa).content("""
                        {"type":"bug","dueOn":"2026-12-01","custom":{"customer":"ACME"},"version":0}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.description").value("As it is"));
        // A type without a layout shows everything and requires nothing more.
        issue("{\"summary\":\"Docs\",\"type\":\"story\"}", 201);
        mvc.perform(as(get("/api/issues/ODT-3"), paola))
                .andExpect(jsonPath("$.description").doesNotExist())
                .andExpect(jsonPath("$.layout.hidden").isEmpty());
    }
}
