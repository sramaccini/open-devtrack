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
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueArchived;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueChanged;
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
 * developer, paola a viewer; ugo is in another tenant. The default permission scheme gives {@code odt.issue.archive}
 * to the admins only.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql("/project/users.sql")
@RecordApplicationEvents
class ArchiveApiTest {

    private static final String ORIGIN = "http://localhost:8090";
    private static final String REFUSED = "The issue is archived: restore it first";
    private static final String PARENT_REFUSED = "The parent is archived: restore it first";
    private static final String LINKED_REFUSED = "The linked issue is archived: restore it first";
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
        return atOnce(() -> {
            for (String key : held) {
                hold(key);
            }
        }, first, second);
    }

    private List<Integer> atOnce(Runnable held, MockHttpServletRequestBuilder first,
                                 MockHttpServletRequestBuilder second) throws Exception {
        TestInfrastructure.awaitListeners(jdbc);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> sent = transactions.execute(status -> {
                held.run();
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

    /** Every column of the issue, its version included. */
    private String whole(String key) {
        return jdbc.queryForObject("SELECT to_jsonb(i)::text FROM odt_issue.issue i WHERE id = ?", String.class, id(key));
    }

    /** The request answers 409 with this title, and nothing of the issue of {@code key} changes. */
    private void refused(MockHttpServletRequestBuilder request, String title, String key) throws Exception {
        String before = whole(key);
        mvc.perform(request).andExpect(status().isConflict()).andExpect(jsonPath("$.title").value(title));
        assertThat(whole(key)).isEqualTo(before);
    }

    private int count(String table, String key) {
        String where = table.equals("issue_link") ? "from_id = ? OR to_id = ?" : "issue_id = ? OR issue_id = ?";
        return jdbc.queryForObject("SELECT count(*) FROM odt_issue." + table + " WHERE " + where, Integer.class,
                id(key), id(key));
    }

    private MockHttpServletRequestBuilder link(String from, String relation, String to) {
        return as(post("/api/issues/" + from + "/links"), mario)
                .content("{\"relation\":\"" + relation + "\",\"issue\":\"" + to + "\"}");
    }

    private String firstLink(String key) throws Exception {
        return JsonPath.read(mvc.perform(as(get("/api/issues/" + key + "/links"), mario)).andReturn().getResponse()
                .getContentAsString(), "$[0].id");
    }

    private void project(String key) throws Exception {
        mvc.perform(as(post("/api/projects"), mario).content("{\"key\":\"" + key + "\",\"name\":\"" + key + "\"}"))
                .andExpect(status().isCreated());
    }

    private void archived(String key) throws Exception {
        mvc.perform(archive(key, version(key))).andExpect(status().isOk());
    }

    /** The keys of {@code _perm} that are true for the user on the issue. */
    private List<String> allowed(String key, SessionAuthentication who) throws Exception {
        Map<String, Boolean> perm = JsonPath.read(mvc.perform(as(get("/api/issues/" + key), who))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$._perm");
        return perm.entrySet().stream().filter(Map.Entry::getValue).map(Map.Entry::getKey).sorted().toList();
    }

    /** Holds the row of the project ODT, so that a new issue of it waits for its number. */
    private void holdProject() {
        jdbc.queryForObject("SELECT id FROM odt_project.project WHERE tenant_id = 'ALPHA' AND project_key = 'ODT' "
                + "FOR NO KEY UPDATE", UUID.class);
    }

    @Test
    void everyWriteOfTheModuleRefusesAnArchivedIssue() throws Exception {
        project("WEB");
        issue("{\"summary\":\"Checkout\"}");
        issue("{\"summary\":\"Basket\"}");
        issue("{\"summary\":\"Payment\"}");
        mvc.perform(link("ODT-1", "blocks", "ODT-2")).andExpect(status().isCreated());
        String link = firstLink("ODT-1");
        mvc.perform(as(put("/api/issues/ODT-1/flag"), mario)).andExpect(status().isNoContent());
        mvc.perform(as(post("/api/issues/ODT-1/votes"), luisa)).andExpect(status().isNoContent());
        archived("ODT-1");
        archived("ODT-4");
        int version = version("ODT-1");
        TestInfrastructure.awaitListeners(jdbc);
        events.clear();

        String full = "{\"type\":\"story\",\"summary\":\"Changed\",\"priority\":\"high\",\"version\":" + version + "}";
        String move = "{\"project\":\"WEB\",\"version\":" + version + "}";
        for (MockHttpServletRequestBuilder request : List.of(
                as(post("/api/issues/ODT-1/transitions"), mario)
                        .content("{\"transition\":\"start\",\"version\":" + version + "}"),
                as(put("/api/issues/ODT-1/flag"), mario),
                as(delete("/api/issues/ODT-1/flag"), mario),
                as(post("/api/issues/ODT-1/votes"), luisa),
                as(delete("/api/issues/ODT-1/votes/me"), luisa),
                link("ODT-1", "relates", "ODT-3"),
                as(delete("/api/issues/ODT-1/links/" + link), mario),
                as(post("/api/issues/ODT-1/move"), mario).content(move),
                as(post("/api/issues/ODT-1/move"), mario).content("{\"project\":\"WEB\",\"dryRun\":true}"),
                as(put("/api/issues/ODT-1"), mario).content(full),
                as(patch("/api/issues/ODT-1"), mario).content("{\"summary\":\"Changed\",\"version\":" + version + "}"),
                // The 409 comes before the checks of the body.
                as(patch("/api/issues/ODT-1"), mario).content("{\"type\":null,\"version\":" + version + "}"),
                as(patch("/api/issues/ODT-1"), mario).content("{\"reporter\":\"nobody\",\"version\":" + version + "}"),
                as(patch("/api/issues/ODT-1"), mario).content("{\"reporter\":null,\"version\":" + version + "}"))) {
            refused(request, REFUSED, "ODT-1");
        }
        // The flag it has not: the same refusal, though there is nothing to change.
        refused(as(delete("/api/issues/ODT-4/flag"), mario), REFUSED, "ODT-4");
        assertThat(count("issue_link", "ODT-1")).isEqualTo(1);
        assertThat(count("vote", "ODT-1")).isEqualTo(1);
        assertThat(events.stream(IssueChanged.class)).isEmpty();
        mvc.perform(as(get("/api/issues/ODT-1/transitions"), mario)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        // Who may not do it is still told so, and who does not see it is told nothing.
        mvc.perform(as(put("/api/issues/ODT-1/flag"), paola)).andExpect(status().isForbidden());
        mvc.perform(as(patch("/api/issues/ODT-1"), paola).content("{\"version\":" + version + "}"))
                .andExpect(status().isForbidden());
        mvc.perform(as(patch("/api/issues/ODT-1"), luisa).content("{\"reporter\":\"luisa\",\"version\":" + version + "}"))
                .andExpect(status().isForbidden());
        mvc.perform(as(post("/api/issues/ODT-1/transitions"), paola)
                        .content("{\"transition\":\"start\",\"version\":" + version + "}"))
                .andExpect(status().isForbidden());
        mvc.perform(as(post("/api/issues/ODT-1/move"), luisa).content(move)).andExpect(status().isForbidden());
        mvc.perform(as(put("/api/issues/ODT-1/flag"), ugo)).andExpect(status().isNotFound());
    }

    @Test
    void whatStaysPossibleOnAnArchivedIssue() throws Exception {
        issue("{\"summary\":\"Checkout\"}");
        mvc.perform(link("ODT-1", "blocks", "ODT-2")).andExpect(status().isCreated());
        archived("ODT-1");

        assertThat(allowed("ODT-1", mario)).containsExactly("clone", "delete", "restore", "watchers");
        assertThat(allowed("ODT-1", luisa)).containsExactly("clone", "watchers");
        assertThat(allowed("ODT-1", paola)).isEmpty();
        assertThat(allowed("ODT-2", mario)).contains("edit", "transition", "watchers", "child", "worklog", "move");
        assertThat(allowed("ODT-2", paola)).doesNotContain("watchers");

        mvc.perform(as(post("/api/issues/ODT-1/share"), paola).content("{\"users\":[\"luisa\"]}"))
                .andExpect(status().isNoContent());
        mvc.perform(as(post("/api/issues/ODT-1/watchers"), paola).content("{}")).andExpect(status().isNoContent());
        mvc.perform(as(delete("/api/issues/ODT-1/watchers/me"), paola)).andExpect(status().isNoContent());
        mvc.perform(as(post("/api/issues/ODT-1/watchers"), luisa).content("{\"username\":\"paola\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(as(delete("/api/issues/ODT-1/watchers/paola"), luisa)).andExpect(status().isNoContent());
        for (String read : List.of("", "/children", "/links", "/watchers", "/votes", "/fields", "/workflow",
                "/export?format=json", "/export?format=docx", "/export?format=odt", "/history")) {
            mvc.perform(as(get("/api/issues/ODT-1" + read), paola)).andExpect(status().isOk());
        }
        mvc.perform(as(post("/api/issues/ODT-1/clone"), luisa)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.key").value("ODT-3"))
                .andExpect(jsonPath("$.archived").value(false));
        mvc.perform(as(delete("/api/issues/ODT-1"), mario)).andExpect(status().isNoContent());
        mvc.perform(as(get("/api/issues/ODT-1"), mario)).andExpect(status().isNotFound());
    }

    @Test
    void noNewChildGoesUnderAnArchivedParent() throws Exception {
        issue("{\"type\":\"epic\",\"summary\":\"Sign in\"}");
        issue("{\"summary\":\"Password\"}");
        issue("{\"summary\":\"Passkey\"}");
        archived("ODT-1");
        archived("ODT-2");
        archived("ODT-4");
        int issues = jdbc.queryForObject("SELECT count(*) FROM odt_issue.issue", Integer.class);

        for (String body : List.of("{\"type\":\"subtask\",\"summary\":\"Form\",\"parent\":\"ODT-1\"}",
                "{\"type\":\"story\",\"summary\":\"Form\",\"parent\":\"ODT-2\"}")) {
            mvc.perform(as(post("/api/projects/ODT/issues"), mario).content(body)).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.title").value(PARENT_REFUSED));
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_issue.issue", Integer.class)).isEqualTo(issues);

        int version = version("ODT-3");
        refused(as(patch("/api/issues/ODT-3"), mario)
                .content("{\"parent\":\"ODT-2\",\"version\":" + version + "}"), PARENT_REFUSED, "ODT-3");
        refused(as(put("/api/issues/ODT-3"), mario).content("{\"type\":\"task\",\"summary\":\"Password\","
                + "\"parent\":\"ODT-2\",\"version\":" + version + "}"), PARENT_REFUSED, "ODT-3");
        refused(as(patch("/api/issues/ODT-3"), mario).content("{\"type\":\"subtask\",\"parent\":\"ODT-1\","
                + "\"version\":" + version + "}"), PARENT_REFUSED, "ODT-3");
        // The issue is told archived before its new parent.
        refused(as(patch("/api/issues/ODT-4"), mario)
                .content("{\"parent\":\"ODT-2\",\"version\":" + version("ODT-4") + "}"), REFUSED, "ODT-4");

        // Several at once, all or none: the archived epic, or one archived issue of the list, the first of the request.
        issue("{\"type\":\"epic\",\"summary\":\"Payments\"}");
        String free = whole("ODT-3");
        mvc.perform(as(post("/api/projects/ODT/epic"), mario).content("{\"issues\":[\"ODT-3\"],\"epic\":\"ODT-2\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.title").value("ODT-2 is archived: restore it first"));
        for (String epic : List.of(",\"epic\":\"ODT-5\"", "")) {
            mvc.perform(as(post("/api/projects/ODT/epic"), mario)
                            .content("{\"issues\":[\"ODT-3\",\"ODT-4\",\"ODT-1\"]" + epic + "}"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.title").value("ODT-4 is archived: restore it first"));
        }
        assertThat(whole("ODT-3")).isEqualTo(free);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_issue.issue WHERE parent_id IS NOT NULL", Integer.class))
                .isZero();
    }

    @Test
    void aStoryOfAnArchivedEpicIsStillEditedAndLeavesIt() throws Exception {
        issue("{\"type\":\"epic\",\"summary\":\"Sign in\"}");
        issue("{\"type\":\"story\",\"summary\":\"Password\",\"parent\":\"ODT-2\"}");
        issue("{\"type\":\"story\",\"summary\":\"Passkey\",\"parent\":\"ODT-2\"}");
        archived("ODT-2");

        // The parent it has, sent again as a form does, is no new tie.
        mvc.perform(as(put("/api/issues/ODT-3"), mario).content("{\"type\":\"story\",\"summary\":\"Passwords\","
                        + "\"parent\":\"ODT-2\",\"version\":" + version("ODT-3") + "}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.parentKey").value("ODT-2"));
        mvc.perform(as(patch("/api/issues/ODT-3"), mario)
                        .content("{\"parent\":\"ODT-2\",\"priority\":\"high\",\"version\":" + version("ODT-3") + "}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.parentKey").value("ODT-2"));
        mvc.perform(as(post("/api/projects/ODT/epic"), mario).content("{\"issues\":[\"ODT-3\"],\"epic\":\"ODT-2\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.changed").value(0));

        mvc.perform(as(patch("/api/issues/ODT-3"), mario)
                        .content("{\"parent\":\"\",\"version\":" + version("ODT-3") + "}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.parent").doesNotExist());
        mvc.perform(as(post("/api/projects/ODT/epic"), mario).content("{\"issues\":[\"ODT-4\"]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.changed").value(1));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_issue.issue WHERE parent_id IS NOT NULL", Integer.class))
                .isZero();
        // Once out, going back is a new tie.
        refused(as(patch("/api/issues/ODT-3"), mario)
                .content("{\"parent\":\"ODT-2\",\"version\":" + version("ODT-3") + "}"), PARENT_REFUSED, "ODT-3");
        mvc.perform(as(post("/api/projects/ODT/epic"), mario).content("{\"issues\":[\"ODT-4\"],\"epic\":\"ODT-2\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.title").value("ODT-2 is archived: restore it first"));
    }

    @Test
    void noNewLinkReachesAnArchivedIssue() throws Exception {
        issue("{\"summary\":\"Checkout\"}");
        issue("{\"summary\":\"Basket\"}");
        mvc.perform(link("ODT-1", "blocks", "ODT-2")).andExpect(status().isCreated());
        String link = firstLink("ODT-1");
        archived("ODT-2");

        refused(link("ODT-1", "relates", "ODT-2"), LINKED_REFUSED, "ODT-2");
        refused(link("ODT-3", "blocks", "ODT-2"), LINKED_REFUSED, "ODT-2");
        refused(link("ODT-2", "relates", "ODT-3"), REFUSED, "ODT-2");
        refused(as(delete("/api/issues/ODT-2/links/" + link), mario), REFUSED, "ODT-2");
        assertThat(count("issue_link", "ODT-2")).isEqualTo(1);

        mvc.perform(as(get("/api/issues/ODT-2/links"), mario))
                .andExpect(jsonPath("$[0].archived").value(false))
                .andExpect(jsonPath("$[0]._perm.delete").value(false));
        mvc.perform(as(get("/api/issues/ODT-1/links"), mario))
                .andExpect(jsonPath("$[0].archived").value(true))
                .andExpect(jsonPath("$[0]._perm.delete").value(true));
        mvc.perform(as(delete("/api/issues/ODT-1/links/" + link), mario)).andExpect(status().isNoContent());
        assertThat(count("issue_link", "ODT-2")).isZero();
    }

    @Test
    void theCloneOfAnIssueTakesNoArchivedParent() throws Exception {
        issue("{\"type\":\"epic\",\"summary\":\"Sign in\"}");
        issue("{\"type\":\"story\",\"summary\":\"Password\",\"parent\":\"ODT-2\"}");
        subtask("ODT-1", "Form");
        subtask("ODT-1", "Mail");
        archived("ODT-2");

        mvc.perform(as(post("/api/issues/ODT-3/clone"), luisa)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.key").value("ODT-6"))
                .andExpect(jsonPath("$.parent").doesNotExist());
        mvc.perform(as(get("/api/issues/ODT-6/links"), mario))
                .andExpect(jsonPath("$[0].relation").value("clones"))
                .andExpect(jsonPath("$[0].key").value("ODT-3"));

        // An archived subtask under an active story: its clone is active, under the same story.
        archived("ODT-4");
        mvc.perform(as(post("/api/issues/ODT-4/clone"), luisa)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.archived").value(false))
                .andExpect(jsonPath("$.parentKey").value("ODT-1"));
        mvc.perform(as(get("/api/issues/ODT-7/links"), mario))
                .andExpect(jsonPath("$[0].key").value("ODT-4"))
                .andExpect(jsonPath("$[0].archived").value(true));

        archived("ODT-1");
        int issues = jdbc.queryForObject("SELECT count(*) FROM odt_issue.issue", Integer.class);
        for (String key : List.of("ODT-4", "ODT-5")) {
            mvc.perform(as(post("/api/issues/" + key + "/clone"), luisa)).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.title").value(PARENT_REFUSED));
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_issue.issue", Integer.class)).isEqualTo(issues);
        // The archived story is cloned, on its own.
        mvc.perform(as(post("/api/issues/ODT-1/clone"), luisa)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.archived").value(false));
    }

    @Test
    void aWriteAtTheSameMomentAsTheArchiveIsRefused() throws Exception {
        project("WEB");
        issue("{\"type\":\"epic\",\"summary\":\"Sign in\"}");
        issue("{\"summary\":\"Basket\"}");
        subtask("ODT-1", "Form");
        for (MockHttpServletRequestBuilder write : List.of(
                as(post("/api/issues/ODT-1/votes"), luisa),
                link("ODT-1", "relates", "ODT-3"),
                link("ODT-3", "relates", "ODT-1"),
                as(put("/api/issues/ODT-1/flag"), mario),
                as(post("/api/issues/ODT-1/move"), mario)
                        .content("{\"project\":\"WEB\",\"version\":" + version("ODT-1") + "}"),
                as(post("/api/issues/ODT-1/transitions"), mario)
                        .content("{\"transition\":\"start\",\"version\":" + version("ODT-1") + "}"))) {
            assertThat(atOnce(archive("ODT-1", version("ODT-1")), write, "ODT-4")).containsExactly(200, 409);
            mvc.perform(restore("ODT-1", version("ODT-1"))).andExpect(status().isOk());
        }
        assertThat(count("vote", "ODT-1")).isZero();
        assertThat(count("issue_link", "ODT-1")).isZero();
        assertThat(row("ODT-1")).containsEntry("status", "todo");

        // An epic put on issues while it is being archived.
        assertThat(atOnce(archive("ODT-2", version("ODT-2")), as(post("/api/projects/ODT/epic"), mario)
                .content("{\"issues\":[\"ODT-3\"],\"epic\":\"ODT-2\"}"), "ODT-2")).containsExactly(200, 409);
        assertThat(jdbc.queryForObject("SELECT parent_id FROM odt_issue.issue WHERE id = ?", UUID.class, id("ODT-3")))
                .isNull();
    }

    @Test
    void aNewSubtaskAndTheArchiveOfItsParentAtOnce() throws Exception {
        subtask("ODT-1", "Form");
        issue("{\"summary\":\"Basket\"}");
        subtask("ODT-3", "Field");
        String created = "{\"type\":\"subtask\",\"summary\":\"Mail\",\"parent\":\"ODT-1\"}";
        MockHttpServletRequestBuilder create = as(post("/api/projects/ODT/issues"), luisa).content(created);

        // The archive first: no new child.
        assertThat(atOnce(archive("ODT-1", version("ODT-1")), create, "ODT-2")).containsExactly(200, 409);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_issue.issue", Integer.class)).isEqualTo(4);
        mvc.perform(restore("ODT-1", version("ODT-1"))).andExpect(status().isOk());
        MockHttpServletRequestBuilder given = as(patch("/api/issues/ODT-4"), luisa)
                .content("{\"parent\":\"ODT-1\",\"version\":" + version("ODT-4") + "}");
        assertThat(atOnce(archive("ODT-1", version("ODT-1")), given, "ODT-2")).containsExactly(200, 409);
        assertThat(jdbc.queryForObject("SELECT parent_id FROM odt_issue.issue WHERE id = ?", UUID.class, id("ODT-4")))
                .isEqualTo(id("ODT-3"));
        mvc.perform(restore("ODT-1", version("ODT-1"))).andExpect(status().isOk());

        // The new child first: it is archived with its parent.
        assertThat(atOnce(this::holdProject, create, archive("ODT-1", version("ODT-1")))).containsExactly(201, 200);
        assertThat(row("ODT-5")).containsEntry("archived_with", id("ODT-1"));
        mvc.perform(restore("ODT-1", version("ODT-1"))).andExpect(status().isOk());
        given = as(patch("/api/issues/ODT-4"), luisa)
                .content("{\"parent\":\"ODT-1\",\"version\":" + version("ODT-4") + "}");
        assertThat(atOnce(given, archive("ODT-1", version("ODT-1")), "ODT-4")).containsExactly(200, 200);
        assertThat(row("ODT-4")).containsEntry("archived_with", id("ODT-1"));
    }

    @Test
    void aDeleteAndAnArchiveOfTheSameStoryAtOnceBothAnswer() throws Exception {
        subtask("ODT-1", "Form");
        subtask("ODT-1", "Mail");
        int version = version("ODT-1");
        assertThat(atOnce(archive("ODT-1", version), as(delete("/api/issues/ODT-1"), mario), "ODT-2"))
                .containsExactly(200, 204);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_issue.issue", Integer.class)).isZero();

        issue("{\"summary\":\"Checkout\",\"type\":\"story\"}");
        subtask("ODT-4", "Form");
        subtask("ODT-4", "Mail");
        assertThat(atOnce(as(delete("/api/issues/ODT-4"), mario), archive("ODT-4", version("ODT-4")), "ODT-5"))
                .containsExactly(204, 404);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_issue.issue", Integer.class)).isZero();
    }

    /** A delete, a flag and an epic set carry no version: after a move they ask to read the issue again. */
    @Test
    void aWriteWithoutAVersionWaitingForAMoveChangesNothing() throws Exception {
        project("WEB");
        subtask("ODT-1", "Form");
        issue("{\"summary\":\"Basket\"}");
        subtask("ODT-3", "Field");
        assertThat(atOnce(as(post("/api/issues/ODT-1/move"), mario)
                        .content("{\"project\":\"WEB\",\"version\":" + version("ODT-1") + "}"),
                as(delete("/api/issues/ODT-1"), mario), "ODT-2")).containsExactly(200, 412);
        assertThat(atOnce(as(post("/api/issues/ODT-3/move"), mario)
                        .content("{\"project\":\"WEB\",\"version\":" + version("ODT-3") + "}"),
                as(put("/api/issues/ODT-3/flag"), mario), "ODT-4")).containsExactly(200, 412);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_issue.issue WHERE NOT flagged", Integer.class))
                .isEqualTo(4);

        issue("{\"type\":\"epic\",\"summary\":\"Sign in\"}");
        issue("{\"summary\":\"Payment\"}");
        subtask("ODT-6", "Card");
        assertThat(atOnce(as(post("/api/issues/ODT-6/move"), mario)
                        .content("{\"project\":\"WEB\",\"version\":" + version("ODT-6") + "}"),
                as(post("/api/projects/ODT/epic"), mario).content("{\"issues\":[\"ODT-6\"],\"epic\":\"ODT-5\"}"),
                "ODT-7")).containsExactly(200, 412);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_issue.issue i JOIN odt_issue.issue p "
                + "ON p.id = i.parent_id WHERE p.type = 'EPIC'", Integer.class)).isZero();
    }

    @Test
    void aNewSecurityLevelReachesTheArchivedSubtasks() throws Exception {
        subtask("ODT-1", "Form");
        archived("ODT-2");
        mvc.perform(as(post("/api/projects/ODT/security-levels"), mario)
                        .content("{\"name\":\"Mario\",\"members\":\"user:mario\"}"))
                .andExpect(status().isCreated());
        Map<String, Object> before = row("ODT-2");
        mvc.perform(as(patch("/api/issues/ODT-1"), mario)
                        .content("{\"securityLevel\":\"Mario\",\"version\":" + version("ODT-1") + "}"))
                .andExpect(status().isOk());
        mvc.perform(as(get("/api/issues/ODT-2"), mario))
                .andExpect(jsonPath("$.securityLevel").value("Mario"))
                .andExpect(jsonPath("$.archived").value(true));
        assertThat(row("ODT-2")).containsEntry("archived_at", before.get("archived_at"))
                .containsEntry("archived_by", "mario");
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
    void aSubtaskOfAParentThatTheUserDoesNotSeeWaitsForItWithoutItsKey() throws Exception {
        member("luisa", "admin");
        subtask("ODT-1", "Form");
        mvc.perform(as(patch("/api/issues/ODT-2"), mario)
                        .content("{\"assignee\":\"luisa\",\"version\":" + version("ODT-2") + "}"))
                .andExpect(status().isOk());
        // The assignee sees the subtask, not the story above it, which has no assignee (ADR-34).
        mvc.perform(as(post("/api/projects/ODT/security-levels"), mario)
                        .content("{\"name\":\"Few\",\"members\":\"user:mario\\nassignee\"}"))
                .andExpect(status().isCreated());
        mvc.perform(as(patch("/api/issues/ODT-1"), mario)
                        .content("{\"securityLevel\":\"Few\",\"version\":" + version("ODT-1") + "}"))
                .andExpect(status().isOk());
        mvc.perform(as(get("/api/issues/ODT-1"), luisa)).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/issues/ODT-2"), luisa)).andExpect(jsonPath("$.restoreParentFirst").value(false));
        mvc.perform(archive("ODT-1", version("ODT-1"))).andExpect(status().isOk());

        mvc.perform(as(get("/api/issues/ODT-2"), luisa)).andExpect(status().isOk())
                .andExpect(jsonPath("$.parent").doesNotExist())
                .andExpect(jsonPath("$.parentKey").doesNotExist())
                .andExpect(jsonPath("$.restoreParentFirst").value(true))
                .andExpect(jsonPath("$._perm.restore").value(false));
        String sent = "{\"version\":" + version("ODT-2") + "}";
        mvc.perform(as(post("/api/issues/ODT-2/restore"), luisa).content(sent)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("The subtask is restored after its parent: restore the parent first"));
        // Who sees the parent is told which one it is.
        mvc.perform(as(get("/api/issues/ODT-2"), mario)).andExpect(jsonPath("$.parent.key").value("ODT-1"))
                .andExpect(jsonPath("$.restoreParentFirst").value(true));
        mvc.perform(as(post("/api/issues/ODT-2/restore"), mario).content(sent)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("The subtask is restored after its parent: restore ODT-1 first"));

        mvc.perform(restore("ODT-1", version("ODT-1"))).andExpect(status().isOk());
        mvc.perform(as(get("/api/issues/ODT-2"), luisa)).andExpect(jsonPath("$.archived").value(false))
                .andExpect(jsonPath("$.restoreParentFirst").value(false));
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
        // A transition takes the row in the same way: the second is decided on the status the first has left.
        String start = "{\"transition\":\"start\",\"version\":" + (version + 1) + "}";
        assertThat(atOnce(as(post("/api/issues/ODT-1/transitions"), luisa).content(start),
                as(post("/api/issues/ODT-1/transitions"), mario).content(start), "ODT-1"))
                .containsExactly(200, 409);
        assertThat(row("ODT-1")).containsEntry("status", "in_progress").containsEntry("version", (long) version + 2);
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
    void theAdminOfTheProjectArchivesADeveloperAndAViewerDoNot() throws Exception {
        int version = version("ODT-1");
        for (SessionAuthentication who : List.of(luisa, paola)) {
            mvc.perform(as(post("/api/issues/ODT-1/archive"), who).content("{\"version\":" + version + "}"))
                    .andExpect(status().isForbidden());
            mvc.perform(as(post("/api/issues/ODT-1/restore"), who).content("{\"version\":" + version + "}"))
                    .andExpect(status().isForbidden());
            mvc.perform(as(get("/api/issues/ODT-1"), who))
                    .andExpect(jsonPath("$._perm.archive").value(false))
                    .andExpect(jsonPath("$._perm.restore").value(false));
        }
        assertThat(row("ODT-1")).containsEntry("archived_at", null).containsEntry("version", (long) version);

        assertThat(allowed("ODT-1", mario)).contains("archive").doesNotContain("restore");
        archived("ODT-1");
        assertThat(allowed("ODT-1", mario)).contains("restore").doesNotContain("archive");
        for (SessionAuthentication who : List.of(luisa, paola)) {
            mvc.perform(as(post("/api/issues/ODT-1/restore"), who).content("{\"version\":" + version("ODT-1") + "}"))
                    .andExpect(status().isForbidden());
            mvc.perform(as(get("/api/issues/ODT-1"), who))
                    .andExpect(jsonPath("$._perm.restore").value(false));
        }
        mvc.perform(restore("ODT-1", version("ODT-1"))).andExpect(status().isOk());
        assertThat(row("ODT-1")).containsEntry("archived_at", null);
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
