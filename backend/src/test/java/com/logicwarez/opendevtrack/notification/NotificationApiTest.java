/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.notification;

import static org.assertj.core.api.Assertions.assertThat;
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
import com.logicwarez.opendevtrack.access.ArchivePermission;
import com.logicwarez.opendevtrack.access.PermissionSchemes;
import jakarta.servlet.Filter;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.function.IntSupplier;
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
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * Mentions in the comments (module collaboration) and the messages for the user (module notification, written after the
 * commit from the events), ADR-13. Users of {@code project/users.sql}: mario admin of ODT, luisa developer and
 * reporter of ODT-1, paola viewer, ugo of another tenant; rosa, of {@code privacy/users.sql}, joins for the archive.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql({"/project/users.sql", "/privacy/users.sql"})
class NotificationApiTest {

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
    PermissionSchemes schemes;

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
                + "odt_collaboration.comment, odt_notification.message, odt_notification.preference CASCADE");
        mvc.perform(as(post("/api/projects"), mario).content("{\"key\":\"ODT\",\"name\":\"OpenDevTrack\"}"))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/projects/ODT/members"), mario).content("{\"username\":\"luisa\",\"role\":\"developer\"}"))
                .andExpect(status().isOk());
        mvc.perform(as(post("/api/projects/ODT/members"), mario).content("{\"username\":\"paola\",\"role\":\"viewer\"}"))
                .andExpect(status().isOk());
        mvc.perform(as(post("/api/projects/ODT/issues"), luisa).content("{\"summary\":\"Login fails\",\"type\":\"bug\"}"))
                .andExpect(status().isCreated());
    }

    /** Given by the tests of the archive only: no role holds it yet. */
    @AfterEach
    void takeBack() {
        TestInfrastructure.awaitListeners(jdbc);
        ArchivePermission.take(schemes, jdbc);
    }

    /** The listeners run after the commit, on another thread: wait until the expected rows are there. */
    private static void await(IntSupplier count, int expected) throws InterruptedException {
        for (int i = 0; i < 100 && count.getAsInt() != expected; i++) {
            Thread.sleep(50);
        }
        assertThat(count.getAsInt()).isEqualTo(expected);
    }

    private int messages() {
        return jdbc.queryForObject("SELECT count(*) FROM odt_notification.message", Integer.class);
    }

    private List<String> mentions() {
        return jdbc.queryForList("SELECT username FROM odt_collaboration.mention ORDER BY username", String.class);
    }

    private List<String> watchers() {
        return jdbc.queryForList("SELECT username FROM odt_issue.watcher ORDER BY username", String.class);
    }

    @Test
    void mentionsOfMembersAreFoundInTheTextAndTold() throws Exception {
        String created = mvc.perform(as(post("/api/issues/ODT-1/comments"), luisa).content("""
                        {"body":"Hi @Mario and @paola, see @nobody; write to me@example.org or @luisa."}"""))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        // Members only, as written in the project; the author is kept as a mention but not told.
        assertThat(mentions()).containsExactly("luisa", "mario", "paola");
        assertThat(watchers()).containsExactly("luisa", "mario", "paola");
        await(this::messages, 2);
        // No mail server set (spring.mail.host): nothing is put in the outbox (ADR-18).
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_notification.message WHERE email_due_at IS NOT NULL",
                Integer.class)).isZero();
        mvc.perform(as(get("/api/notifications"), mario))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].title").value("luisa mentioned you in ODT-1"))
                .andExpect(jsonPath("$[0].text").value("Hi @Mario and @paola, see @nobody; write to me@example.org or @luisa."))
                .andExpect(jsonPath("$[0].read").value(false))
                .andExpect(jsonPath("$[0].screen").value("issue-detail"))
                .andExpect(jsonPath("$[0].params.key").value("ODT"))
                .andExpect(jsonPath("$[0].params.issue").value("ODT-1"));
        mvc.perform(as(get("/api/notifications"), paola).header("Accept-Language", "it-IT,it;q=0.9"))
                .andExpect(jsonPath("$[0].title").value("luisa ti ha menzionato in ODT-1"));
        mvc.perform(as(get("/api/notifications"), luisa)).andExpect(jsonPath("$.length()").value(0));

        // An edit tells only the people newly mentioned: nobody here, since mario and paola were already.
        String id = JsonPath.read(created, "$.id");
        mvc.perform(as(put("/api/issues/ODT-1/comments/" + id), luisa).content("""
                        {"body":"Hi @mario and @paola, fixed.","version":0}"""))
                .andExpect(status().isOk());
        assertThat(mentions()).containsExactly("mario", "paola");
        Thread.sleep(300);
        assertThat(messages()).isEqualTo(2);

        // A new comment is told to the watchers, never to its author.
        mvc.perform(as(post("/api/issues/ODT-1/comments"), mario).content("{\"body\":\"Thanks\"}"))
                .andExpect(status().isCreated());
        await(this::messages, 4);
        mvc.perform(as(get("/api/notifications"), luisa))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].title").value("mario commented on ODT-1"))
                .andExpect(jsonPath("$[0].text").value("Thanks"));
        mvc.perform(as(get("/api/notifications"), paola))
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].title").value("mario commented on ODT-1"));
    }

    @Test
    void assignmentsAndStatusChangesOfWatchedIssues() throws Exception {
        mvc.perform(as(put("/api/issues/ODT-1"), mario).content("""
                        {"type":"bug","summary":"Login fails","priority":"medium","assignee":"paola","version":0}"""))
                .andExpect(status().isOk());
        await(this::messages, 1);
        mvc.perform(as(get("/api/notifications"), paola))
                .andExpect(jsonPath("$[0].title").value("mario assigned ODT-1 to you"));

        // luisa (reporter) and paola (assignee) watch the issue; mario moved it and is not told.
        mvc.perform(as(post("/api/issues/ODT-1/transitions"), mario).content("{\"transition\":\"start\",\"version\":1}"))
                .andExpect(status().isOk());
        await(this::messages, 3);
        mvc.perform(as(get("/api/notifications"), luisa).header("Accept-Language", "it"))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].title").value("mario ha spostato ODT-1 in In corso"))
                .andExpect(jsonPath("$[0].text").value("Da Da fare a In corso"));
        mvc.perform(as(get("/api/notifications"), mario)).andExpect(jsonPath("$.length()").value(0));

        // Asked to review (ADR-19): the reviewer is told, and watches the issue from now on.
        mvc.perform(as(put("/api/issues/ODT-1"), mario).content("""
                        {"type":"bug","summary":"Login fails","priority":"medium","assignee":"paola","reviewer":"luisa",
                         "version":2}"""))
                .andExpect(status().isOk());
        await(this::messages, 4);
        mvc.perform(as(get("/api/notifications"), luisa))
                .andExpect(jsonPath("$[0].title").value("mario asked you to review ODT-1"));
    }

    @Test
    void aStatusReadsWithTheNameItHasNowAlsoInAnOldMessage() throws Exception {
        mvc.perform(as(post("/api/projects/ODT/workflow/statuses"), mario).content("""
                        {"code":"in_review","name":"In review","category":"in_progress","position":3,"version":0}"""))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/projects/ODT/workflow/transitions"), mario).content("""
                        {"code":"review","from":"todo","to":"in_review","version":1}"""))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/issues/ODT-1/transitions"), mario).content("{\"transition\":\"review\",\"version\":0}"))
                .andExpect(status().isOk());
        await(this::messages, 1);
        reads("en", "mario moved ODT-1 to In review", "From To do to In review");
        reads("it", "mario ha spostato ODT-1 in In review", "Da Da fare a In review");

        // The same message after a rename, then without a name: the code.
        mvc.perform(as(put("/api/projects/ODT/workflow/statuses/in_review"), mario)
                .content("{\"name\":\"Under review\",\"version\":2}")).andExpect(status().isOk());
        reads("en", "mario moved ODT-1 to Under review", "From To do to Under review");
        mvc.perform(as(put("/api/projects/ODT/workflow/statuses/in_review"), mario)
                .content("{\"name\":\"\",\"version\":3}")).andExpect(status().isOk());
        reads("en", "mario moved ODT-1 to in_review", "From To do to in_review");
        assertThat(messages()).isEqualTo(1);
    }

    /** The only message under the bell of luisa, in the language. */
    private void reads(String language, String title, String text) throws Exception {
        mvc.perform(as(get("/api/notifications"), luisa).header("Accept-Language", language))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].title").value(title))
                .andExpect(jsonPath("$[0].text").value(text));
    }

    @Test
    void anIssueSharedWithMembersTellsEachOfThem() throws Exception {
        // paola, a viewer, shares it with mario and luisa; herself in the list is left out.
        mvc.perform(as(post("/api/issues/ODT-1/share"), paola)
                        .content("{\"users\":[\"mario\",\"luisa\",\"paola\"],\"message\":\"  Can you look at it?  \"}"))
                .andExpect(status().isNoContent());
        await(this::messages, 2);
        mvc.perform(as(get("/api/notifications"), mario))
                .andExpect(jsonPath("$[0].title").value("paola shared ODT-1 with you"))
                .andExpect(jsonPath("$[0].text").value("Can you look at it?"));
        mvc.perform(as(get("/api/notifications"), luisa).header("Accept-Language", "it"))
                .andExpect(jsonPath("$[0].title").value("paola ha condiviso ODT-1 con te"));
        mvc.perform(as(get("/api/notifications"), paola)).andExpect(jsonPath("$.length()").value(0));
        // Without a message the text is empty; nothing changes on the issue.
        mvc.perform(as(post("/api/issues/ODT-1/share"), luisa).content("{\"users\":[\"mario\"]}"))
                .andExpect(status().isNoContent());
        await(this::messages, 3);
        mvc.perform(as(get("/api/issues/ODT-1"), luisa)).andExpect(jsonPath("$.version").value(0));

        mvc.perform(as(post("/api/issues/ODT-1/share"), luisa).content("{\"users\":[\"luisa\"]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(post("/api/issues/ODT-1/share"), luisa).content("{\"users\":[]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(post("/api/issues/ODT-1/share"), luisa).content("{\"users\":[\"ugo\"]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(post("/api/issues/ODT-1/share"), luisa)
                        .content("{\"users\":[\"mario\"],\"message\":\"" + "x".repeat(1001) + "\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(post("/api/issues/ODT-1/share"), ugo).content("{\"users\":[\"mario\"]}"))
                .andExpect(status().isNotFound());
        assertThat(messages()).isEqualTo(3);
    }

    /** ODT-2: mario reports it, rosa is the assignee, luisa watches. No message is left of its creation. */
    private void followed() throws Exception {
        ArchivePermission.give(schemes, jdbc, "ALPHA");
        mvc.perform(as(post("/api/projects/ODT/members"), mario).content("{\"username\":\"rosa\",\"role\":\"developer\"}"))
                .andExpect(status().isOk());
        mvc.perform(as(post("/api/projects/ODT/issues"), mario)
                        .content("{\"summary\":\"Slow search\",\"type\":\"task\",\"assignee\":\"rosa\"}"))
                .andExpect(status().isCreated());
        watch("ODT-2", luisa);
        forgetMessages();
    }

    private void watch(String key, SessionAuthentication who) throws Exception {
        mvc.perform(as(post("/api/issues/" + key + "/watchers"), who)).andExpect(status().isNoContent());
    }

    private void forgetMessages() {
        TestInfrastructure.awaitListeners(jdbc);
        jdbc.execute("TRUNCATE odt_notification.message");
    }

    /** {@code action} is archive or restore, by mario; then the messages it sends are written. */
    private void mark(String key, String action) throws Exception {
        TestInfrastructure.awaitListeners(jdbc);
        String issue = mvc.perform(as(get("/api/issues/" + key), mario)).andReturn().getResponse().getContentAsString();
        int version = JsonPath.read(issue, "$.version");
        mvc.perform(as(post("/api/issues/" + key + "/" + action), mario).content("{\"version\":" + version + "}"))
                .andExpect(status().isOk());
        TestInfrastructure.awaitListeners(jdbc);
    }

    private List<String> recipients() {
        return jdbc.queryForList("SELECT recipient FROM odt_notification.message ORDER BY recipient", String.class);
    }

    /** An archive and a restore (ADR-39): one message to who follows the issue, never to who did it. */
    @Test
    void anArchiveAndARestoreTellWhoFollowsTheIssue() throws Exception {
        followed();
        SessionAuthentication rosa = session("rosa", "ALPHA", MEMBER);

        mark("ODT-2", "archive");
        // rosa is watcher and assignee: one message. mario, its reporter, did it.
        assertThat(recipients()).containsExactly("luisa", "rosa");
        for (SessionAuthentication who : List.of(luisa, rosa)) {
            mvc.perform(as(get("/api/notifications"), who))
                    .andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].title").value("mario archived ODT-2"))
                    .andExpect(jsonPath("$[0].text").value(nullValue()))
                    .andExpect(jsonPath("$[0].screen").value("issue-detail"))
                    .andExpect(jsonPath("$[0].params.issue").value("ODT-2"));
            mvc.perform(as(get("/api/notifications"), who).header("Accept-Language", "it"))
                    .andExpect(jsonPath("$[0].title").value("mario ha archiviato ODT-2"));
        }

        mark("ODT-2", "restore");
        assertThat(recipients()).containsExactly("luisa", "luisa", "rosa", "rosa");
        for (SessionAuthentication who : List.of(luisa, rosa)) {
            mvc.perform(as(get("/api/notifications"), who))
                    .andExpect(jsonPath("$[0].title").value("mario restored ODT-2"));
            mvc.perform(as(get("/api/notifications"), who).header("Accept-Language", "it"))
                    .andExpect(jsonPath("$[0].title").value("mario ha ripristinato ODT-2"));
        }
        mvc.perform(as(get("/api/notifications"), mario)).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void anArchiveTellsNobodyWhoMayNotSeeTheIssue() throws Exception {
        followed();
        watch("ODT-2", paola);
        forgetMessages();
        // rosa is still its assignee and watcher, but no longer a member of the project.
        mvc.perform(as(delete("/api/projects/ODT/members/rosa"), mario)).andExpect(status().isNoContent());

        mark("ODT-2", "archive");
        assertThat(recipients()).containsExactly("luisa", "paola");
        mark("ODT-2", "restore");

        // A level that lets in the admins and paola: luisa, who watches, is not told.
        mvc.perform(as(post("/api/projects/ODT/security-levels"), mario)
                .content("{\"name\":\"Staff\",\"members\":\"role:admin\\nuser:paola\"}")).andExpect(status().isCreated());
        String issue = mvc.perform(as(get("/api/issues/ODT-2"), mario)).andReturn().getResponse().getContentAsString();
        int version = JsonPath.read(issue, "$.version");
        mvc.perform(as(patch("/api/issues/ODT-2"), mario)
                .content("{\"assignee\":null,\"securityLevel\":\"Staff\",\"version\":" + version + "}")).andExpect(status().isOk());
        forgetMessages();

        mark("ODT-2", "archive");
        assertThat(recipients()).containsExactly("paola");
        mark("ODT-2", "restore");
        assertThat(recipients()).containsExactly("paola", "paola");
    }

    /** A subtask that follows its parent sends no message: who follows the parent has had one. */
    @Test
    void aStoryArchivedWithItsSubtasksIsOneMessage() throws Exception {
        ArchivePermission.give(schemes, jdbc, "ALPHA");
        mvc.perform(as(post("/api/projects/ODT/issues"), mario).content("{\"summary\":\"Checkout\",\"type\":\"story\"}"))
                .andExpect(status().isCreated());
        for (String subtask : List.of("Form", "Check", "Send")) {
            mvc.perform(as(post("/api/projects/ODT/issues"), mario)
                            .content("{\"summary\":\"" + subtask + "\",\"type\":\"subtask\",\"parent\":\"ODT-2\"}"))
                    .andExpect(status().isCreated());
        }
        for (String key : List.of("ODT-2", "ODT-3", "ODT-4", "ODT-5")) {
            watch(key, luisa);
        }
        // paola follows a subtask only: she finds it in its history.
        watch("ODT-3", paola);
        forgetMessages();

        mark("ODT-2", "archive");
        assertThat(recipients()).containsExactly("luisa");
        mvc.perform(as(get("/api/notifications"), luisa))
                .andExpect(jsonPath("$[0].title").value("mario archived ODT-2"));
        mark("ODT-2", "restore");
        assertThat(recipients()).containsExactly("luisa", "luisa");
    }

    @Test
    void theSettingsHaveARowForArchivedAndRestoredThatTurnsItOff() throws Exception {
        mvc.perform(as(get("/api/notifications/preferences/fields"), luisa))
                .andExpect(jsonPath("$.length()").value(16))
                .andExpect(jsonPath("$[12].key").value("movedApp"))
                .andExpect(jsonPath("$[14].key").value("archivedApp"))
                .andExpect(jsonPath("$[14].label").value("Archived or restored: an issue you follow: in the application"))
                .andExpect(jsonPath("$[15].key").value("archivedEmail"))
                .andExpect(jsonPath("$[15].label").value("Archived or restored: an issue you follow: by email"));
        mvc.perform(as(get("/api/notifications/preferences/fields"), luisa).header("Accept-Language", "it"))
                .andExpect(jsonPath("$[14].label")
                        .value("Una issue che segui archiviata o ripristinata: nell'applicazione"))
                .andExpect(jsonPath("$[15].label").value("Una issue che segui archiviata o ripristinata: per mail"));

        followed();
        mvc.perform(as(put("/api/notifications/preferences"), luisa)
                        .content("{\"channels\":{\"archivedApp\":false,\"archivedEmail\":\"off\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.channels.archivedApp").value(false))
                .andExpect(jsonPath("$.channels.archivedEmail").value("off"));
        mark("ODT-2", "archive");
        mark("ODT-2", "restore");
        assertThat(recipients()).containsExactly("rosa", "rosa");
    }

    /** A user who saved their settings before the kind was there has no row for it. */
    @Test
    void theSettingsSavedBeforeStayAsTheyAre() throws Exception {
        for (String kind : List.of("mentioned", "shared", "assigned", "review_requested", "commented", "transitioned",
                "moved")) {
            jdbc.update("INSERT INTO odt_notification.preference (tenant_id, username, kind, in_app, email, language) "
                    + "VALUES ('ALPHA', 'luisa', ?, false, 'off', 'it')", kind);
        }
        mvc.perform(as(get("/api/notifications/preferences"), luisa))
                .andExpect(jsonPath("$.channels.mentionedApp").value(false))
                .andExpect(jsonPath("$.channels.movedEmail").value("off"))
                .andExpect(jsonPath("$.channels.archivedApp").value(true))
                .andExpect(jsonPath("$.channels.archivedEmail").value("daily"));
        // Saved again with nothing changed: the new kind is written with them.
        mvc.perform(as(put("/api/notifications/preferences"), luisa).content("{\"channels\":{}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.channels.mentionedApp").value(false))
                .andExpect(jsonPath("$.channels.archivedEmail").value("daily"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_notification.preference WHERE username = 'luisa'",
                Integer.class)).isEqualTo(8);
    }

    @Test
    void readOnlyOwnMessagesInTheTenantAndGoneWithTheIssue() throws Exception {
        mvc.perform(as(post("/api/issues/ODT-1/comments"), luisa).content("{\"body\":\"@mario look\"}"))
                .andExpect(status().isCreated());
        await(this::messages, 1);
        String list = mvc.perform(as(get("/api/notifications"), mario)).andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(list, "$[0].id");

        // Someone else's identifier marks nothing.
        mvc.perform(as(post("/api/notifications/read"), luisa).content("{\"ids\":[\"" + id + "\"]}"))
                .andExpect(status().isNoContent());
        mvc.perform(as(get("/api/notifications"), mario)).andExpect(jsonPath("$[0].read").value(false));
        mvc.perform(as(post("/api/notifications/read"), mario).content("{\"ids\":[\"" + id + "\"]}"))
                .andExpect(status().isNoContent());
        mvc.perform(as(get("/api/notifications"), mario)).andExpect(jsonPath("$[0].read").value(true));
        mvc.perform(as(post("/api/notifications/read"), mario).content("{\"ids\":[]}")).andExpect(status().isBadRequest());

        // Another tenant sees none of them.
        mvc.perform(as(get("/api/notifications"), ugo)).andExpect(jsonPath("$.length()").value(0));

        // A deleted issue takes its messages away.
        mvc.perform(as(delete("/api/issues/ODT-1"), mario)).andExpect(status().isNoContent());
        await(this::messages, 0);
    }
}
