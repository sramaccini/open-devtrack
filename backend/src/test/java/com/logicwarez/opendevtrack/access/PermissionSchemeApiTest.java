/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.access;

import static org.assertj.core.api.Assertions.assertThat;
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
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * Permission schemes (ADR-22): the default one has the sets of the project roles; a scheme that takes the creation of
 * issues from the developers takes it from {@code _perm}, from the API (403) and from {@code /authz/check}; the rules
 * that keep a project usable; a scheme in use, or the default one, is not removed; only the admin of the tenant changes
 * them. A permission given to another role works and is taken back at the next request; the migration of
 * {@code odt.issue.archive} gives it to the admins of the schemes there were. Users in {@code project/users.sql}.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql("/project/users.sql")
class PermissionSchemeApiTest {

    private static final String ORIGIN = "http://localhost:8090";
    private static final String SCHEMES = "/api/permission-schemes";
    private static final String ALL_BUT_ADMIN = "\"odt.issue.browse\",\"odt.issue.create\",\"odt.issue.edit\","
            + "\"odt.issue.transition\",\"odt.issue.comment\",\"odt.issue.attach\",\"odt.sprint.manage\"";

    @Autowired
    WebApplicationContext context;

    @Autowired
    @Qualifier("springSecurityFilterChain")
    Filter security;

    @Autowired
    JdbcTemplate jdbc;

    MockMvc mvc;

    private final SessionAuthentication mario = session("mario", "ALPHA",
            List.of("odt.project.browse", "odt.user.browse", "odt.project.create"));
    private final SessionAuthentication luisa = session("luisa", "ALPHA", List.of("odt.project.browse", "odt.user.browse"));
    private final SessionAuthentication nora = session("nora", "ALPHA", List.of("odt.project.browse", "odt.project.admin"));

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        jdbc.execute("TRUNCATE odt_project.project, odt_access.project_member, odt_access.project_scheme,"
                + " odt_access.permission_scheme, odt_issue.issue, odt_search.issue_doc CASCADE");
        mvc.perform(as(post("/api/projects"), mario).content("{\"key\":\"WEB\",\"name\":\"Web\"}"))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/projects/WEB/members"), mario).content("{\"username\":\"luisa\",\"role\":\"developer\"}"))
                .andExpect(status().isOk());
    }

    private static SessionAuthentication session(String username, String tenant, List<String> permissions) {
        Instant now = Instant.now();
        return new SessionAuthentication(new SessionContext(username, username, username + "@example.org", tenant,
                List.of(new SessionContext.Tenant(tenant, tenant)), List.of(), permissions, now, now.plus(10, ChronoUnit.HOURS)));
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, SessionAuthentication who) {
        return request.with(authentication(who)).with(csrf()).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON);
    }

    private String add(String name) throws Exception {
        String body = mvc.perform(as(post(SCHEMES), nora).content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    private static String scheme(String name, String viewer, String developer, String admin, int version) {
        return "{\"name\":\"" + name + "\",\"viewer\":[" + viewer + "],\"developer\":[" + developer + "],\"admin\":["
                + admin + "],\"version\":" + version + "}";
    }

    @Test
    void aSchemeDecidesWhatARoleGives() throws Exception {
        mvc.perform(as(get(SCHEMES), luisa))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].default").value(true))
                .andExpect(jsonPath("$[0].developer.length()").value(8))
                .andExpect(jsonPath("$[0]._perm.edit").value(false));
        mvc.perform(as(get("/api/projects/WEB"), luisa))
                .andExpect(jsonPath("$.permissionSchemeName").value("Default"))
                .andExpect(jsonPath("$._perm.createIssue").value(true));

        // Developers who do not create issues
        String strict = add("Strict");
        mvc.perform(as(put(SCHEMES + "/" + strict), nora).content(scheme("Strict", "\"odt.issue.browse\"",
                        "\"odt.issue.browse\",\"odt.issue.edit\",\"odt.issue.comment\"",
                        ALL_BUT_ADMIN + ",\"odt.issue.delete\",\"odt.project.edit\",\"odt.member.manage\"", 0)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.developer.length()").value(3));
        mvc.perform(as(put("/api/projects/WEB/permission-scheme"), luisa).content("{\"scheme\":\"" + strict + "\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(as(put("/api/projects/WEB/permission-scheme"), mario).content("{\"scheme\":\"" + strict + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.permissionSchemeName").value("Strict"));

        mvc.perform(as(get("/api/projects/WEB"), luisa)).andExpect(jsonPath("$._perm.createIssue").value(false));
        mvc.perform(as(post("/api/projects/WEB/issues"), luisa).content("{\"summary\":\"Not allowed\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(as(post("/authz/check"), luisa).content("{\"checks\":["
                        + "{\"permission\":\"odt.issue.create\",\"resource\":{\"type\":\"project\",\"id\":\"WEB\"}},"
                        + "{\"permission\":\"odt.issue.edit\",\"resource\":{\"type\":\"project\",\"id\":\"WEB\"}}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[0].allowed").value(false))
                .andExpect(jsonPath("$.results[1].allowed").value(true));

        // In use: not removed; back to the default, it is
        mvc.perform(as(delete(SCHEMES + "/" + strict), nora)).andExpect(status().isConflict());
        String fallback = JsonPath.read(mvc.perform(as(get(SCHEMES), nora)).andReturn().getResponse().getContentAsString(),
                "$[0].id");
        mvc.perform(as(delete(SCHEMES + "/" + fallback), nora)).andExpect(status().isConflict());
        mvc.perform(as(put("/api/projects/WEB/permission-scheme"), mario).content("{\"scheme\":\"" + fallback + "\"}"))
                .andExpect(status().isOk());
        mvc.perform(as(get("/api/projects/WEB"), luisa)).andExpect(jsonPath("$._perm.createIssue").value(true));
        mvc.perform(as(delete(SCHEMES + "/" + strict), nora)).andExpect(status().isNoContent());
    }

    /** {@code odt.issue.archive} (ADR-39) is of the admins in the default scheme; another scheme may give it to others. */
    @Test
    void anotherRoleArchivesOnlyWhileItsSchemeSaysSo() throws Exception {
        mvc.perform(as(get(SCHEMES), nora))
                .andExpect(jsonPath("$[0].admin[?(@ == 'odt.issue.archive')]").value("odt.issue.archive"))
                .andExpect(jsonPath("$[0].developer[?(@ == 'odt.issue.archive')]").isEmpty())
                .andExpect(jsonPath("$[0].viewer[?(@ == 'odt.issue.archive')]").isEmpty());
        mvc.perform(as(post("/api/projects/WEB/issues"), luisa).content("{\"summary\":\"Old page\"}"))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/issues/WEB-1/archive"), luisa).content("{\"version\":" + issueVersion() + "}"))
                .andExpect(status().isForbidden());

        String id = add("Tidy");
        String admin = "\"odt.issue.browse\",\"odt.project.edit\",\"odt.member.manage\"";
        String developer = "\"odt.issue.browse\",\"odt.issue.create\"";
        mvc.perform(as(put(SCHEMES + "/" + id), nora).content(scheme("Tidy", "\"odt.issue.browse\"",
                        developer + ",\"odt.issue.archive\"", admin, 0)))
                .andExpect(status().isOk());
        mvc.perform(as(put("/api/projects/WEB/permission-scheme"), mario).content("{\"scheme\":\"" + id + "\"}"))
                .andExpect(status().isOk());
        mvc.perform(as(get("/api/issues/WEB-1"), luisa)).andExpect(jsonPath("$._perm.archive").value(true));
        mvc.perform(as(post("/api/issues/WEB-1/archive"), luisa).content("{\"version\":" + issueVersion() + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.archived").value(true));

        mvc.perform(as(put(SCHEMES + "/" + id), nora).content(scheme("Tidy", "\"odt.issue.browse\"", developer, admin, 1)))
                .andExpect(status().isOk());
        mvc.perform(as(get("/api/issues/WEB-1"), luisa)).andExpect(jsonPath("$._perm.restore").value(false));
        mvc.perform(as(post("/api/issues/WEB-1/restore"), luisa).content("{\"version\":" + issueVersion() + "}"))
                .andExpect(status().isForbidden());
        TestInfrastructure.awaitListeners(jdbc);
    }

    private int issueVersion() throws Exception {
        return JsonPath.read(mvc.perform(as(get("/api/issues/WEB-1"), mario)).andReturn().getResponse().getContentAsString(),
                "$.version");
    }

    @Test
    void theMigrationGivesTheArchiveToTheAdminsOfTheSchemesThereWere() throws Exception {
        String before = add("Before");
        String already = add("Already");
        jdbc.update("UPDATE odt_access.permission_scheme SET admin = array_remove(admin, 'odt.issue.archive') "
                + "WHERE name = 'Before'");
        String sql = new ClassPathResource("db/odt/access/V72__archive_permission.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        Map<String, Object> viewerAndDeveloper = others(before);
        String adminAlready = admins(already);

        jdbc.execute(sql);

        assertThat(admins(before).split(",")).containsOnlyOnce("odt.issue.archive")
                .contains("odt.issue.browse", "odt.project.edit", "odt.member.manage");
        assertThat(others(before)).isEqualTo(viewerAndDeveloper);
        assertThat(admins(already)).isEqualTo(adminAlready);
    }

    private String admins(String id) {
        return jdbc.queryForObject("SELECT array_to_string(admin, ',') FROM odt_access.permission_scheme WHERE id = ?::uuid",
                String.class, id);
    }

    private Map<String, Object> others(String id) {
        return jdbc.queryForMap("SELECT array_to_string(viewer, ',') AS viewer, array_to_string(developer, ',') AS developer "
                + "FROM odt_access.permission_scheme WHERE id = ?::uuid", id);
    }

    @Test
    void theRulesKeepAProjectUsable() throws Exception {
        String id = add("Loose");
        String admin = "\"odt.issue.browse\",\"odt.project.edit\",\"odt.member.manage\"";
        mvc.perform(as(put(SCHEMES + "/" + id), nora).content(scheme("Loose", "", "\"odt.issue.browse\"", admin, 0)))
                .andExpect(status().isBadRequest());
        mvc.perform(as(put(SCHEMES + "/" + id), nora).content(scheme("Loose", "\"odt.issue.browse\"", "\"odt.issue.browse\"",
                        "\"odt.issue.browse\",\"odt.project.edit\"", 0)))
                .andExpect(status().isBadRequest());
        mvc.perform(as(put(SCHEMES + "/" + id), nora).content(scheme("Loose", "\"odt.issue.browse\",\"odt.project.create\"",
                        "\"odt.issue.browse\"", admin, 0)))
                .andExpect(status().isBadRequest());
        mvc.perform(as(put(SCHEMES + "/" + id), nora).content(scheme("Loose", "\"odt.issue.browse\"", "\"odt.issue.browse\"",
                        admin, 0)))
                .andExpect(status().isOk());
        mvc.perform(as(put(SCHEMES + "/" + id), nora).content(scheme("Loose", "\"odt.issue.browse\"", "\"odt.issue.browse\"",
                        admin, 0)))
                .andExpect(status().isPreconditionFailed());
        mvc.perform(as(post(SCHEMES), nora).content("{\"name\":\"loose\"}")).andExpect(status().isConflict());

        // Only the admin of the tenant changes them
        mvc.perform(as(post(SCHEMES), mario).content("{\"name\":\"Mine\"}")).andExpect(status().isForbidden());
        mvc.perform(as(delete(SCHEMES + "/" + id), mario)).andExpect(status().isForbidden());
        mvc.perform(as(get(SCHEMES + "/" + id), session("ugo", "BETA", List.of("odt.project.browse"))))
                .andExpect(status().isNotFound());
    }
}
