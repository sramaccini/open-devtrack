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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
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
import jakarta.servlet.Filter;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Every write endpoint of the API against an archived issue (ADR-39, point 2), by its method and path: it is refused,
 * or it is allowed on one with a reason, or it does not write on an issue with a reason. An endpoint added later is in
 * none of the three and fails here until somebody decides. The antivirus is a small clamd of the test that finds
 * nothing, and can be held while the test does something else. Users of {@code project/users.sql}: mario admin of ODT,
 * luisa developer.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql("/project/users.sql")
class ArchivedWritesTest {

    private static final String ORIGIN = "http://localhost:8090";
    private static final String REFUSED = "The issue is archived: restore it first";
    private static final String PARENT_REFUSED = "The parent is archived: restore it first";
    private static final String NAMED_REFUSED = "ODT-1 is archived: restore it first";
    private static final List<String> MEMBER = List.of("odt.project.browse", "odt.user.browse");
    private static final List<String> CREATOR = List.of("odt.project.browse", "odt.user.browse", "odt.project.create");

    /** What stays possible on an archived issue (ADR-39, point 2), and why. */
    private static final Map<String, String> ALLOWED = Map.of(
            "POST /api/issues/{issueKey}/clone", "a clone is a new, active issue",
            "DELETE /api/issues/{issueKey}", "an archived issue is deleted by who may delete",
            "POST /api/issues/{issueKey}/share", "sharing changes nothing of the issue",
            "POST /api/issues/{issueKey}/watchers", "an archived issue is watched",
            "DELETE /api/issues/{issueKey}/watchers/{username}", "and no longer watched",
            "POST /api/issues/{issueKey}/restore", "the one way back",
            "POST /api/issues/{issueKey}/archive", "archives another, active issue; an archived one answers 409");

    /** The writes that are not on an issue, grouped by why. */
    private static final Map<String, List<String>> ELSEWHERE = Map.ofEntries(
            Map.entry("administration of the installation and of the tenant: users, roles, groups, teams, schemes; "
                    + "a team removed reaches archived issues, as every change of the settings (ADR-39, question B)",
                    List.of("POST /api/v1/admin/tenants", "POST /api/v1/admin/users",
                            "PATCH /api/v1/admin/users/{username}", "DELETE /bff/admin/users/{username}/sessions",
                            "POST /api/v1/admin/roles", "PUT /api/v1/admin/roles/{code}",
                            "DELETE /api/v1/admin/roles/{code}",
                            "PUT /api/v1/admin/tenants/{tenant}/users/{username}/roles",
                            "POST /api/v1/admin/tenants/{tenant}/users/{username}/forget",
                            "POST /api/groups", "PUT /api/groups/{id}", "DELETE /api/groups/{id}",
                            "POST /api/groups/{id}/members", "DELETE /api/groups/{id}/members/{username}",
                            "POST /api/teams", "PUT /api/teams/{id}", "DELETE /api/teams/{id}",
                            "POST /api/teams/{id}/members", "DELETE /api/teams/{id}/members/{username}",
                            "POST /api/permission-schemes", "PUT /api/permission-schemes/{id}",
                            "DELETE /api/permission-schemes/{id}")),
            Map.entry("a user removed: the name in archived issues goes too (ADR-39, question B)",
                    List.of("POST /api/admin/users/{username}/remove")),
            Map.entry("link types of the tenant: removing one reaches the links of archived issues too (question B)",
                    List.of("POST /api/link-types", "PATCH /api/link-types/{code}", "DELETE /api/link-types/{code}")),
            Map.entry("settings of a project: what it is, who is in it, its fields, levels, rules and webhooks; none "
                    + "names an issue to change",
                    List.of("POST /api/projects", "PUT /api/projects/{key}", "POST /api/projects/{key}/members",
                            "PUT /api/projects/{key}/members/{username}",
                            "DELETE /api/projects/{key}/members/{username}", "POST /api/projects/{key}/groups",
                            "DELETE /api/projects/{key}/groups/{group}", "PUT /api/projects/{key}/permission-scheme",
                            "POST /api/projects/{key}/field-definitions",
                            "PUT /api/projects/{key}/field-definitions/{fieldKey}",
                            "PUT /api/projects/{key}/layouts/{type}", "POST /api/projects/{key}/security-levels",
                            "PUT /api/projects/{key}/security-levels/{id}",
                            "DELETE /api/projects/{key}/security-levels/{id}", "POST /api/projects/{key}/rules",
                            "PUT /api/projects/{key}/rules/{id}", "DELETE /api/projects/{key}/rules/{id}",
                            "POST /api/projects/{key}/webhooks", "PUT /api/projects/{key}/webhooks/{id}",
                            "DELETE /api/projects/{key}/webhooks/{id}",
                            "POST /api/projects/{key}/webhooks/{id}/secret",
                            "POST /api/projects/{key}/webhooks/{id}/ping",
                            "POST /api/projects/{key}/webhooks/{id}/deliveries/{delivery}/again")),
            Map.entry("workflows of a project: a status removed or a type mapped elsewhere moves archived issues too "
                    + "(ADR-39, question B)",
                    List.of("POST /api/projects/{key}/workflow/statuses",
                            "PUT /api/projects/{key}/workflow/statuses/{code}",
                            "POST /api/projects/{key}/workflow/statuses/{code}/remove",
                            "POST /api/projects/{key}/workflow/transitions",
                            "PUT /api/projects/{key}/workflow/transitions/{code}",
                            "DELETE /api/projects/{key}/workflow/transitions/{code}",
                            "POST /api/projects/{key}/workflows", "PUT /api/projects/{key}/workflows/{workflow}",
                            "DELETE /api/projects/{key}/workflows/{workflow}",
                            "POST /api/projects/{key}/workflows/{workflow}/statuses",
                            "PUT /api/projects/{key}/workflows/{workflow}/statuses/{code}",
                            "POST /api/projects/{key}/workflows/{workflow}/statuses/{code}/remove",
                            "POST /api/projects/{key}/workflows/{workflow}/transitions",
                            "PUT /api/projects/{key}/workflows/{workflow}/transitions/{code}",
                            "DELETE /api/projects/{key}/workflows/{workflow}/transitions/{code}")),
            Map.entry("boards: their name, columns and filter, not their cards",
                    List.of("POST /api/projects/{key}/boards", "PUT /api/boards/{id}", "DELETE /api/boards/{id}")),
            Map.entry("sprints: their name, goal and dates; a sprint removed leaves its issues in the backlog",
                    List.of("POST /api/projects/{key}/sprints", "PUT /api/sprints/{id}", "DELETE /api/sprints/{id}")),
            Map.entry("start and completion of a sprint: an issue archived leaves the sprint or, done, stays in it "
                    + "until it is completed (ADR-39, point 5), which counts it as the others",
                    List.of("POST /api/sprints/{id}/start", "POST /api/sprints/{id}/complete")),
            Map.entry("saved filters: a query is kept, no issue changes",
                    List.of("POST /api/filters", "PUT /api/filters/{id}", "DELETE /api/filters/{id}")),
            Map.entry("the messages of the user and how they get them",
                    List.of("POST /api/notifications/read", "PUT /api/notifications/preferences")),
            Map.entry("search: a query sent with POST reads, and the index is written again from the issues",
                    List.of("POST /api/search", "POST /api/search/reindex")),
            Map.entry("the registry of the screens: no issue there",
                    List.of("POST /registry/apps/{appId}/documents/{kind}/{documentId}/versions",
                            "POST /registry/apps/{appId}/documents/{kind}/{documentId}/versions/{hash}/review",
                            "PUT /registry/apps/{appId}/documents/{kind}/{documentId}/published")),
            Map.entry("telemetry of the browser",
                    List.of("POST /telemetry/v1/traces", "POST /telemetry/v1/logs")),
            Map.entry("hosts of the code: the Development panel goes on recording what names an archived issue, and "
                    + "never changes the issue (ADR-39, point 8)",
                    List.of("POST /api/hooks/development/{id}", "POST /api/projects/{key}/connections",
                            "DELETE /api/projects/{key}/connections/{id}")),
            Map.entry("sign-in, session and checks of access",
                    List.of("POST /logout", "POST /bff/backchannel-logout", "POST /bff/role", "POST /bff/tenant",
                            "DELETE /bff/sessions", "DELETE /bff/sessions/{id}", "POST /authz/check")),
            Map.entry("the error page, for any method", List.of("ANY /error")));

    private static final AtomicReference<CountDownLatch> HELD = new AtomicReference<>();
    private static final AtomicReference<CountDownLatch> SCANNING = new AtomicReference<>();
    private static final AtomicInteger SCANS = new AtomicInteger();
    private static final ServerSocket CLAMD = clamd();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("odt.attachments.scan.clamd.host", () -> "127.0.0.1");
        registry.add("odt.attachments.scan.clamd.port", CLAMD::getLocalPort);
        registry.add("odt.attachments.scan.clamd.timeout", () -> "30s");
    }

    @AfterAll
    static void stop() throws IOException {
        CLAMD.close();
    }

    @Autowired
    WebApplicationContext context;

    @Autowired
    @Qualifier("springSecurityFilterChain")
    Filter security;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping handlers;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PermissionSchemes schemes;

    @Autowired
    TransactionTemplate transactions;

    MockMvc mvc;

    private static SessionAuthentication session(String username, List<String> permissions) {
        Instant now = Instant.now();
        return new SessionAuthentication(new SessionContext(username, username, username + "@example.org", "ALPHA",
                List.of(new SessionContext.Tenant("ALPHA", "ALPHA")), List.of(), permissions, now,
                now.plus(10, ChronoUnit.HOURS)));
    }

    private final SessionAuthentication mario = session("mario", CREATOR);
    private final SessionAuthentication luisa = session("luisa", MEMBER);

    private static <T extends AbstractMockHttpServletRequestBuilder<?>> T by(T request, SessionAuthentication who) {
        request.with(authentication(who)).with(csrf()).header("Origin", ORIGIN);
        return request;
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, SessionAuthentication who) {
        return by(request, who).contentType(MediaType.APPLICATION_JSON);
    }

    /**
     * ODT-1, a story with a comment, a work log, a file, a flag, a vote of luisa, points and a link to ODT-2; ODT-2 and
     * ODT-4 stories, ODT-3 an epic. A planned sprint, and the project WEB to move to.
     */
    @BeforeEach
    void setUp() throws Exception {
        HELD.set(null);
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        TestInfrastructure.awaitListeners(jdbc);
        jdbc.execute("TRUNCATE odt_project.project, odt_access.project_member, odt_issue.issue, "
                + "odt_search.issue_doc, odt_collaboration.comment, odt_collaboration.worklog, "
                + "odt_collaboration.attachment, odt_collaboration.attachment_content, odt_agile.issue_plan, "
                + "odt_agile.sprint, odt_agile.sprint_issue, odt_agile.board, odt_agile.board_column, "
                + "odt_audit.issue_change CASCADE");
        ArchivePermission.give(schemes, jdbc, "ALPHA");
        for (String key : List.of("ODT", "WEB")) {
            mvc.perform(as(post("/api/projects"), mario).content("{\"key\":\"" + key + "\",\"name\":\"" + key + "\"}"))
                    .andExpect(status().isCreated());
        }
        mvc.perform(as(post("/api/projects/ODT/members"), mario)
                .content("{\"username\":\"luisa\",\"role\":\"developer\"}")).andExpect(status().isOk());
        for (String body : List.of("{\"summary\":\"Login fails\"}", "{\"summary\":\"Basket\"}",
                "{\"type\":\"epic\",\"summary\":\"Sign in\"}", "{\"summary\":\"Checkout\"}")) {
            mvc.perform(as(post("/api/projects/ODT/issues"), mario).content(body)).andExpect(status().isCreated());
        }
        send(as(post("/api/issues/ODT-1/links"), mario).content("{\"relation\":\"blocks\",\"issue\":\"ODT-2\"}"), 201);
        send(as(post("/api/issues/ODT-1/comments"), mario).content("{\"body\":\"First\"}"), 201);
        send(as(post("/api/issues/ODT-1/worklogs"), mario).content("{\"timeSpent\":\"1h\"}"), 201);
        send(upload(), 201);
        send(as(put("/api/issues/ODT-1/flag"), mario), 204);
        send(as(post("/api/issues/ODT-1/votes"), luisa), 204);
        send(as(put("/api/issues/ODT-1/plan"), mario).content("{\"points\":3}"), 200);
        send(as(post("/api/projects/ODT/sprints"), mario).content("{}"), 201);
        TestInfrastructure.awaitListeners(jdbc);
    }

    @AfterEach
    void takeBack() {
        if (HELD.get() != null) {
            HELD.get().countDown();
        }
        TestInfrastructure.awaitListeners(jdbc);
        ArchivePermission.take(schemes, jdbc);
    }

    private void send(RequestBuilder request, int expected) throws Exception {
        mvc.perform(request).andExpect(status().is(expected));
    }

    private RequestBuilder upload() {
        return by(multipart("/api/issues/ODT-1/attachments")
                .file(new MockMultipartFile("file", "notes.txt", "text/plain", "line\n".getBytes(StandardCharsets.UTF_8))),
                mario);
    }

    private UUID id(String key) {
        return jdbc.queryForObject("SELECT i.id FROM odt_issue.issue i JOIN odt_project.project p ON p.id = i.project_id "
                + "WHERE p.project_key || '-' || i.number = ?", UUID.class, key);
    }

    private long version(String key) {
        return jdbc.queryForObject("SELECT version FROM odt_issue.issue WHERE id = ?", Long.class, id(key));
    }

    /** The id and the version of the first row of the table that is of ODT-1. */
    private String first(String table) {
        return jdbc.queryForObject("SELECT id::text FROM " + table + " WHERE " + (table.equals("odt_issue.issue_link")
                ? "from_id" : "issue_id") + " = ? ORDER BY id LIMIT 1", String.class, id("ODT-1"));
    }

    private long versionOf(String table) {
        return jdbc.queryForObject("SELECT version FROM " + table + " WHERE id = ?::uuid", Long.class, first(table));
    }

    private String sprint() {
        return jdbc.queryForObject("SELECT id::text FROM odt_agile.sprint", String.class);
    }

    private String board() {
        return jdbc.queryForObject("SELECT b.id::text FROM odt_agile.board b JOIN odt_project.project p "
                + "ON p.id = b.project_id WHERE p.project_key = 'ODT'", String.class);
    }

    private MockHttpServletRequestBuilder archive(String key) {
        return as(post("/api/issues/" + key + "/archive"), mario).content("{\"version\":" + version(key) + "}");
    }

    private MockHttpServletRequestBuilder restore(String key) {
        return as(post("/api/issues/" + key + "/restore"), mario).content("{\"version\":" + version(key) + "}");
    }

    /** Every row that a write on an issue may change, of every issue: the issues, what is beside them and their plan. */
    private String everything() {
        List<String> all = new ArrayList<>();
        for (String table : List.of("odt_issue.issue", "odt_issue.issue_link", "odt_issue.vote", "odt_issue.watcher",
                "odt_collaboration.comment", "odt_collaboration.worklog", "odt_collaboration.attachment",
                "odt_agile.issue_plan", "odt_agile.sprint_issue")) {
            all.add(table + jdbc.queryForObject("SELECT coalesce(jsonb_agg(to_jsonb(t) ORDER BY to_jsonb(t)::text), "
                    + "'[]')::text FROM " + table + " t", String.class));
        }
        return String.join("\n", all);
    }

    /** A request on an issue, and the title of its refusal; built when sent, since it carries versions. */
    private record Write(String title, Supplier<RequestBuilder> request) {
    }

    private static Write write(Supplier<RequestBuilder> request) {
        return new Write(REFUSED, request);
    }

    /**
     * The writes refused on an archived issue, by mapping. The first request of each succeeds on the issue when it is
     * active, in this order; the others are variants that are refused too.
     */
    private Map<String, List<Write>> refused() {
        Map<String, List<Write>> all = new LinkedHashMap<>();
        all.put("POST /api/projects/{key}/issues", List.of(new Write(PARENT_REFUSED,
                () -> as(post("/api/projects/ODT/issues"), mario)
                        .content("{\"type\":\"subtask\",\"summary\":\"Form\",\"parent\":\"ODT-1\"}"))));
        all.put("POST /api/projects/{key}/epic", List.of(new Write(NAMED_REFUSED,
                () -> as(post("/api/projects/ODT/epic"), mario)
                        .content("{\"issues\":[\"ODT-4\",\"ODT-1\"],\"epic\":\"ODT-3\"}"))));
        all.put("PUT /api/issues/{issueKey}", List.of(write(() -> as(put("/api/issues/ODT-1"), mario).content(
                "{\"type\":\"story\",\"summary\":\"Changed\",\"priority\":\"high\",\"version\":" + version("ODT-1") + "}"))));
        all.put("PATCH /api/issues/{issueKey}", List.of(write(() -> as(patch("/api/issues/ODT-1"), mario)
                .content("{\"summary\":\"Again\",\"version\":" + version("ODT-1") + "}"))));
        all.put("POST /api/issues/{issueKey}/transitions", List.of(write(() -> as(post("/api/issues/ODT-1/transitions"),
                mario).content("{\"transition\":\"start\",\"version\":" + version("ODT-1") + "}"))));
        all.put("DELETE /api/issues/{issueKey}/flag",
                List.of(write(() -> as(delete("/api/issues/ODT-1/flag"), mario))));
        all.put("PUT /api/issues/{issueKey}/flag", List.of(write(() -> as(put("/api/issues/ODT-1/flag"), mario))));
        all.put("DELETE /api/issues/{issueKey}/votes/me",
                List.of(write(() -> as(delete("/api/issues/ODT-1/votes/me"), luisa))));
        all.put("POST /api/issues/{issueKey}/votes", List.of(write(() -> as(post("/api/issues/ODT-1/votes"), luisa))));
        all.put("DELETE /api/issues/{issueKey}/links/{id}", List.of(write(
                () -> as(delete("/api/issues/ODT-1/links/" + first("odt_issue.issue_link")), mario))));
        all.put("POST /api/issues/{issueKey}/links", List.of(write(() -> as(post("/api/issues/ODT-1/links"), mario)
                .content("{\"relation\":\"relates\",\"issue\":\"ODT-4\"}"))));
        all.put("PUT /api/issues/{issueKey}/comments/{id}", List.of(write(
                () -> as(put("/api/issues/ODT-1/comments/" + first("odt_collaboration.comment")), mario)
                        .content("{\"body\":\"Edited\",\"version\":" + versionOf("odt_collaboration.comment") + "}"))));
        all.put("DELETE /api/issues/{issueKey}/comments/{id}", List.of(write(
                () -> as(delete("/api/issues/ODT-1/comments/" + first("odt_collaboration.comment")), mario))));
        all.put("POST /api/issues/{issueKey}/comments", List.of(write(
                () -> as(post("/api/issues/ODT-1/comments"), mario).content("{\"body\":\"Second\"}"))));
        all.put("PUT /api/issues/{issueKey}/worklogs/{id}", List.of(write(
                () -> as(put("/api/issues/ODT-1/worklogs/" + first("odt_collaboration.worklog")), mario)
                        .content("{\"timeSpent\":\"2h\",\"version\":" + versionOf("odt_collaboration.worklog") + "}"))));
        all.put("DELETE /api/issues/{issueKey}/worklogs/{id}", List.of(write(
                () -> as(delete("/api/issues/ODT-1/worklogs/" + first("odt_collaboration.worklog")), mario))));
        all.put("POST /api/issues/{issueKey}/worklogs", List.of(write(
                () -> as(post("/api/issues/ODT-1/worklogs"), mario).content("{\"timeSpent\":\"30m\"}"))));
        all.put("DELETE /api/issues/{issueKey}/attachments/{id}", List.of(write(
                () -> as(delete("/api/issues/ODT-1/attachments/" + first("odt_collaboration.attachment")), mario))));
        all.put("POST /api/issues/{issueKey}/attachments", List.of(write(this::upload)));
        all.put("PUT /api/issues/{issueKey}/plan", List.of(write(
                () -> as(put("/api/issues/ODT-1/plan"), mario).content("{\"points\":5}"))));
        String card = "/api/projects/ODT/backlog/cards/ODT-1/move";
        all.put("POST /api/projects/{key}/backlog/cards/{issueKey}/move", List.of(
                write(() -> as(post(card), mario).content("{\"to\":\"top\"}")),
                write(() -> as(post(card), mario).content("{\"to\":\"bottom\"}")),
                write(() -> as(post(card), mario).content("{\"column\":\"backlog\",\"beforeId\":\"ODT-2\"}")),
                write(() -> as(post(card), mario).content("{\"column\":\"" + sprint() + "\"}"))));
        all.put("POST /api/projects/{key}/backlog/plan", List.of(new Write(NAMED_REFUSED,
                () -> as(post("/api/projects/ODT/backlog/plan"), mario)
                        .content("{\"issues\":[\"ODT-2\",\"ODT-1\",\"ODT-4\"],\"column\":\"" + sprint() + "\"}"))));
        all.put("POST /api/boards/{id}/cards/{issueKey}/move", List.of(
                write(() -> as(post("/api/boards/" + board() + "/cards/ODT-1/move"), mario).content("{\"column\":\"2\"}")),
                // The column it is in, in another place or not at all.
                write(() -> as(post("/api/boards/" + board() + "/cards/ODT-1/move"), mario).content("{\"column\":\"0\"}")),
                write(() -> as(post("/api/boards/" + board() + "/cards/ODT-1/move"), mario)
                        .content("{\"column\":\"0\",\"beforeId\":\"ODT-2\"}"))));
        // Last: the issue leaves the project.
        all.put("POST /api/issues/{issueKey}/move", List.of(write(() -> as(post("/api/issues/ODT-1/move"), mario)
                .content("{\"project\":\"WEB\",\"version\":" + version("ODT-1") + "}"))));
        return all;
    }

    @Test
    void everyWriteEndpointIsClassified() {
        TreeSet<String> mappings = new TreeSet<>();
        handlers.getHandlerMethods().keySet().forEach(info -> {
            var methods = info.getMethodsCondition().getMethods();
            for (String path : info.getPatternValues()) {
                if (methods.isEmpty()) {
                    mappings.add("ANY " + path);
                }
                methods.stream().filter(m -> m != RequestMethod.GET).forEach(m -> mappings.add(m.name() + " " + path));
            }
        });
        // Each entry is the whole method and path: nothing matches by a prefix.
        List<String> listed = new ArrayList<>(refused().keySet());
        listed.addAll(ALLOWED.keySet());
        ELSEWHERE.values().forEach(listed::addAll);
        Map<String, Integer> times = new TreeMap<>();
        listed.forEach(entry -> times.merge(entry, 1, Integer::sum));

        assertThat(mappings.stream().filter(m -> !times.containsKey(m)).toList())
                .as("write endpoints that nobody has classified: refused on an archived issue, allowed on it with a "
                        + "reason, or not on an issue with a reason").isEmpty();
        assertThat(times.entrySet().stream().filter(e -> e.getValue() > 1).map(Map.Entry::getKey).toList())
                .as("endpoints classified twice").isEmpty();
        assertThat(listed.stream().filter(entry -> !mappings.contains(entry)).toList())
                .as("entries without an endpoint").isEmpty();
        assertThat(ALLOWED.values()).allMatch(reason -> !reason.isBlank());
        assertThat(ELSEWHERE.keySet()).allMatch(reason -> !reason.isBlank());
    }

    @Test
    void everyWriteOnAnArchivedIssueIsRefusedAndOnAnActiveOneSucceeds() throws Exception {
        send(archive("ODT-1"), 200);
        TestInfrastructure.awaitListeners(jdbc);
        String before = everything();
        int scans = SCANS.get();

        for (Map.Entry<String, List<Write>> mapping : refused().entrySet()) {
            for (Write write : mapping.getValue()) {
                var answer = mvc.perform(write.request().get()).andReturn().getResponse();
                assertThat(answer.getStatus() + " " + title(answer.getContentAsString())).as(mapping.getKey())
                        .isEqualTo("409 " + write.title());
                assertThat(everything()).as(mapping.getKey()).isEqualTo(before);
            }
        }
        assertThat(SCANS).as("a file for an archived issue is not even scanned").hasValue(scans);

        // The same requests, once it is active again: each was a good one.
        send(restore("ODT-1"), 200);
        for (Map.Entry<String, List<Write>> mapping : refused().entrySet()) {
            var answer = mvc.perform(mapping.getValue().get(0).request().get()).andReturn().getResponse();
            assertThat(answer.getStatus()).as("%s: %s", mapping.getKey(), answer.getContentAsString())
                    .isBetween(200, 299);
        }
    }

    private static String title(String body) {
        return body.startsWith("{") ? JsonPath.<Map<String, Object>>read(body, "$").get("title") + "" : body;
    }

    private List<Object> perms(String path) throws Exception {
        return JsonPath.read(mvc.perform(as(get(path), mario)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$[*]._perm");
    }

    private Map<String, Boolean> planPerm() throws Exception {
        return JsonPath.read(mvc.perform(as(get("/api/issues/ODT-1/plan"), mario)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$._perm");
    }

    @Test
    void thePermissionsOfAnArchivedIssueAreFalse() throws Exception {
        List<String> lists = List.of("/api/issues/ODT-1/comments", "/api/issues/ODT-1/worklogs",
                "/api/issues/ODT-1/attachments", "/api/issues/ODT-1/activity");
        Map<String, List<Object>> active = new LinkedHashMap<>();
        for (String list : lists) {
            active.put(list, perms(list));
            assertThat(active.get(list).toString()).as(list).contains("true");
        }
        assertThat(planPerm()).containsEntry("edit", true).containsEntry("plan", true);

        send(archive("ODT-1"), 200);
        TestInfrastructure.awaitListeners(jdbc);
        for (String list : lists) {
            // The activity has one more row now, and the changes have no _perm of their own.
            assertThat(perms(list).toString()).as(list).contains("false").doesNotContain("true");
        }
        assertThat(planPerm()).containsEntry("edit", false).containsEntry("plan", false);
        // Who may not do it is still told so.
        send(as(put("/api/issues/ODT-1/comments/" + first("odt_collaboration.comment")), luisa)
                .content("{\"body\":\"Mine\",\"version\":0}"), 403);

        send(restore("ODT-1"), 200);
        TestInfrastructure.awaitListeners(jdbc);
        for (String list : lists) {
            assertThat(perms(list).stream().filter(p -> !((Map<?, ?>) p).isEmpty()).toList()).as(list)
                    .isEqualTo(active.get(list).stream().filter(p -> !((Map<?, ?>) p).isEmpty()).toList());
        }
        assertThat(planPerm()).containsEntry("edit", true).containsEntry("plan", true);
    }

    @Test
    void aWriteBesideTheIssueAtTheSameMomentAsTheArchiveIsRefused() throws Exception {
        mvc.perform(as(post("/api/projects/ODT/issues"), mario)
                .content("{\"type\":\"subtask\",\"summary\":\"Form\",\"parent\":\"ODT-1\"}"))
                .andExpect(status().isCreated());
        Map<String, List<Write>> refused = refused();
        for (String mapping : List.of("POST /api/issues/{issueKey}/comments", "POST /api/issues/{issueKey}/worklogs",
                "POST /api/issues/{issueKey}/attachments", "PUT /api/issues/{issueKey}/plan",
                "POST /api/projects/{key}/backlog/cards/{issueKey}/move", "POST /api/projects/{key}/backlog/plan",
                "POST /api/boards/{id}/cards/{issueKey}/move")) {
            TestInfrastructure.awaitListeners(jdbc);
            String beside = jdbc.queryForObject("SELECT (SELECT count(*) FROM odt_collaboration.comment) || ' ' || "
                    + "(SELECT count(*) FROM odt_collaboration.worklog) || ' ' || "
                    + "(SELECT count(*) FROM odt_collaboration.attachment) || ' ' || "
                    + "(SELECT jsonb_agg(to_jsonb(p) ORDER BY issue_id)::text FROM odt_agile.issue_plan p)", String.class);
            // The archive holds ODT-1 and waits for its subtask: the write was sent while the issue was active.
            assertThat(atOnce(archive("ODT-1"), refused.get(mapping).get(0).request().get(), subtask())).as(mapping)
                    .containsExactly(200, 409);
            assertThat(jdbc.queryForObject("SELECT (SELECT count(*) FROM odt_collaboration.comment) || ' ' || "
                    + "(SELECT count(*) FROM odt_collaboration.worklog) || ' ' || "
                    + "(SELECT count(*) FROM odt_collaboration.attachment) || ' ' || "
                    + "(SELECT jsonb_agg(to_jsonb(p) ORDER BY issue_id)::text FROM odt_agile.issue_plan p)", String.class))
                    .as(mapping).isEqualTo(beside);
            send(restore("ODT-1"), 200);
        }
    }

    /** The permission was asked in the project the issue has left while the write waited: 412, and nothing is written. */
    @Test
    void aWriteBesideTheIssueThatWaitedForItsMoveIsRefused() throws Exception {
        mvc.perform(as(post("/api/projects/ODT/issues"), mario)
                .content("{\"type\":\"subtask\",\"summary\":\"Form\",\"parent\":\"ODT-1\"}"))
                .andExpect(status().isCreated());
        Map<String, List<Write>> refused = refused();
        for (String mapping : List.of("POST /api/issues/{issueKey}/comments", "POST /api/issues/{issueKey}/worklogs",
                "PUT /api/issues/{issueKey}/plan", "POST /api/projects/{key}/backlog/cards/{issueKey}/move",
                "POST /api/projects/{key}/backlog/plan", "POST /api/boards/{id}/cards/{issueKey}/move")) {
            TestInfrastructure.awaitListeners(jdbc);
            String key = jdbc.queryForObject("SELECT p.project_key || '-' || i.number FROM odt_issue.issue i JOIN "
                    + "odt_project.project p ON p.id = i.project_id WHERE i.summary = 'Login fails'", String.class);
            UUID issue = id(key);
            UUID web = jdbc.queryForObject("SELECT id FROM odt_project.project WHERE project_key = 'WEB'", UUID.class);
            RequestBuilder move = as(post("/api/issues/" + key + "/move"), mario)
                    .content("{\"project\":\"WEB\",\"version\":" + version(key) + "}");
            assertThat(atOnce(move, refused.get(mapping).get(0).request().get(), subtask())).as(mapping)
                    .containsExactly(200, 412);
            assertThat(jdbc.queryForObject("SELECT project_id FROM odt_agile.issue_plan WHERE issue_id = ?",
                    UUID.class, issue)).as(mapping).isEqualTo(web);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_collaboration.comment", Integer.class)).isOne();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_collaboration.worklog", Integer.class)).isOne();
            // Back where it was, under its first key, for the next one.
            TestInfrastructure.awaitListeners(jdbc);
            String moved = jdbc.queryForObject("SELECT p.project_key || '-' || i.number FROM odt_issue.issue i JOIN "
                    + "odt_project.project p ON p.id = i.project_id WHERE i.id = ?", String.class, issue);
            send(as(post("/api/issues/" + moved + "/move"), mario)
                    .content("{\"project\":\"ODT\",\"version\":" + version(moved) + "}"), 200);
        }
    }

    /** The antivirus takes its time: the issue is not held, and the state is asked again when it has answered. */
    @Test
    void aFileWhoseScanEndsAfterTheArchiveOrAMoveIsRefused() throws Exception {
        assertThat(whileScanned(archive("ODT-1"))).isEqualTo(409);
        send(restore("ODT-1"), 200);
        assertThat(whileScanned(as(post("/api/issues/ODT-1/move"), mario)
                .content("{\"project\":\"WEB\",\"version\":" + version("ODT-1") + "}"))).isEqualTo(412);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_collaboration.attachment", Integer.class)).isOne();
    }

    /** Uploads a file, and runs the other request, which answers 200, while the antivirus reads it. */
    private int whileScanned(RequestBuilder other) throws Exception {
        TestInfrastructure.awaitListeners(jdbc);
        SCANNING.set(new CountDownLatch(1));
        HELD.set(new CountDownLatch(1));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> file = sent(pool, upload());
            assertThat(SCANNING.get().await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(sent(pool, other).get(10, TimeUnit.SECONDS)).isEqualTo(200);
            HELD.get().countDown();
            return file.get(30, TimeUnit.SECONDS);
        } finally {
            HELD.get().countDown();
            HELD.set(null);
            pool.shutdownNow();
            TestInfrastructure.awaitListeners(jdbc);
        }
    }

    /** The subtask of ODT-1, by its summary: a move and back gives it another number. */
    private UUID subtask() {
        return jdbc.queryForObject("SELECT id FROM odt_issue.issue WHERE summary = 'Form'", UUID.class);
    }

    private Future<Integer> sent(ExecutorService pool, RequestBuilder request) {
        return pool.submit(() -> mvc.perform(request).andReturn().getResponse().getStatus());
    }

    /**
     * Sends the two requests one after the other while the test holds the row {@code held}, each one only when the
     * one before waits, then lets them go: they overlap.
     */
    private List<Integer> atOnce(RequestBuilder first, RequestBuilder second, UUID row) throws Exception {
        TestInfrastructure.awaitListeners(jdbc);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> both = transactions.execute(status -> {
                jdbc.queryForObject("SELECT id FROM odt_issue.issue WHERE id = ? FOR UPDATE", UUID.class, row);
                Future<Integer> one = sent(pool, first);
                awaitWaiting(1);
                Future<Integer> two = sent(pool, second);
                awaitWaiting(2);
                return List.of(one, two);
            });
            return List.of(both.get(0).get(30, TimeUnit.SECONDS), both.get(1).get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
            TestInfrastructure.awaitListeners(jdbc);
        }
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

    /** A clamd of the test on a free port: reads the INSTREAM chunks, waits when held, and finds nothing. */
    private static ServerSocket clamd() {
        try {
            ServerSocket server = new ServerSocket(0);
            Thread.ofVirtual().start(() -> {
                while (!server.isClosed()) {
                    try (Socket client = server.accept()) {
                        DataInputStream in = new DataInputStream(client.getInputStream());
                        in.readNBytes("zINSTREAM\0".length());
                        ByteArrayOutputStream content = new ByteArrayOutputStream();
                        for (int length = in.readInt(); length > 0; length = in.readInt()) {
                            content.write(in.readNBytes(length));
                        }
                        SCANS.incrementAndGet();
                        CountDownLatch held = HELD.get();
                        if (held != null) {
                            SCANNING.get().countDown();
                            try {
                                held.await(30, TimeUnit.SECONDS);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        }
                        client.getOutputStream().write("stream: OK\0".getBytes(StandardCharsets.US_ASCII));
                    } catch (IOException e) {
                        // closed at the end, or a client gone
                    }
                }
            });
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
