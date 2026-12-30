/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.logicwarez.authz.session.SessionAuthentication;
import com.logicwarez.authz.session.SessionContext;
import com.logicwarez.opendevtrack.TestInfrastructure;
import com.logicwarez.opendevtrack.access.ArchivePermission;
import com.logicwarez.opendevtrack.access.PermissionSchemes;
import jakarta.servlet.Filter;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * What the history says of an archive and a restore (ADR-39), in both languages: the history and the activity of the
 * issue, the export and the activity of the project. ODT-1 is a story, ODT-2 its subtask, ODT-3 a task of the level
 * Staff, which luisa is not in. mario is the admin, luisa a developer.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql("/project/users.sql")
class ArchivedHistoryApiTest {

    private static final String ORIGIN = "http://localhost:8090";

    @Autowired
    WebApplicationContext context;

    @Autowired
    @Qualifier("springSecurityFilterChain")
    Filter security;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PermissionSchemes schemes;

    MockMvc mvc;

    private final SessionAuthentication mario = session("mario", "odt.project.browse", "odt.user.browse",
            "odt.project.create");
    private final SessionAuthentication luisa = session("luisa", "odt.project.browse", "odt.user.browse");

    private static SessionAuthentication session(String username, String... permissions) {
        Instant now = Instant.now();
        return new SessionAuthentication(new SessionContext(username, username, username + "@example.org", "ALPHA",
                List.of(new SessionContext.Tenant("ALPHA", "ALPHA")), List.of(), List.of(permissions), now,
                now.plus(10, ChronoUnit.HOURS)));
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, SessionAuthentication who) {
        return request.with(authentication(who)).with(csrf()).header("Origin", ORIGIN)
                .contentType(MediaType.APPLICATION_JSON);
    }

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        TestInfrastructure.awaitListeners(jdbc);
        jdbc.execute("TRUNCATE odt_project.project, odt_access.project_member, odt_access.security_level, "
                + "odt_issue.issue, odt_audit.issue_change, odt_collaboration.comment CASCADE");
        ArchivePermission.give(schemes, jdbc, "ALPHA");
        send(post("/api/projects").content("{\"key\":\"ODT\",\"name\":\"OpenDevTrack\"}"), 201);
        send(post("/api/projects/ODT/members").content("{\"username\":\"luisa\",\"role\":\"developer\"}"), 200);
        send(post("/api/projects/ODT/issues").content("{\"type\":\"story\",\"summary\":\"Login\"}"), 201);
        send(post("/api/projects/ODT/issues")
                .content("{\"type\":\"subtask\",\"summary\":\"Form\",\"parent\":\"ODT-1\"}"), 201);
        send(post("/api/projects/ODT/issues").content("{\"summary\":\"Secret\"}"), 201);
        send(post("/api/projects/ODT/security-levels")
                .content("{\"name\":\"Staff\",\"members\":\"role:admin\\nreporter\"}"), 201);
        send(patch("/api/issues/ODT-3").content("{\"securityLevel\":\"Staff\",\"version\":" + version("ODT-3") + "}"), 200);
        send(post("/api/issues/ODT-1/comments").content("{\"body\":\"Seen with Chrome\"}"), 201);
        TestInfrastructure.awaitListeners(jdbc);
    }

    @AfterEach
    void takeBack() {
        TestInfrastructure.awaitListeners(jdbc);
        ArchivePermission.take(schemes, jdbc);
    }

    private String send(MockHttpServletRequestBuilder request, int expected) throws Exception {
        MockHttpServletResponse response = mvc.perform(as(request, mario)).andReturn().getResponse();
        String body = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(response.getStatus()).as(body).isEqualTo(expected);
        return body;
    }

    private int version(String key) throws Exception {
        return JsonPath.read(send(get("/api/issues/" + key), 200), "$.version");
    }

    /** {@code action} is archive or restore. */
    private void mark(String key, String action) throws Exception {
        send(post("/api/issues/" + key + "/" + action).content("{\"version\":" + version(key) + "}"), 200);
        TestInfrastructure.awaitListeners(jdbc);
    }

    private List<Map<String, Object>> rows(String url, String language, SessionAuthentication who) throws Exception {
        String body = mvc.perform(as(get(url), who).header("Accept-Language", language)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JsonPath.read(body, "$[*]");
    }

    /** The rows of the field {@code archived}: author, from, to and their texts. */
    private static List<Tuple> marks(List<Map<String, Object>> rows) {
        return rows.stream().filter(r -> "archived".equals(r.get("field")))
                .map(r -> tuple(r.get("author"), r.get("from"), r.get("to"), r.get("fromLabel"), r.get("toLabel")))
                .toList();
    }

    private static Tuple row(String from, String to, String fromLabel, String toLabel) {
        return tuple("mario", from, to, fromLabel, toLabel);
    }

    @Test
    void theActivityAndTheHistoryOfTheIssueSayWhoArchivedAndRestoredItAndWhen() throws Exception {
        Instant before = Instant.now();
        mark("ODT-1", "archive");
        mark("ODT-1", "restore");

        List<Map<String, Object>> activity = rows("/api/issues/ODT-1/activity", "en", mario);
        assertThat(activity).extracting(r -> r.get("kind")).containsExactly("comment", "change", "change");
        assertThat(marks(activity)).containsExactly(row("active", "archived", "active", "archived"),
                row("archived", "restored", "archived", "restored"));
        assertThat(activity.stream().filter(r -> "change".equals(r.get("kind"))))
                .allSatisfy(r -> assertThat(Instant.parse((String) r.get("at")))
                        .isBetween(before.minusSeconds(1), Instant.now()));
        assertThat(marks(rows("/api/issues/ODT-1/activity", "it", mario))).containsExactly(
                row("active", "archived", "attiva", "archiviata"),
                row("archived", "restored", "archiviata", "ripristinata"));

        // The history, newest first, has the same two rows with the same texts.
        assertThat(marks(rows("/api/issues/ODT-1/history", "en", mario))).containsExactly(
                row("archived", "restored", "archived", "restored"), row("active", "archived", "active", "archived"));
        assertThat(marks(rows("/api/issues/ODT-1/history", "it", mario))).containsExactly(
                row("archived", "restored", "archiviata", "ripristinata"),
                row("active", "archived", "attiva", "archiviata"));
    }

    @Test
    void aSubtaskThatFollowedItsParentSaysWithWhichOne() throws Exception {
        mark("ODT-1", "archive");
        mark("ODT-1", "restore");

        assertThat(marks(rows("/api/issues/ODT-2/activity", "en", mario))).containsExactly(
                row("active", "archived ODT-1", "active", "archived with ODT-1"),
                row("archived", "restored ODT-1", "archived", "restored with ODT-1"));
        assertThat(marks(rows("/api/issues/ODT-2/activity", "it", mario))).containsExactly(
                row("active", "archived ODT-1", "attiva", "archiviata con ODT-1"),
                row("archived", "restored ODT-1", "archiviata", "ripristinata con ODT-1"));
        assertThat(marks(rows("/api/issues/ODT-2/history", "en", mario))).containsExactly(
                row("archived", "restored ODT-1", "archived", "restored with ODT-1"),
                row("active", "archived ODT-1", "active", "archived with ODT-1"));
        assertThat(marks(rows("/api/issues/ODT-2/history", "it", mario))).containsExactly(
                row("archived", "restored ODT-1", "archiviata", "ripristinata con ODT-1"),
                row("active", "archived ODT-1", "attiva", "archiviata con ODT-1"));
    }

    /** A subtask archived on its own has no key in its row. */
    @Test
    void aSubtaskArchivedAloneHasNoKey() throws Exception {
        mark("ODT-2", "archive");

        assertThat(marks(rows("/api/issues/ODT-2/activity", "en", mario)))
                .containsExactly(row("active", "archived", "active", "archived"));
        assertThat(marks(rows("/api/issues/ODT-1/activity", "en", mario))).isEmpty();
    }

    @Test
    void theExportHasTheFieldAndItsValues() throws Exception {
        mark("ODT-1", "archive");
        mark("ODT-1", "restore");

        String export = send(get("/api/issues/ODT-2/export?format=json"), 200);
        List<Map<String, Object>> history = JsonPath.read(export, "$.history[?(@.field == 'archived')]");
        assertThat(history).extracting(r -> r.get("author"), r -> r.get("from"), r -> r.get("to"))
                .containsExactly(tuple("mario", "active", "archived ODT-1"),
                        tuple("mario", "archived", "restored ODT-1"));
    }

    @Test
    void theActivityOfTheProjectGoesOnShowingAnArchivedIssue() throws Exception {
        List<Map<String, Object>> active = rows("/api/projects/ODT/activity", "en", mario);
        assertThat(active).extracting(r -> r.get("archived")).containsOnly(false);

        mark("ODT-1", "archive");

        List<Map<String, Object>> all = rows("/api/projects/ODT/activity", "en", mario);
        assertThat(all).filteredOn(r -> "archived".equals(r.get("field")))
                .extracting(r -> r.get("key"), r -> r.get("kind"), r -> r.get("toLabel"), r -> r.get("archived"))
                .containsExactlyInAnyOrder(tuple("ODT-1", "change", "archived", true),
                        tuple("ODT-2", "change", "archived with ODT-1", true));
        // What was there before is still there, and each row of an archived issue says so.
        assertThat(all).filteredOn(r -> "ODT-1".equals(r.get("key"))).extracting(r -> r.get("kind"))
                .contains("created", "commented", "change");
        assertThat(all).filteredOn(r -> !"ODT-3".equals(r.get("key"))).extracting(r -> r.get("archived"))
                .containsOnly(true);
        assertThat(all).filteredOn(r -> "ODT-3".equals(r.get("key"))).isNotEmpty()
                .extracting(r -> r.get("archived")).containsOnly(false);
        assertThat(rows("/api/projects/ODT/activity", "it", mario)).filteredOn(r -> "archived".equals(r.get("field")))
                .extracting(r -> r.get("fromLabel"), r -> r.get("toLabel"))
                .containsExactlyInAnyOrder(tuple("attiva", "archiviata"), tuple("attiva", "archiviata con ODT-1"));
    }

    @Test
    void theActivityOfTheProjectHasNoRowOfAnIssueTheUserDoesNotSee() throws Exception {
        mark("ODT-3", "archive");

        assertThat(rows("/api/projects/ODT/activity", "en", mario))
                .filteredOn(r -> "archived".equals(r.get("field"))).extracting(r -> r.get("key"))
                .containsExactly("ODT-3");
        assertThat(rows("/api/projects/ODT/activity", "en", luisa)).isNotEmpty()
                .extracting(r -> r.get("key")).doesNotContain("ODT-3");
    }
}
