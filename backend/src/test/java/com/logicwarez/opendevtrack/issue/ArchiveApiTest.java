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

import com.jayway.jsonpath.JsonPath;
import com.logicwarez.authz.session.SessionAuthentication;
import com.logicwarez.authz.session.SessionContext;
import com.logicwarez.opendevtrack.TestInfrastructure;
import com.logicwarez.opendevtrack.access.ArchivePermission;
import com.logicwarez.opendevtrack.access.PermissionSchemes;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueArchived;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueRestored;
import jakarta.servlet.Filter;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

/**
 * Archiving and restoring an issue (ADR-39; users in {@code project/users.sql}): mario is the admin of ODT, luisa a
 * developer, paola a viewer; ugo is in another tenant. The admins get {@code odt.issue.archive} from
 * {@link ArchivePermission}, since no role holds it yet.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql("/project/users.sql")
@RecordApplicationEvents
class ArchiveApiTest {

    private static final String ORIGIN = "http://localhost:8090";
    private static final String REFUSED = "The issue is archived: restore it first";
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
    PermissionSchemes schemes;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    ApplicationEvents events;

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

    /** ODT-1, a story of mario. */
    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        TestInfrastructure.awaitListeners(jdbc);
        jdbc.execute("TRUNCATE odt_project.project, odt_access.project_member, odt_issue.issue, "
                + "odt_access.security_level, odt_search.issue_doc CASCADE");
        ArchivePermission.give(schemes, jdbc, "ALPHA", "BETA");
        mvc.perform(as(post("/api/projects"), mario).content("{\"key\":\"ODT\",\"name\":\"OpenDevTrack\"}"))
                .andExpect(status().isCreated());
        member("luisa", "developer");
        member("paola", "viewer");
        issue("{\"summary\":\"Login fails\",\"type\":\"story\"}");
        TestInfrastructure.awaitListeners(jdbc);
    }

    @AfterEach
    void filledTogether() {
        TestInfrastructure.awaitListeners(jdbc);
        ArchivePermission.take(schemes, jdbc);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_issue.issue WHERE (archived_at IS NULL) <> "
                + "(archived_by IS NULL) OR (archived_at IS NULL AND archived_with IS NOT NULL)", Integer.class))
                .isZero();
    }

    private void member(String username, String role) throws Exception {
        mvc.perform(as(post("/api/projects/ODT/members"), mario)
                        .content("{\"username\":\"" + username + "\",\"role\":\"" + role + "\"}"))
                .andExpect(status().isOk());
    }

    private void issue(String body) throws Exception {
        mvc.perform(as(post("/api/projects/ODT/issues"), mario).content(body)).andExpect(status().isCreated());
    }

    private String body(String key) throws Exception {
        return mvc.perform(as(get("/api/issues/" + key), mario)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private int version(String key) throws Exception {
        return JsonPath.read(body(key), "$.version");
    }

    private MockHttpServletRequestBuilder archive(String key, long version) {
        return as(post("/api/issues/" + key + "/archive"), mario).content("{\"version\":" + version + "}");
    }

    private MockHttpServletRequestBuilder restore(String key, long version) {
        return as(post("/api/issues/" + key + "/restore"), mario).content("{\"version\":" + version + "}");
    }

    private void transition(String key, String transition) throws Exception {
        mvc.perform(as(post("/api/issues/" + key + "/transitions"), mario)
                        .content("{\"transition\":\"" + transition + "\",\"version\":" + version(key) + "}"))
                .andExpect(status().isOk());
    }

    /** What the search finds at this moment: no wait for the listeners that run after the commit. */
    private List<String> keys(String query) throws Exception {
        String answer = mvc.perform(as(post("/api/search"), mario)
                        .content("{\"query\":\"" + query.replace("\"", "\\\"") + "\",\"size\":50}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(answer, "$.items[*].key");
    }

    private UUID id(String key) {
        return jdbc.queryForObject("SELECT i.id FROM odt_issue.issue i JOIN odt_project.project p ON p.id = i.project_id "
                + "WHERE p.tenant_id = 'ALPHA' AND p.project_key || '-' || i.number = ?", UUID.class, key);
    }

    private Map<String, Object> row(String key) {
        return jdbc.queryForMap("SELECT summary, status, version, archived_at, archived_by, archived_with "
                + "FROM odt_issue.issue WHERE id = ?", id(key));
    }

    /** Every column of the issue but those that an archive and a restore write. */
    private String untouched(String key) {
        return jdbc.queryForObject("SELECT (to_jsonb(i) - ARRAY['version', 'updated_at', 'archived_at', 'archived_by', "
                + "'archived_with'])::text FROM odt_issue.issue i WHERE id = ?", String.class, id(key));
    }

    /** Takes the row of the issue in the transaction of the caller, as a request that writes it does. */
    private void hold(String key) {
        jdbc.queryForObject("SELECT id FROM odt_issue.issue WHERE id = ? FOR UPDATE", UUID.class, id(key));
    }

    /** Waits until {@code count} sessions wait for a lock; fails after 10 seconds. */
    private void awaitWaiting(int count) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        Integer waiting = 0;
        while (System.nanoTime() < end) {
            // Inside a transaction the statistics stay as first read, without this.
            jdbc.execute("SELECT pg_stat_clear_snapshot()");
            waiting = jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity "
                    + "WHERE datname = current_database() AND wait_event_type = 'Lock'", Integer.class);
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
        throw new AssertionError("Only " + waiting + " of " + count + " requests wait for the row");
    }

    private Future<Integer> send(ExecutorService pool, MockHttpServletRequestBuilder request) {
        return pool.submit(() -> mvc.perform(request).andReturn().getResponse().getStatus());
    }

    private static int answer(Future<Integer> sent) throws Exception {
        return sent.get(30, TimeUnit.SECONDS);
    }

    private List<String> archivedEvents() {
        return events.stream(IssueArchived.class).map(e -> e.key() + " by " + e.by() + " with " + e.with()).toList();
    }

    private List<String> restoredEvents() {
        return events.stream(IssueRestored.class).map(e -> e.key() + " by " + e.by() + " with " + e.with()).toList();
    }

    private void subtask(String parent, String summary) throws Exception {
        issue("{\"type\":\"subtask\",\"summary\":\"" + summary + "\",\"parent\":\"" + parent + "\"}");
    }

    /**
     * Sends the two requests one after the other while the test holds the rows of {@code held}, each one only when the
     * one before waits, then lets them go: they overlap, and the first one takes a row that both want first.
     */
    private List<Integer> atOnce(MockHttpServletRequestBuilder first, MockHttpServletRequestBuilder second,
                                 String... held) throws Exception {
        TestInfrastructure.awaitListeners(jdbc);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> sent = transactions.execute(status -> {
                for (String key : held) {
                    hold(key);
                }
                Future<Integer> one = send(pool, first);
                awaitWaiting(1);
                Future<Integer> two = send(pool, second);
                awaitWaiting(2);
                return List.of(one, two);
            });
            return List.of(answer(sent.get(0)), answer(sent.get(1)));
        } finally {
            pool.shutdownNow();
            TestInfrastructure.awaitListeners(jdbc);
        }
    }

    /** Sends the request while the test holds the row of {@code held}: it must answer without waiting for it. */
    private int whileHeld(String held, MockHttpServletRequestBuilder request) throws Exception {
        TestInfrastructure.awaitListeners(jdbc);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            return transactions.execute(status -> {
                hold(held);
                try {
                    return send(pool, request).get(10, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new AssertionError("The request waits for the row of " + held, e);
                }
            });
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void subtasksFollowTheirParentAndComeBackWithIt() throws Exception {
        subtask("ODT-1", "Form");
        subtask("ODT-1", "Mail");
        mvc.perform(archive("ODT-3", version("ODT-3"))).andExpect(status().isOk());
        Map<String, Object> alone = row("ODT-3");
        events.clear();

        mvc.perform(archive("ODT-1", version("ODT-1"))).andExpect(status().isOk());
        assertThat(archivedEvents()).containsExactly("ODT-1 by mario with null", "ODT-2 by mario with ODT-1");
        assertThat(row("ODT-2")).containsEntry("archived_by", "mario").containsEntry("archived_with", id("ODT-1"))
                .containsEntry("archived_at", row("ODT-1").get("archived_at"));
        assertThat(row("ODT-3")).isEqualTo(alone);
        assertThat(keys("project = ODT")).isEmpty();
        assertThat(keys("archived = true ORDER BY key")).containsExactly("ODT-1", "ODT-2", "ODT-3");

        mvc.perform(restore("ODT-1", version("ODT-1"))).andExpect(status().isOk());
        assertThat(restoredEvents()).containsExactly("ODT-1 by mario with null", "ODT-2 by mario with ODT-1");
        assertThat(row("ODT-2")).containsEntry("archived_at", null).containsEntry("archived_by", null)
                .containsEntry("archived_with", null);
        assertThat(row("ODT-3")).isEqualTo(alone);
        assertThat(keys("ORDER BY key")).containsExactly("ODT-1", "ODT-2");
        assertThat(keys("archived = true")).containsExactly("ODT-3");
    }

    @Test
    void aSubtaskIsArchivedAloneAndRestoredOnlyUnderAnActiveParent() throws Exception {
        subtask("ODT-1", "Form");
        subtask("ODT-1", "Mail");
        mvc.perform(archive("ODT-2", version("ODT-2"))).andExpect(status().isOk())
                .andExpect(jsonPath("$._perm.restore").value(true));
        assertThat(row("ODT-2")).containsEntry("archived_with", null);
        assertThat(row("ODT-1")).containsEntry("archived_at", null);
        assertThat(row("ODT-3")).containsEntry("archived_at", null);
        mvc.perform(restore("ODT-2", version("ODT-2"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.archived").value(false));
        assertThat(archivedEvents()).containsExactly("ODT-2 by mario with null");
        assertThat(restoredEvents()).containsExactly("ODT-2 by mario with null");

        // ODT-2 archived alone, ODT-3 with the story: neither comes back before it.
        mvc.perform(archive("ODT-2", version("ODT-2"))).andExpect(status().isOk());
        mvc.perform(archive("ODT-1", version("ODT-1"))).andExpect(status().isOk());
        for (String key : List.of("ODT-2", "ODT-3")) {
            Map<String, Object> before = row(key);
            mvc.perform(as(get("/api/issues/" + key), mario))
                    .andExpect(jsonPath("$._perm.restore").value(false))
                    .andExpect(jsonPath("$._perm.archive").value(false));
            mvc.perform(restore(key, version(key))).andExpect(status().isConflict()).andExpect(jsonPath("$.title")
                    .value("The subtask is restored after its parent: restore ODT-1 first"));
            // Before the version, as the other conflicts.
            mvc.perform(restore(key, 99)).andExpect(status().isConflict());
            assertThat(row(key)).isEqualTo(before);
        }
        mvc.perform(restore("ODT-1", version("ODT-1"))).andExpect(status().isOk());
        mvc.perform(as(get("/api/issues/ODT-2"), mario))
                .andExpect(jsonPath("$.archived").value(true))
                .andExpect(jsonPath("$._perm.restore").value(true));
        mvc.perform(restore("ODT-2", version("ODT-2"))).andExpect(status().isOk());
        assertThat(keys("ORDER BY key")).containsExactly("ODT-1", "ODT-2", "ODT-3");
    }

    @Test
    void anEpicIsArchivedAloneWithoutTakingItsChildren() throws Exception {
        issue("{\"type\":\"epic\",\"summary\":\"Sign in\"}");
        issue("{\"type\":\"story\",\"summary\":\"Password\",\"parent\":\"ODT-2\"}");
        issue("{\"type\":\"story\",\"summary\":\"Passkey\",\"parent\":\"ODT-2\"}");
        Map<String, Object> first = row("ODT-3");
        Map<String, Object> second = row("ODT-4");
        int epic = version("ODT-2");

        assertThat(whileHeld("ODT-3", archive("ODT-2", epic))).isEqualTo(200);
        assertThat(archivedEvents()).containsExactly("ODT-2 by mario with null");
        assertThat(row("ODT-3")).isEqualTo(first);
        assertThat(row("ODT-4")).isEqualTo(second);
        assertThat(keys("ORDER BY key")).containsExactly("ODT-1", "ODT-3", "ODT-4");
        mvc.perform(as(get("/api/issues/ODT-3"), mario)).andExpect(jsonPath("$.parentKey").value("ODT-2"))
                .andExpect(jsonPath("$.archived").value(false));
        // Sent with the parent it has, as a form does, the story stays editable.
        mvc.perform(as(patch("/api/issues/ODT-3"), mario).content(
                        "{\"summary\":\"Passwords\",\"version\":" + version("ODT-3") + "}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.parentKey").value("ODT-2"));
        Map<String, Object> edited = row("ODT-3");

        assertThat(whileHeld("ODT-3", restore("ODT-2", epic + 1))).isEqualTo(200);
        assertThat(restoredEvents()).containsExactly("ODT-2 by mario with null");
        assertThat(row("ODT-3")).isEqualTo(edited);
        assertThat(row("ODT-4")).isEqualTo(second);
    }

    @Test
    void ofTwoArchivesAtOnceOneFindsItArchived() throws Exception {
        subtask("ODT-1", "Form");
        int version = version("ODT-1");
        assertThat(atOnce(archive("ODT-1", version), archive("ODT-1", version), "ODT-1"))
                .containsExactlyInAnyOrder(200, 409);
        assertThat(row("ODT-1")).containsEntry("archived_by", "mario").containsEntry("version", (long) version + 1);
        assertThat(row("ODT-2")).containsEntry("archived_with", id("ODT-1")).containsEntry("version", 1L);
        assertThat(archivedEvents()).containsExactly("ODT-1 by mario with null", "ODT-2 by mario with ODT-1");
    }

    @Test
    void anEditAndAnArchiveAtOnceDoNotBothPass() throws Exception {
        int version = version("ODT-1");
        MockHttpServletRequestBuilder edit = as(patch("/api/issues/ODT-1"), luisa)
                .content("{\"summary\":\"Changed\",\"version\":" + version + "}");
        assertThat(atOnce(archive("ODT-1", version), edit, "ODT-1")).containsExactly(200, 409);
        assertThat(row("ODT-1")).containsEntry("summary", "Login fails").containsEntry("archived_by", "mario")
                .containsEntry("version", (long) version + 1);
        assertThat(archivedEvents()).hasSize(1);

        mvc.perform(restore("ODT-1", version + 1)).andExpect(status().isOk());
        events.clear();
        edit = as(patch("/api/issues/ODT-1"), luisa)
                .content("{\"summary\":\"Changed\",\"version\":" + (version + 2) + "}");
        assertThat(atOnce(edit, archive("ODT-1", version + 2), "ODT-1")).containsExactly(200, 412);
        assertThat(row("ODT-1")).containsEntry("summary", "Changed").containsEntry("archived_at", null)
                .containsEntry("version", (long) version + 3);
        assertThat(archivedEvents()).isEmpty();
    }

    @Test
    void twoEditsAtOnceDoNotBothPass() throws Exception {
        int version = version("ODT-1");
        String sent = "{\"summary\":\"Changed\",\"version\":" + version + "}";
        assertThat(atOnce(as(patch("/api/issues/ODT-1"), luisa).content(sent),
                as(patch("/api/issues/ODT-1"), mario).content("{\"summary\":\"Other\",\"version\":" + version + "}"),
                "ODT-1"))
                .containsExactly(200, 412);
        assertThat(row("ODT-1")).containsEntry("summary", "Changed").containsEntry("version", (long) version + 1);
    }

    @Test
    void requestsAboutTheSameRowsEndWithoutADeadlock() throws Exception {
        issue("{\"type\":\"epic\",\"summary\":\"Sign in\"}");
        issue("{\"type\":\"story\",\"summary\":\"Password\",\"parent\":\"ODT-2\"}");
        issue("{\"type\":\"story\",\"summary\":\"Passkey\",\"parent\":\"ODT-2\"}");
        subtask("ODT-1", "Form");
        subtask("ODT-3", "Field");
        subtask("ODT-4", "Button");
        // Two stories of one epic, each with its subtask.
        assertThat(atOnce(archive("ODT-3", version("ODT-3")), archive("ODT-4", version("ODT-4")), "ODT-6", "ODT-7"))
                .containsExactly(200, 200);
        assertThat(keys("archived = true ORDER BY key")).containsExactly("ODT-3", "ODT-4", "ODT-6", "ODT-7");
        assertThat(archivedEvents()).hasSize(4);
        events.clear();

        // A story and its subtask, in both orders.
        assertThat(atOnce(archive("ODT-1", version("ODT-1")), archive("ODT-5", version("ODT-5")), "ODT-5"))
                .containsExactly(200, 409);
        assertThat(row("ODT-5")).containsEntry("archived_with", id("ODT-1"));
        assertThat(archivedEvents()).containsExactly("ODT-1 by mario with null", "ODT-5 by mario with ODT-1");
        mvc.perform(restore("ODT-1", version("ODT-1"))).andExpect(status().isOk());
        events.clear();
        assertThat(atOnce(archive("ODT-5", version("ODT-5")), archive("ODT-1", version("ODT-1")), "ODT-5"))
                .containsExactly(200, 200);
        assertThat(row("ODT-5")).containsEntry("archived_with", null).containsEntry("archived_by", "mario");
        assertThat(row("ODT-1")).containsEntry("archived_by", "mario");
        assertThat(archivedEvents()).containsExactlyInAnyOrder("ODT-5 by mario with null",
                "ODT-1 by mario with null");

        // The restore of a subtask takes its parent too.
        mvc.perform(restore("ODT-1", version("ODT-1"))).andExpect(status().isOk());
        assertThat(atOnce(restore("ODT-5", version("ODT-5")), archive("ODT-1", version("ODT-1")), "ODT-5"))
                .containsExactly(200, 200);
        assertThat(row("ODT-5")).containsEntry("archived_with", id("ODT-1"));
        mvc.perform(restore("ODT-1", version("ODT-1"))).andExpect(status().isOk());
        mvc.perform(archive("ODT-5", version("ODT-5"))).andExpect(status().isOk());
        assertThat(atOnce(archive("ODT-1", version("ODT-1")), restore("ODT-5", version("ODT-5")), "ODT-5"))
                .containsExactly(200, 409);
    }

    @Test
    void anIssueIsArchivedFoundAgainAndRestored() throws Exception {
        issue("{\"summary\":\"Checkout\"}");
        TestInfrastructure.awaitListeners(jdbc);
        mvc.perform(as(get("/api/issues/ODT-1"), mario))
                .andExpect(jsonPath("$.archived").value(false))
                .andExpect(jsonPath("$._perm.archive").value(true))
                .andExpect(jsonPath("$._perm.restore").value(false));
        int version = version("ODT-1");
        String before = untouched("ODT-1");

        mvc.perform(archive("ODT-1", version)).andExpect(status().isOk())
                .andExpect(jsonPath("$.key").value("ODT-1"))
                .andExpect(jsonPath("$.archived").value(true))
                .andExpect(jsonPath("$.archivedAt").isNotEmpty())
                .andExpect(jsonPath("$.archivedBy").value("mario"))
                .andExpect(jsonPath("$.status").value("todo"))
                .andExpect(jsonPath("$.version").value(version + 1))
                .andExpect(jsonPath("$._perm.archive").value(false))
                .andExpect(jsonPath("$._perm.restore").value(true));
        assertThat(row("ODT-1")).containsEntry("archived_by", "mario").containsEntry("archived_with", null)
                .containsEntry("status", "todo").containsEntry("summary", "Login fails");
        assertThat(archivedEvents()).containsExactly("ODT-1 by mario with null");
        assertThat(untouched("ODT-1")).isEqualTo(before);

        assertThat(keys("")).containsExactly("ODT-2");
        assertThat(keys("project = ODT")).containsExactly("ODT-2");
        assertThat(keys("archived = true")).containsExactly("ODT-1");
        assertThat(keys("archived IN (true, false) ORDER BY key")).containsExactly("ODT-1", "ODT-2");
        assertThat(keys("archived = false")).containsExactly("ODT-2");
        assertThat(keys("archived != true")).containsExactly("ODT-2");
        assertThat(keys("NOT archived = true")).containsExactly("ODT-2");

        // Read-only: refused also with the version read before the archive, and nothing changes.
        for (int read : List.of(version + 1, version)) {
            mvc.perform(as(patch("/api/issues/ODT-1"), mario)
                            .content("{\"summary\":\"Changed\",\"version\":" + read + "}"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.title").value(REFUSED));
            mvc.perform(as(put("/api/issues/ODT-1"), mario)
                            .content("{\"type\":\"story\",\"summary\":\"Changed\",\"priority\":\"high\",\"version\":"
                                    + read + "}"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.title").value(REFUSED));
        }
        assertThat(row("ODT-1")).containsEntry("summary", "Login fails").containsEntry("version", (long) version + 1);

        mvc.perform(restore("ODT-1", version + 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.archived").value(false))
                .andExpect(jsonPath("$.archivedAt").doesNotExist())
                .andExpect(jsonPath("$.archivedBy").doesNotExist())
                .andExpect(jsonPath("$.status").value("todo"))
                .andExpect(jsonPath("$.version").value(version + 2))
                .andExpect(jsonPath("$._perm.archive").value(true))
                .andExpect(jsonPath("$._perm.restore").value(false));
        assertThat(row("ODT-1")).containsEntry("archived_at", null).containsEntry("archived_by", null);
        assertThat(restoredEvents()).containsExactly("ODT-1 by mario with null");
        assertThat(untouched("ODT-1")).isEqualTo(before);

        assertThat(keys("ORDER BY key")).containsExactly("ODT-1", "ODT-2");
        assertThat(keys("project = ODT ORDER BY key")).containsExactly("ODT-1", "ODT-2");
        assertThat(keys("archived = true")).isEmpty();
        assertThat(keys("archived IN (true, false) ORDER BY key")).containsExactly("ODT-1", "ODT-2");
        assertThat(keys("archived = false ORDER BY key")).containsExactly("ODT-1", "ODT-2");
        assertThat(keys("archived != true ORDER BY key")).containsExactly("ODT-1", "ODT-2");
        assertThat(keys("NOT archived = true ORDER BY key")).containsExactly("ODT-1", "ODT-2");
        mvc.perform(as(patch("/api/issues/ODT-1"), mario)
                        .content("{\"summary\":\"Changed\",\"version\":" + (version + 2) + "}"))
                .andExpect(status().isOk());
    }

    @Test
    void theIndexIsWrittenInTheTransactionOfTheArchiveAndOfTheRestore() throws Exception {
        // Which transaction wrote the row of the index, each time: the listeners after the commit write in their own.
        jdbc.execute("CREATE TABLE public.doc_written (txid bigint, issue_id uuid)");
        jdbc.execute("CREATE FUNCTION public.doc_written() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN "
                + "INSERT INTO public.doc_written VALUES (txid_current(), NEW.issue_id); RETURN NEW; END $$");
        jdbc.execute("CREATE TRIGGER doc_written AFTER INSERT OR UPDATE ON odt_search.issue_doc "
                + "FOR EACH ROW EXECUTE FUNCTION public.doc_written()");
        try {
            String together = "SELECT count(*) FROM public.doc_written w JOIN odt_issue.issue i ON i.id = w.issue_id "
                    + "WHERE w.txid::text = i.xmin::text AND i.id = ?";
            mvc.perform(archive("ODT-1", version("ODT-1"))).andExpect(status().isOk());
            assertThat(jdbc.queryForObject(together, Integer.class, id("ODT-1"))).isEqualTo(1);
            mvc.perform(restore("ODT-1", version("ODT-1"))).andExpect(status().isOk());
            assertThat(jdbc.queryForObject(together, Integer.class, id("ODT-1"))).isEqualTo(1);
        } finally {
            TestInfrastructure.awaitListeners(jdbc);
            jdbc.execute("DROP TRIGGER doc_written ON odt_search.issue_doc");
            jdbc.execute("DROP FUNCTION public.doc_written()");
            jdbc.execute("DROP TABLE public.doc_written");
        }
    }

    @Test
    void withoutThePermissionNobodyArchives() throws Exception {
        ArchivePermission.take(schemes, jdbc);
        int version = version("ODT-1");
        for (SessionAuthentication who : List.of(mario, luisa, paola)) {
            mvc.perform(as(post("/api/issues/ODT-1/archive"), who).content("{\"version\":" + version + "}"))
                    .andExpect(status().isForbidden());
            mvc.perform(as(post("/api/issues/ODT-1/restore"), who).content("{\"version\":" + version + "}"))
                    .andExpect(status().isForbidden());
            mvc.perform(as(get("/api/issues/ODT-1"), who))
                    .andExpect(jsonPath("$._perm.archive").value(false))
                    .andExpect(jsonPath("$._perm.restore").value(false));
        }
        assertThat(row("ODT-1")).containsEntry("archived_at", null).containsEntry("version", (long) version);
    }

    @Test
    void onlyWhoMayArchivesWhatTheySee() throws Exception {
        int version = version("ODT-1");
        String sent = "{\"version\":" + version + "}";
        for (String command : List.of("/archive", "/restore")) {
            mvc.perform(as(post("/api/issues/ODT-1" + command), luisa).content(sent)).andExpect(status().isForbidden());
            mvc.perform(as(post("/api/issues/ODT-1" + command), paola).content(sent)).andExpect(status().isForbidden());
            mvc.perform(as(post("/api/issues/ODT-1" + command), ugo).content(sent)).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.title").value("Issue not found"));
        }
        // Outside the security level of the issue it is not found, as a key that does not exist (ADR-34).
        mvc.perform(as(post("/api/projects/ODT/security-levels"), mario)
                        .content("{\"name\":\"Mario\",\"members\":\"user:mario\"}"))
                .andExpect(status().isCreated());
        mvc.perform(as(patch("/api/issues/ODT-1"), mario)
                        .content("{\"securityLevel\":\"Mario\",\"version\":" + version + "}"))
                .andExpect(status().isOk());
        for (String command : List.of("/archive", "/restore")) {
            for (String key : List.of("ODT-1", "ODT-99")) {
                mvc.perform(as(post("/api/issues/" + key + command), luisa).content("{\"version\":" + (version + 1) + "}"))
                        .andExpect(status().isNotFound()).andExpect(jsonPath("$.title").value("Issue not found"));
            }
        }
        assertThat(row("ODT-1")).containsEntry("archived_at", null);
    }

    @Test
    void theStateAndTheVersionAreChecked() throws Exception {
        int version = version("ODT-1");
        mvc.perform(restore("ODT-1", version)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("The issue is not archived"));
        for (String sent : List.of("{\"version\":" + (version + 5) + "}", "{}", "{\"version\":null}", "")) {
            mvc.perform(as(post("/api/issues/ODT-1/archive"), mario).content(sent))
                    .andExpect(status().isPreconditionFailed());
        }
        // Without a body nor a type of one; and no reason is taken.
        mvc.perform(post("/api/issues/ODT-1/archive").with(authentication(mario)).with(csrf()).header("Origin", ORIGIN))
                .andExpect(status().isPreconditionFailed());
        mvc.perform(as(post("/api/issues/ODT-1/archive"), mario)
                        .content("{\"version\":" + version + ",\"reason\":\"old\"}"))
                .andExpect(status().isBadRequest());
        assertThat(row("ODT-1")).containsEntry("archived_at", null).containsEntry("version", (long) version);
        assertThat(archivedEvents()).isEmpty();

        mvc.perform(archive("ODT-1", version)).andExpect(status().isOk());
        Map<String, Object> archived = row("ODT-1");
        // Already so comes before the version, old or new.
        for (int read : List.of(version, version + 1)) {
            mvc.perform(archive("ODT-1", read)).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.title").value("The issue is already archived"));
        }
        for (String sent : List.of("{\"version\":" + version + "}", "{}", "")) {
            mvc.perform(as(post("/api/issues/ODT-1/restore"), mario).content(sent))
                    .andExpect(status().isPreconditionFailed());
        }
        assertThat(row("ODT-1")).isEqualTo(archived);
    }

    @Test
    void anIssueInAnyStatusIsArchived() throws Exception {
        issue("{\"summary\":\"Started\"}");
        issue("{\"summary\":\"Finished\"}");
        transition("ODT-2", "start");
        transition("ODT-3", "start");
        transition("ODT-3", "finish");
        Map<String, String> statuses = Map.of("ODT-1", "todo", "ODT-2", "in_progress", "ODT-3", "done");
        for (Map.Entry<String, String> one : statuses.entrySet()) {
            mvc.perform(archive(one.getKey(), version(one.getKey()))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.archived").value(true))
                    .andExpect(jsonPath("$.status").value(one.getValue()));
            assertThat(row(one.getKey())).containsEntry("status", one.getValue());
        }
        assertThat(keys("project = ODT")).isEmpty();
        assertThat(keys("archived = true")).hasSize(3);
    }

    @Test
    void anIssueDeletedWhileTheArchiveWaitsIsNotFound() throws Exception {
        int version = version("ODT-1");
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Integer> sent = transactions.execute(status -> {
                hold("ODT-1");
                Future<Integer> archive = send(pool, archive("ODT-1", version));
                awaitWaiting(1);
                jdbc.update("DELETE FROM odt_issue.issue WHERE id = ?", id("ODT-1"));
                return archive;
            });
            assertThat(answer(sent)).isEqualTo(404);
            assertThat(archivedEvents()).isEmpty();
        } finally {
            pool.shutdownNow();
        }
    }
}
