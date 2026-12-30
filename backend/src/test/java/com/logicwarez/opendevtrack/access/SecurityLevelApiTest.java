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
import java.util.function.BooleanSupplier;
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
 * The security levels of the issues (ADR-34). Users of {@code project/users.sql}: mario admin of ODT, luisa developer,
 * paola viewer. The level Staff lets in the admins and the reporter.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql("/project/users.sql")
class SecurityLevelApiTest {
    private static final String ORIGIN = "http://localhost:8090";
    private static final List<String> MEMBER = List.of("odt.project.browse", "odt.user.browse");
    private static final List<String> CREATOR = List.of("odt.project.browse", "odt.user.browse", "odt.project.create");
    private static final String LEVELS = "/api/projects/ODT/security-levels";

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

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        TestInfrastructure.awaitListeners(jdbc);
        jdbc.execute("TRUNCATE odt_project.project, odt_access.project_member, odt_issue.issue, odt_access.security_level, "
                + "odt_audit.issue_change, odt_audit.admin_event, odt_search.issue_doc, odt_notification.message, "
                + "odt_reporting.issue_state, odt_reporting.daily_snapshot, odt_reporting.daily_snapshot_level CASCADE");
        mvc.perform(as(post("/api/projects"), mario).content("{\"key\":\"ODT\",\"name\":\"OpenDevTrack\"}"))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/projects/ODT/members"), mario).content("{\"username\":\"luisa\",\"role\":\"developer\"}"))
                .andExpect(status().isOk());
        mvc.perform(as(post("/api/projects/ODT/members"), mario).content("{\"username\":\"paola\",\"role\":\"viewer\"}"))
                .andExpect(status().isOk());
    }

    private String level(String name, String members) throws Exception {
        String body = mvc.perform(as(post(LEVELS), mario).content(
                        "{\"name\":\"" + name + "\",\"members\":\"" + members + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    private void issue(SessionAuthentication who, String body) throws Exception {
        mvc.perform(as(post("/api/projects/ODT/issues"), who).content(body)).andExpect(status().isCreated());
    }

    private int version(String key) throws Exception {
        String body = mvc.perform(as(get("/api/issues/" + key), mario)).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.version");
    }

    private void secure(SessionAuthentication who, String key, String level, int expected) throws Exception {
        mvc.perform(as(patch("/api/issues/" + key), who).content(
                        "{\"securityLevel\":" + (level == null ? "null" : "\"" + level + "\"") + ",\"version\":"
                                + version(key) + "}"))
                .andExpect(status().is(expected));
    }

    private List<String> keys(SessionAuthentication who, String query) throws Exception {
        String body = mvc.perform(as(post("/api/search"), who).content("{\"query\":\"" + query.replace("\"", "\\\"")
                        + "\",\"size\":50}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.items[*].key");
    }

    private static void await(BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 100 && !done.getAsBoolean(); i++) {
            Thread.sleep(50);
        }
        assertThat(done.getAsBoolean()).isTrue();
    }

    @Test
    void theAdminsKeepTheLevelsOfTheProject() throws Exception {
        String staff = level("Staff", "role:admin\\nreporter");
        mvc.perform(as(get(LEVELS), luisa)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("Staff"))
                .andExpect(jsonPath("$[0].members").value("reporter\nrole:admin"))
                .andExpect(jsonPath("$[0]._perm.edit").value(false));
        // only an admin adds one; members that do not exist, or a name already used, are refused
        mvc.perform(as(post(LEVELS), luisa).content("{\"name\":\"Mine\",\"members\":\"reporter\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(as(post(LEVELS), mario).content("{\"name\":\"Bad\",\"members\":\"team:x\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(post(LEVELS), mario).content("{\"name\":\"staff\",\"members\":\"reporter\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(post(LEVELS), mario).content("{\"name\":\"Nobody\",\"members\":\"\"}"))
                .andExpect(status().isBadRequest());
        // mine: the levels the user may give an issue, none without odt.issue.secure
        mvc.perform(as(get(LEVELS + "?mine=true"), mario)).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(as(get(LEVELS + "?mine=true"), luisa)).andExpect(jsonPath("$.length()").value(0));
        // a change checks the version
        mvc.perform(as(put(LEVELS + "/" + staff), mario).content(
                        "{\"name\":\"Staff\",\"description\":\"Admins\",\"members\":\"role:admin\",\"version\":7}"))
                .andExpect(status().isPreconditionFailed());
        mvc.perform(as(put(LEVELS + "/" + staff), mario).content(
                        "{\"name\":\"Staff\",\"description\":\"Admins\",\"members\":\"role:admin\\nreporter\",\"version\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.description").value("Admins"));
        await(() -> jdbc.queryForObject("SELECT count(*) FROM odt_audit.admin_event WHERE action LIKE 'securitylevel.%'",
                Integer.class) == 2);
        assertThat(jdbc.queryForList("SELECT action FROM odt_audit.admin_event WHERE action LIKE 'securitylevel.%'",
                String.class)).contains("securitylevel.created", "securitylevel.changed");
    }

    @Test
    void anIssueWithALevelIsSeenOnlyByItsMembers() throws Exception {
        level("Staff", "role:admin\\nreporter");
        level("Devs", "user:luisa");
        issue(luisa, "{\"summary\":\"Payment keys leaked\",\"type\":\"bug\"}");
        issue(luisa, "{\"summary\":\"Open work\",\"type\":\"task\"}");
        // luisa may not set a level; mario only one he belongs to
        secure(luisa, "ODT-1", "Staff", 403);
        secure(mario, "ODT-1", "Devs", 400);
        secure(mario, "ODT-1", "Nothing", 400);
        secure(mario, "ODT-1", "Staff", 200);
        // the level asked again is no change: luisa may save the issue with it
        secure(luisa, "ODT-1", "Staff", 200);
        mvc.perform(as(get("/api/issues/ODT-1"), luisa)).andExpect(status().isOk())
                .andExpect(jsonPath("$.securityLevel").value("Staff"))
                .andExpect(jsonPath("$._perm.secure").value(false));
        mvc.perform(as(get("/api/issues/ODT-1"), mario)).andExpect(jsonPath("$._perm.secure").value(true));
        // paola is neither an admin nor the reporter: the issue is not found anywhere
        for (String path : List.of("", "/comments", "/history", "/activity", "/children", "/links", "/fields",
                "/watchers", "/worklogs", "/attachments", "/transitions", "/export")) {
            mvc.perform(as(get("/api/issues/ODT-1" + path), paola)).andExpect(status().isNotFound());
        }
        mvc.perform(as(post("/api/issues/ODT-1/comments"), paola).content("{\"body\":\"hello\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(as(get("/api/projects/ODT/issues"), paola))
                .andExpect(jsonPath("$[*].key").value(org.hamcrest.Matchers.contains("ODT-2")));
        mvc.perform(as(post("/authz/check"), paola).content(
                        "{\"checks\":[{\"permission\":\"odt.issue.browse\",\"resource\":{\"type\":\"issue\",\"id\":\"ODT-1\"}},"
                                + "{\"permission\":\"odt.issue.browse\",\"resource\":{\"type\":\"issue\",\"id\":\"ODT-2\"}}]}"))
                .andExpect(jsonPath("$.results[0].allowed").value(false))
                .andExpect(jsonPath("$.results[1].allowed").value(true));
        // the search, the quick search and ODQL level
        await(() -> jdbc.queryForObject("SELECT count(*) FROM odt_search.issue_doc WHERE security_level_id IS NOT NULL",
                Integer.class) == 1);
        assertThat(keys(paola, "project = ODT")).containsExactly("ODT-2");
        assertThat(keys(luisa, "project = ODT ORDER BY key")).containsExactly("ODT-1", "ODT-2");
        assertThat(keys(mario, "level = staff")).containsExactly("ODT-1");
        assertThat(keys(mario, "level IS EMPTY")).containsExactly("ODT-2");
        mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"level = Secret\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(get("/api/search/quick?q=leaked"), paola)).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(as(get("/api/search/quick?q=leaked"), luisa)).andExpect(jsonPath("$.length()").value(1));
        // a level that issues have is not deleted; once none has it, it goes
        String staff = JsonPath.read(mvc.perform(as(get(LEVELS), mario)).andReturn().getResponse().getContentAsString(),
                "$[?(@.name == 'Staff')].id").toString().replaceAll("[\\[\\]\"]", "");
        mvc.perform(as(delete(LEVELS + "/" + staff), mario)).andExpect(status().isConflict());
        secure(mario, "ODT-1", "", 200);
        mvc.perform(as(get("/api/issues/ODT-1"), paola)).andExpect(status().isOk())
                .andExpect(jsonPath("$.securityLevel").doesNotExist());
        mvc.perform(as(delete(LEVELS + "/" + staff), mario)).andExpect(status().isNoContent());
        assertThat(jdbc.queryForList("SELECT field FROM odt_audit.issue_change WHERE field = 'securityLevel'",
                String.class)).hasSize(2);
    }

    @Test
    void theSubtasksFollowTheLevelOfTheirParent() throws Exception {
        level("Staff", "role:admin\\nreporter");
        issue(luisa, "{\"summary\":\"Story\",\"type\":\"story\"}");
        issue(luisa, "{\"summary\":\"Part\",\"type\":\"subtask\",\"parent\":\"ODT-1\"}");
        secure(mario, "ODT-1", "Staff", 200);
        mvc.perform(as(get("/api/issues/ODT-2"), mario)).andExpect(jsonPath("$.securityLevel").value("Staff"))
                .andExpect(jsonPath("$._perm.secure").value(false));
        mvc.perform(as(get("/api/issues/ODT-2"), paola)).andExpect(status().isNotFound());
        // a subtask is not given a level of its own; a new one takes that of its parent
        secure(mario, "ODT-2", "", 400);
        issue(mario, "{\"summary\":\"Another part\",\"type\":\"subtask\",\"parent\":\"ODT-1\"}");
        mvc.perform(as(get("/api/issues/ODT-3"), mario)).andExpect(jsonPath("$.securityLevel").value("Staff"));
        mvc.perform(as(post("/api/projects/ODT/issues"), mario).content(
                        "{\"summary\":\"Third\",\"type\":\"subtask\",\"parent\":\"ODT-1\",\"securityLevel\":\"Staff\"}"))
                .andExpect(status().isBadRequest());
        // a new issue may have its level at once
        issue(mario, "{\"summary\":\"Secret\",\"type\":\"task\",\"securityLevel\":\"Staff\"}");
        mvc.perform(as(get("/api/issues/ODT-4"), paola)).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/issues/ODT-1/children"), mario)).andExpect(jsonPath("$.items.length()").value(2));
    }

    @Test
    void whoMayNotSeeAnIssueIsNotToldOfIt() throws Exception {
        level("Staff", "role:admin\\nreporter");
        issue(luisa, "{\"summary\":\"Payment keys leaked\",\"type\":\"bug\"}");
        secure(mario, "ODT-1", "Staff", 200);
        mvc.perform(as(post("/api/issues/ODT-1/share"), mario).content("{\"users\":[\"paola\",\"luisa\"]}"))
                .andExpect(status().is2xxSuccessful());
        await(() -> jdbc.queryForObject("SELECT count(*) FROM odt_notification.message WHERE kind = 'shared'",
                Integer.class) >= 1);
        TestInfrastructure.awaitListeners(jdbc);
        assertThat(jdbc.queryForList("SELECT recipient FROM odt_notification.message WHERE kind = 'shared'",
                String.class)).containsExactly("luisa");
    }

    @Test
    void aParentOrAnEpicThatTheUserDoesNotSeeIsAsOneThatIsNotThere() throws Exception {
        level("Staff", "role:admin");
        issue(mario, "{\"summary\":\"Secret epic\",\"type\":\"epic\"}");
        issue(mario, "{\"summary\":\"Secret story\",\"type\":\"story\"}");
        issue(luisa, "{\"summary\":\"Open work\",\"type\":\"task\",\"parent\":\"ODT-1\"}");
        issue(luisa, "{\"summary\":\"Other work\",\"type\":\"task\"}");
        secure(mario, "ODT-1", "Staff", 200);
        secure(mario, "ODT-2", "Staff", 200);
        // the same answers for the hidden one, active and archived, and for a key nobody has
        for (boolean archived : List.of(false, true)) {
            if (archived) {
                jdbc.update("UPDATE odt_issue.issue SET archived_at = now(), archived_by = 'mario' WHERE number IN (1, 2)");
            }
            assertThat(answer(luisa, post("/api/projects/ODT/issues"), "{\"summary\":\"X\",\"type\":\"task\",\"parent\":\"%s\"}",
                    "ODT-1")).isEqualTo(answer(luisa, post("/api/projects/ODT/issues"),
                    "{\"summary\":\"X\",\"type\":\"task\",\"parent\":\"%s\"}", "ODT-99")).startsWith("400");
            String change = "{\"parent\":\"%s\",\"version\":" + version("ODT-4") + "}";
            assertThat(answer(luisa, patch("/api/issues/ODT-4"), change, "ODT-1"))
                    .isEqualTo(answer(luisa, patch("/api/issues/ODT-4"), change, "ODT-99")).startsWith("400");
            String epic = "{\"issues\":[\"ODT-4\"],\"epic\":\"%s\"}";
            assertThat(answer(luisa, post("/api/projects/ODT/epic"), epic, "ODT-1"))
                    .isEqualTo(answer(luisa, post("/api/projects/ODT/epic"), epic, "ODT-99")).startsWith("400");
            String named = "{\"issues\":[\"%s\"],\"epic\":\"\"}";
            assertThat(answer(luisa, post("/api/projects/ODT/epic"), named, "ODT-2"))
                    .isEqualTo(answer(luisa, post("/api/projects/ODT/epic"), named, "ODT-99")).startsWith("400");
        }
        jdbc.update("UPDATE odt_issue.issue SET archived_at = NULL, archived_by = NULL");
        // an issue under an epic the user does not see is changed and cloned as before, and keeps it
        mvc.perform(as(patch("/api/issues/ODT-3"), luisa).content(
                        "{\"summary\":\"Open work, again\",\"version\":" + version("ODT-3") + "}"))
                .andExpect(status().isOk());
        String clone = JsonPath.read(mvc.perform(as(post("/api/issues/ODT-3/clone"), luisa).content("{}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.parent").doesNotExist())
                .andReturn().getResponse().getContentAsString(), "$.key");
        for (String key : List.of("ODT-3", clone)) {
            mvc.perform(as(get("/api/issues/" + key), mario)).andExpect(jsonPath("$.parent.key").value("ODT-1"));
        }
        // who sees it goes on as before
        mvc.perform(as(post("/api/projects/ODT/epic"), mario).content("{\"issues\":[\"ODT-2\",\"ODT-4\"],\"epic\":\"ODT-1\"}"))
                .andExpect(status().is2xxSuccessful());
    }

    /** The status and the body of the answer to {@code body} with this key, the key itself put aside. */
    private String answer(SessionAuthentication who, MockHttpServletRequestBuilder request, String body, String key)
            throws Exception {
        var response = mvc.perform(as(request, who).content(body.formatted(key))).andReturn().getResponse();
        return response.getStatus() + " " + response.getContentAsString().replace(key, "KEY");
    }

    private int report(SessionAuthentication who, String report, String path) throws Exception {
        String body = mvc.perform(as(get("/api/projects/ODT/reports/" + report), who)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, path);
    }

    @Test
    void theReportsAndTheLinksCountOnlyWhatTheUserSees() throws Exception {
        level("Staff", "role:admin\\nreporter");
        issue(luisa, "{\"summary\":\"Payment keys leaked\",\"type\":\"bug\"}");
        issue(mario, "{\"summary\":\"Open work\",\"type\":\"task\"}");
        mvc.perform(as(post("/api/issues/ODT-2/links"), mario).content("{\"relation\":\"blocks\",\"issue\":\"ODT-1\"}"))
                .andExpect(status().is2xxSuccessful());
        secure(mario, "ODT-1", "Staff", 200);
        await(() -> jdbc.queryForObject("SELECT count(*) FROM odt_reporting.issue_state WHERE security_level_id IS NOT NULL",
                Integer.class) == 1);
        await(() -> jdbc.queryForObject("SELECT count(*) FROM odt_search.issue_doc WHERE security_level_id IS NOT NULL",
                Integer.class) == 1);
        TestInfrastructure.awaitListeners(jdbc);
        // ODQL linked: a restricted key is as one that does not exist
        assertThat(keys(paola, "linked = ODT-1")).isEmpty();
        assertThat(keys(paola, "key IN linkedIssues(ODT-1)")).isEmpty();
        assertThat(keys(mario, "linked = ODT-1")).containsExactly("ODT-2");
        assertThat(keys(luisa, "linked = ODT-1")).containsExactly("ODT-2");
        // the counts of the issues: the reporter sees hers
        assertThat(report(mario, "summary", "$.open")).isEqualTo(2);
        assertThat(report(luisa, "summary", "$.open")).isEqualTo(2);
        assertThat(report(paola, "summary", "$.open")).isEqualTo(1);
        assertThat(report(paola, "created-resolved", "$[29].created")).isEqualTo(1);
        assertThat(report(mario, "created-resolved", "$[29].created")).isEqualTo(2);
        // the totals: the part of the level is taken away for whoever is not in it, the reporter included
        assertThat(report(mario, "flow", "$[29].todo")).isEqualTo(2);
        assertThat(report(paola, "flow", "$[29].todo")).isEqualTo(1);
        assertThat(report(luisa, "flow", "$[29].todo")).isEqualTo(1);
    }
}
