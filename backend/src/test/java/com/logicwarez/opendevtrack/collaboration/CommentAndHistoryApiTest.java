/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.collaboration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.nullValue;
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
import jakarta.persistence.EntityManagerFactory;
import jakarta.servlet.Filter;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntSupplier;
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
 * Comments (module collaboration) and the changelog (module audit, written after the commit from the events of the
 * module issue). Users of {@code project/users.sql}: mario admin of ODT, luisa developer, paola viewer, ugo of another
 * tenant.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql("/project/users.sql")
class CommentAndHistoryApiTest {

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
                + "odt_collaboration.comment CASCADE");
        mvc.perform(as(post("/api/projects"), mario).content("{\"key\":\"ODT\",\"name\":\"OpenDevTrack\"}"))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/projects/ODT/members"), mario).content("{\"username\":\"luisa\",\"role\":\"developer\"}"))
                .andExpect(status().isOk());
        mvc.perform(as(post("/api/projects/ODT/members"), mario).content("{\"username\":\"paola\",\"role\":\"viewer\"}"))
                .andExpect(status().isOk());
        mvc.perform(as(post("/api/projects/ODT/issues"), luisa).content("{\"summary\":\"Login fails\",\"type\":\"bug\"}"))
                .andExpect(status().isCreated());
    }

    /** The listeners run after the commit, on another thread: wait until the expected rows are there. */
    private static void await(IntSupplier count, int expected) throws InterruptedException {
        for (int i = 0; i < 100 && count.getAsInt() < expected; i++) {
            Thread.sleep(50);
        }
        assertThat(count.getAsInt()).isEqualTo(expected);
    }

    private int rows(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    @Test
    void theChangelogHasTheCreationAndEachFieldChanged() throws Exception {
        // created, type, summary, priority
        await(() -> rows("odt_audit.issue_change"), 4);
        mvc.perform(as(put("/api/issues/ODT-1"), luisa).content("""
                        {"type":"bug","summary":"Login fails with two tenants","priority":"high","version":0}"""))
                .andExpect(status().isOk());
        // Saving the same fields again changes nothing and writes nothing.
        mvc.perform(as(put("/api/issues/ODT-1"), luisa).content("""
                        {"type":"bug","summary":"Login fails with two tenants","priority":"high","version":1}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));
        await(() -> rows("odt_audit.issue_change"), 6);
        mvc.perform(as(get("/api/issues/ODT-1/history"), paola))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(6))
                .andExpect(jsonPath("$[0].field").value("summary"))
                .andExpect(jsonPath("$[0].from").value("Login fails"))
                .andExpect(jsonPath("$[0].to").value("Login fails with two tenants"))
                .andExpect(jsonPath("$[0].author").value("luisa"))
                .andExpect(jsonPath("$[1].field").value("priority"))
                .andExpect(jsonPath("$[1].from").value("medium"))
                .andExpect(jsonPath("$[2].field").value("created"))
                .andExpect(jsonPath("$[2].to").value("ODT-1"));
        mvc.perform(as(get("/api/issues/ODT-1/history"), ugo)).andExpect(status().isNotFound());
    }

    @Test
    void theActivityHasCommentsAndChangesInOneList() throws Exception {
        await(() -> rows("odt_audit.issue_change"), 4);
        mvc.perform(as(post("/api/issues/ODT-1/comments"), luisa).content("{\"body\":\"Seen with Chrome\"}"))
                .andExpect(status().isCreated());
        mvc.perform(as(put("/api/issues/ODT-1"), luisa).content("""
                        {"type":"bug","summary":"Login fails","priority":"high","version":0}"""))
                .andExpect(status().isOk());
        await(() -> rows("odt_audit.issue_change"), 5);
        // Oldest first; the creation and the values it was created with are not changes.
        mvc.perform(as(get("/api/issues/ODT-1/activity"), luisa))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].kind").value("comment"))
                .andExpect(jsonPath("$[0].text").value("Seen with Chrome"))
                .andExpect(jsonPath("$[0].author").value("luisa"))
                .andExpect(jsonPath("$[0]._perm.edit").value(true))
                .andExpect(jsonPath("$[1].kind").value("change"))
                .andExpect(jsonPath("$[1].field").value("priority"))
                .andExpect(jsonPath("$[1].from").value("medium"))
                .andExpect(jsonPath("$[1].to").value("high"));
        // A viewer reads it without rights on the comments; another tenant does not find the issue.
        mvc.perform(as(get("/api/issues/ODT-1/activity"), paola))
                .andExpect(jsonPath("$[0]._perm.edit").value(false))
                .andExpect(jsonPath("$[0]._perm.delete").value(false));
        mvc.perform(as(get("/api/issues/ODT-1/activity"), ugo)).andExpect(status().isNotFound());
    }

    /** A status of the category In progress in the workflow of the project, and a transition to it. */
    private void addStatus(String project, String code, String name) throws Exception {
        mvc.perform(as(post("/api/projects/" + project + "/workflow/statuses"), mario).content("{\"code\":\"" + code
                + "\",\"category\":\"in_progress\",\"name\":\"" + name + "\"}")).andExpect(status().isCreated());
        mvc.perform(as(post("/api/projects/" + project + "/workflow/transitions"), mario)
                .content("{\"code\":\"to_" + code + "\",\"to\":\"" + code + "\"}")).andExpect(status().isCreated());
    }

    private void transition(String key, String transition) throws Exception {
        int version = JsonPath.read(mvc.perform(as(get("/api/issues/" + key), mario)).andReturn().getResponse()
                .getContentAsString(), "$.version");
        mvc.perform(as(post("/api/issues/" + key + "/transitions"), mario)
                        .content("{\"transition\":\"" + transition + "\",\"version\":" + version + "}"))
                .andExpect(status().isOk());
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
    void aChangeOfTheStatusHasTheNamesBesideTheCodes() throws Exception {
        addStatus("ODT", "in_review", "In review");
        transition("ODT-1", "to_in_review");
        TestInfrastructure.awaitListeners(jdbc);
        mvc.perform(as(patch("/api/issues/ODT-1"), luisa).content("{\"priority\":\"high\",\"version\":1}"))
                .andExpect(status().isOk());
        TestInfrastructure.awaitListeners(jdbc);
        mvc.perform(as(get("/api/issues/ODT-1/history"), paola).header("Accept-Language", "it"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].field").value("priority"))
                .andExpect(jsonPath("$[0].fromLabel").isEmpty())
                .andExpect(jsonPath("$[0].toLabel").isEmpty())
                .andExpect(jsonPath("$[1].from").value("todo"))
                .andExpect(jsonPath("$[1].fromLabel").value("Da fare"))
                .andExpect(jsonPath("$[1].to").value("in_review"))
                .andExpect(jsonPath("$[1].toLabel").value("In review"));
        // The work logged writes a change of its own, of the time spent.
        mvc.perform(as(post("/api/issues/ODT-1/comments"), luisa).content("{\"body\":\"Seen with Chrome\"}"))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/issues/ODT-1/worklogs"), luisa).content("{\"timeSpent\":\"1h\"}"))
                .andExpect(status().isCreated());
        mvc.perform(as(get("/api/issues/ODT-1/activity"), paola))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].field").value("status"))
                .andExpect(jsonPath("$[0].from").value("todo"))
                .andExpect(jsonPath("$[0].fromLabel").value("To do"))
                .andExpect(jsonPath("$[0].to").value("in_review"))
                .andExpect(jsonPath("$[0].toLabel").value("In review"))
                .andExpect(jsonPath("$[1].field").value("priority"))
                .andExpect(jsonPath("$[1].from").value("medium"))
                .andExpect(jsonPath("$[*].kind").value(hasItems("comment", "worklog")))
                // The other fields, the comment and the work logged have the two fields, empty
                .andExpect(jsonPath("$[1:].fromLabel").value(everyItem(nullValue())))
                .andExpect(jsonPath("$[1:].toLabel").value(everyItem(nullValue())));
        // The names are read once, with two changes of the status as with one.
        addStatus("ODT", "qa", "Quality");
        transition("ODT-1", "to_qa");
        TestInfrastructure.awaitListeners(jdbc);
        assertThat(readsOfTheNames("/api/issues/ODT-1/activity")).isEqualTo(1);
        assertThat(readsOfTheNames("/api/issues/ODT-1/history")).isEqualTo(1);
    }

    @Test
    void theHistoryKeepsTheNameOfARemovedStatus() throws Exception {
        addStatus("ODT", "in_review", "In review");
        transition("ODT-1", "to_in_review");
        TestInfrastructure.awaitListeners(jdbc);
        String statuses = "/api/projects/ODT/workflow/statuses";
        int version = JsonPath.read(mvc.perform(as(get(statuses), mario)).andReturn().getResponse().getContentAsString(),
                "$[0].version");
        mvc.perform(as(post(statuses + "/in_review/remove"), mario)
                .content("{\"moveTo\":\"in_progress\",\"version\":" + version + "}")).andExpect(status().isOk());
        TestInfrastructure.awaitListeners(jdbc);
        mvc.perform(as(get("/api/issues/ODT-1/history"), paola))
                .andExpect(jsonPath("$[0].from").value("in_review"))
                .andExpect(jsonPath("$[0].fromLabel").value("In review"))
                .andExpect(jsonPath("$[0].toLabel").value("In progress"))
                .andExpect(jsonPath("$[1].toLabel").value("In review"));
        mvc.perform(as(get("/api/issues/ODT-1/activity"), paola))
                .andExpect(jsonPath("$[1].from").value("in_review"))
                .andExpect(jsonPath("$[1].fromLabel").value("In review"));
    }

    @Test
    void theHistoryOfAMovedIssueReadsTheNamesOfItsProjectNow() throws Exception {
        mvc.perform(as(post("/api/projects"), mario).content("{\"key\":\"APP\",\"name\":\"App\"}"))
                .andExpect(status().isCreated());
        addStatus("ODT", "in_review", "In review");
        addStatus("ODT", "qa", "Quality");
        addStatus("APP", "in_review", "Waiting for an answer");
        transition("ODT-1", "to_qa");
        TestInfrastructure.awaitListeners(jdbc);
        transition("ODT-1", "to_in_review");
        TestInfrastructure.awaitListeners(jdbc);
        mvc.perform(as(post("/api/issues/ODT-1/move"), mario).content("{\"project\":\"APP\",\"version\":2}"))
                .andExpect(status().isOk());
        TestInfrastructure.awaitListeners(jdbc);
        // APP has no status qa: its code, not the name it had in ODT.
        for (String answer : List.of("activity", "history")) {
            mvc.perform(as(get("/api/issues/APP-1/" + answer), mario))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[?(@.field == 'status' && @.from == 'qa')].fromLabel").value("qa"))
                    .andExpect(jsonPath("$[?(@.field == 'status' && @.from == 'qa')].toLabel").value("Waiting for an answer"))
                    .andExpect(jsonPath("$[?(@.field == 'status' && @.from == 'todo')].fromLabel").value("To do"));
        }
    }

    @Test
    void developersCommentAndAuthorsEditTheirOwn() throws Exception {
        String created = mvc.perform(as(post("/api/issues/ODT-1/comments"), luisa).content("{\"body\":\"Seen with **Chrome**\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.author").value("luisa"))
                .andExpect(jsonPath("$._perm.edit").value(true))
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(created, "$.id");
        // A viewer reads but does not comment; an empty comment is refused.
        mvc.perform(as(post("/api/issues/ODT-1/comments"), paola).content("{\"body\":\"Me too\"}")).andExpect(status().isForbidden());
        mvc.perform(as(post("/api/issues/ODT-1/comments"), mario).content("{\"body\":\"  \"}")).andExpect(status().isBadRequest());
        mvc.perform(as(get("/api/issues/ODT-1/comments"), paola))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].body").value("Seen with **Chrome**"))
                .andExpect(jsonPath("$[0]._perm.edit").value(false))
                .andExpect(jsonPath("$[0]._perm.delete").value(false));
        // Only the author edits, from the version read.
        mvc.perform(as(put("/api/issues/ODT-1/comments/" + id), mario).content("{\"body\":\"Mine\",\"version\":0}"))
                .andExpect(status().isForbidden());
        mvc.perform(as(put("/api/issues/ODT-1/comments/" + id), luisa).content("{\"body\":\"Seen with Chrome 140\",\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.edited").value(true));
        mvc.perform(as(put("/api/issues/ODT-1/comments/" + id), luisa).content("{\"body\":\"Stale\",\"version\":0}"))
                .andExpect(status().isPreconditionFailed());
        // Another tenant does not see it; the admin of the project deletes it.
        mvc.perform(as(get("/api/issues/ODT-1/comments"), ugo)).andExpect(status().isNotFound());
        mvc.perform(as(delete("/api/issues/ODT-1/comments/" + id), ugo)).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/issues/ODT-1/comments"), mario)).andExpect(jsonPath("$[0]._perm.delete").value(true));
        mvc.perform(as(delete("/api/issues/ODT-1/comments/" + id), mario)).andExpect(status().isNoContent());
        assertThat(rows("odt_collaboration.comment")).isZero();
    }

    @Test
    void theCommentsOfADeletedIssueGoWithIt() throws Exception {
        mvc.perform(as(post("/api/issues/ODT-1/comments"), luisa).content("{\"body\":\"One\"}")).andExpect(status().isCreated());
        mvc.perform(as(post("/api/issues/ODT-1/comments"), mario).content("{\"body\":\"Two\"}")).andExpect(status().isCreated());
        mvc.perform(as(delete("/api/issues/ODT-1"), mario)).andExpect(status().isNoContent());
        for (int i = 0; i < 100 && rows("odt_collaboration.comment") > 0; i++) {
            Thread.sleep(50);
        }
        assertThat(rows("odt_collaboration.comment")).isZero();
    }
}
