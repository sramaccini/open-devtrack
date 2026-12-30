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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.logicwarez.authz.session.SessionAuthentication;
import com.logicwarez.authz.session.SessionContext;
import com.logicwarez.opendevtrack.TestInfrastructure;
import com.logicwarez.opendevtrack.access.ArchivePermission;
import com.logicwarez.opendevtrack.access.PermissionSchemes;
import jakarta.servlet.Filter;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.hamcrest.Matchers;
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
 * What the reads of the module show, name and leave out of an archived issue (ADR-39; users in
 * {@code project/users.sql}): mario is the admin of ODT, with {@code odt.issue.archive} from {@link ArchivePermission}.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql("/project/users.sql")
class ArchivedReadsApiTest {

    private static final String ORIGIN = "http://localhost:8090";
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

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        TestInfrastructure.awaitListeners(jdbc);
        jdbc.execute("TRUNCATE odt_project.project, odt_access.project_member, odt_issue.issue, "
                + "odt_search.issue_doc CASCADE");
        ArchivePermission.give(schemes, jdbc, "ALPHA");
        project("ODT");
    }

    @AfterEach
    void takeThePermissionBack() {
        TestInfrastructure.awaitListeners(jdbc);
        ArchivePermission.take(schemes, jdbc);
    }

    private void project(String key) throws Exception {
        mvc.perform(as(post("/api/projects"), mario).content("{\"key\":\"" + key + "\",\"name\":\"" + key + "\"}"))
                .andExpect(status().isCreated());
    }

    private void issue(String project, String type, String summary, String parent) throws Exception {
        mvc.perform(as(post("/api/projects/" + project + "/issues"), mario).content("{\"type\":\"" + type
                        + "\",\"summary\":\"" + summary + "\"" + (parent == null ? "" : ",\"parent\":\"" + parent + "\"") + "}"))
                .andExpect(status().isCreated());
    }

    private String read(String url) throws Exception {
        return mvc.perform(as(get(url), mario)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private <T> T at(String url, String path) throws Exception {
        return JsonPath.read(read(url), path);
    }

    private int version(String key) throws Exception {
        return at("/api/issues/" + key, "$.version");
    }

    private void archived(String key) throws Exception {
        mvc.perform(as(post("/api/issues/" + key + "/archive"), mario).content("{\"version\":" + version(key) + "}"))
                .andExpect(status().isOk());
    }

    private void restored(String key) throws Exception {
        mvc.perform(as(post("/api/issues/" + key + "/restore"), mario).content("{\"version\":" + version(key) + "}"))
                .andExpect(status().isOk());
    }

    private void done(String key) throws Exception {
        for (String transition : List.of("start", "finish")) {
            mvc.perform(as(post("/api/issues/" + key + "/transitions"), mario)
                            .content("{\"transition\":\"" + transition + "\",\"version\":" + version(key) + "}"))
                    .andExpect(status().isOk());
        }
    }

    private void link(String from, String to) throws Exception {
        mvc.perform(as(post("/api/issues/" + from + "/links"), mario)
                        .content("{\"relation\":\"blocks\",\"issue\":\"" + to + "\"}"))
                .andExpect(status().isCreated());
    }

    private UUID id(String key) {
        return jdbc.queryForObject("SELECT i.id FROM odt_issue.issue i JOIN odt_project.project p ON p.id = i.project_id "
                + "WHERE p.tenant_id = 'ALPHA' AND p.project_key || '-' || i.number = ?", UUID.class, key);
    }

    private Map<String, Object> marks(UUID id) {
        return jdbc.queryForMap("SELECT archived_at, archived_by, archived_with, parent_id FROM odt_issue.issue "
                + "WHERE id = ?", id);
    }

    @Test
    void theListOfAProjectLeavesArchivedIssuesOut() throws Exception {
        issue("ODT", "task", "Login fails", null);
        issue("ODT", "task", "Login slow", null);
        issue("ODT", "task", "Checkout", null);
        for (String key : List.of("ODT-1", "ODT-2")) {
            mvc.perform(as(patch("/api/issues/" + key), mario)
                    .content("{\"assignee\":\"mario\",\"version\":" + version(key) + "}")).andExpect(status().isOk());
        }
        mvc.perform(as(post("/api/issues/ODT-1/transitions"), mario)
                .content("{\"transition\":\"start\",\"version\":" + version("ODT-1") + "}")).andExpect(status().isOk());
        archived("ODT-1");

        String list = "/api/projects/ODT/issues";
        assertThat(this.<List<String>>at(list, "$[*].key")).containsExactly("ODT-3", "ODT-2");
        assertThat(this.<List<String>>at(list + "?archived=false", "$[*].key")).containsExactly("ODT-3", "ODT-2");
        assertThat(this.<List<String>>at(list + "?archived=true", "$[*].key")).containsExactly("ODT-1");
        for (String filter : List.of("status=in_progress", "assignee=me", "q=login")) {
            assertThat(this.<List<String>>at(list + "?archived=true&" + filter, "$[*].key")).containsExactly("ODT-1");
        }
        assertThat(this.<List<String>>at(list + "?status=in_progress", "$[*].key")).isEmpty();
        assertThat(this.<List<String>>at(list + "?assignee=me", "$[*].key")).containsExactly("ODT-2");
        assertThat(this.<List<String>>at(list + "?q=login", "$[*].key")).containsExactly("ODT-2");
    }

    @Test
    void theArchivedSubtasksOfAnActiveIssueAreOnlyNamed() throws Exception {
        issue("ODT", "story", "Sign in", null);
        for (String summary : List.of("A", "C", "B", "D")) {
            issue("ODT", "subtask", summary, "ODT-1");
        }
        done("ODT-2");
        done("ODT-5");
        String children = "/api/issues/ODT-1/children";
        assertThat(this.<String>at(children, "$.archivedKeys")).isEmpty();
        assertThat(this.<Integer>at(children, "$.total")).isEqualTo(4);

        // Archived in this order, named in that of their numbers.
        archived("ODT-5");
        archived("ODT-3");
        mvc.perform(as(get(children), mario))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].key").value("ODT-2"))
                .andExpect(jsonPath("$.items[0].archived").value(false))
                .andExpect(jsonPath("$.items[1].key").value("ODT-4"))
                .andExpect(jsonPath("$.items[1].archived").value(false))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.done").value(1))
                .andExpect(jsonPath("$.progress.todo").value(1))
                .andExpect(jsonPath("$.progress.done").value(1))
                .andExpect(jsonPath("$.keys").value("ODT-2, ODT-4"))
                .andExpect(jsonPath("$.archivedKeys").value("ODT-3, ODT-5"));

        // An archived issue shows all it holds.
        restored("ODT-5");
        archived("ODT-1");
        mvc.perform(as(get(children), mario))
                .andExpect(jsonPath("$.items.length()").value(4))
                .andExpect(jsonPath("$.items[*].archived").value(Matchers.contains(true, true, true, true)))
                .andExpect(jsonPath("$.total").value(4))
                .andExpect(jsonPath("$.done").value(2))
                .andExpect(jsonPath("$.progress.todo").value(2))
                .andExpect(jsonPath("$.keys").value("ODT-2, ODT-3, ODT-4, ODT-5"))
                .andExpect(jsonPath("$.archivedKeys").value(""));
    }

    @Test
    void theEpicAndItsPanelCountActiveIssuesOnly() throws Exception {
        issue("ODT", "epic", "Sign in", null);
        issue("ODT", "epic", "Payments", null);
        issue("ODT", "story", "Password", "ODT-1");
        issue("ODT", "story", "Passkey", "ODT-1");
        done("ODT-4");
        archived("ODT-4");

        mvc.perform(as(get("/api/issues/ODT-1/children"), mario))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].key").value("ODT-3"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.done").value(0))
                .andExpect(jsonPath("$.keys").value("ODT-3"))
                .andExpect(jsonPath("$.archivedKeys").value("ODT-4"));
        mvc.perform(as(get("/api/projects/ODT/epics"), mario))
                .andExpect(jsonPath("$[0].key").value("ODT-1"))
                .andExpect(jsonPath("$[0].done").value(0))
                .andExpect(jsonPath("$[0].total").value(1))
                .andExpect(jsonPath("$[0].progress").value("0/1"));

        archived("ODT-2");
        assertThat(this.<List<String>>at("/api/projects/ODT/epics", "$[*].key")).containsExactly("ODT-1");
    }

    /**
     * An active epic and an active story among more archived issues than every limit of the choices: the epic has the
     * highest number, the story one of the lowest.
     */
    @Test
    void noChoiceOffersAnArchivedIssue() throws Exception {
        issue("ODT", "epic", "Sign in", null);
        issue("ODT", "story", "Old story", null);
        issue("ODT", "task", "Picker", null);
        jdbc.update("UPDATE odt_issue.issue SET labels = ARRAY['zeta'] WHERE id = ?", id("ODT-2"));
        // 2001 archived epics, each with a label that comes before «zeta», and 30 archived stories.
        for (Object[] copy : List.of(new Object[] {"ODT-1", 1000, 3000}, new Object[] {"ODT-2", 3001, 3030})) {
            jdbc.update("INSERT INTO odt_issue.issue SELECT (jsonb_populate_record(i, jsonb_build_object("
                    + "'id', gen_random_uuid(), 'number', g, 'labels', jsonb_build_array('a' || g), "
                    + "'archived_at', now(), 'archived_by', 'mario'))).* "
                    + "FROM odt_issue.issue i, generate_series(?, ?) g WHERE i.id = ?", copy[1], copy[2], id((String) copy[0]));
        }
        jdbc.update("UPDATE odt_issue.issue SET number = 5000 WHERE id = ?", id("ODT-1"));

        assertThat(this.<List<String>>at("/api/projects/ODT/parents?type=story", "$[*].key")).containsExactly("ODT-5000");
        assertThat(this.<List<String>>at("/api/projects/ODT/parents?type=subtask", "$[*].key"))
                .containsExactly("ODT-2", "ODT-3");
        assertThat(this.<List<String>>at("/api/issues/ODT-3/links/candidates", "$[*].key"))
                .containsExactly("ODT-5000", "ODT-2");
        assertThat(this.<List<String>>at("/api/issues/ODT-3/links/candidates?q=ODT-1000", "$[*].key")).isEmpty();
        assertThat(this.<List<String>>at("/api/projects/ODT/labels", "$[*].name")).containsExactly("zeta");
        assertThat(this.<List<String>>at("/api/projects/ODT/epics", "$[*].key")).containsExactly("ODT-5000");
    }

    @Test
    void theParentAndTheLinkedIssuesSayTheyAreArchived() throws Exception {
        project("WEB");
        issue("ODT", "epic", "Sign in", null);
        issue("ODT", "story", "Password", "ODT-1");
        issue("ODT", "task", "Near", null);
        issue("WEB", "task", "Far", null);
        link("ODT-2", "ODT-3");
        link("ODT-2", "WEB-1");

        mvc.perform(as(get("/api/issues/ODT-2"), mario)).andExpect(jsonPath("$.parent.archived").value(false));
        assertThat(this.<List<Boolean>>at("/api/issues/ODT-2/links", "$[*].archived")).containsExactly(false, false);

        archived("ODT-1");
        archived("WEB-1");
        mvc.perform(as(get("/api/issues/ODT-2"), mario))
                .andExpect(jsonPath("$.parent.archived").value(true))
                .andExpect(jsonPath("$.archived").value(false));
        assertThat(this.<List<Boolean>>at("/api/issues/ODT-2/links", "$[?(@.key == 'WEB-1')].archived"))
                .containsExactly(true);
        assertThat(this.<List<Boolean>>at("/api/issues/ODT-2/links", "$[?(@.key == 'ODT-3')].archived"))
                .containsExactly(false);
        archived("ODT-3");
        assertThat(this.<List<Boolean>>at("/api/issues/ODT-2/links", "$[*].archived")).containsExactly(true, true);
    }

    @Test
    void aMovedStoryTakesItsArchivedSubtasksAlong() throws Exception {
        project("WEB");
        issue("ODT", "story", "Sign in", null);
        for (String summary : List.of("A", "C", "D")) {
            issue("ODT", "subtask", summary, "ODT-1");
        }
        archived("ODT-3");
        archived("ODT-4");
        UUID story = id("ODT-1");
        UUID with = id("ODT-3");
        UUID alone = id("ODT-4");
        // As an archive with the story marks a subtask: no request leaves that under an active story, and a move keeps it.
        jdbc.update("UPDATE odt_issue.issue SET archived_with = ? WHERE id = ?", story, with);
        Map<String, Object> withBefore = marks(with);
        Map<String, Object> aloneBefore = marks(alone);

        mvc.perform(as(post("/api/issues/ODT-1/move"), mario).content("{\"project\":\"WEB\",\"dryRun\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subtasks.length()").value(3))
                .andExpect(jsonPath("$.subtasks[0]").value("ODT-2"))
                .andExpect(jsonPath("$.subtasks[1]").value("ODT-3"))
                .andExpect(jsonPath("$.subtasks[2]").value("ODT-4"));
        mvc.perform(as(post("/api/issues/ODT-1/move"), mario)
                        .content("{\"project\":\"WEB\",\"version\":" + version("ODT-1") + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.key").value("WEB-1"))
                .andExpect(jsonPath("$.subtasks.length()").value(3));

        assertThat(marks(with)).isEqualTo(withBefore);
        assertThat(marks(alone)).isEqualTo(aloneBefore);
        mvc.perform(as(get("/api/issues/ODT-3"), mario))
                .andExpect(jsonPath("$.key").value("WEB-3"))
                .andExpect(jsonPath("$.archived").value(true));
        mvc.perform(as(get("/api/issues/WEB-1/children"), mario))
                .andExpect(jsonPath("$.keys").value("WEB-2"))
                .andExpect(jsonPath("$.archivedKeys").value("WEB-3, WEB-4"));

        // The one marked as archived with the story comes back with it, in the project it is in now.
        archived("WEB-1");
        restored("WEB-1");
        assertThat(marks(with)).containsEntry("archived_at", null).containsEntry("archived_with", null);
        assertThat(marks(alone)).isEqualTo(aloneBefore);
    }

    @Test
    void aDeletedParentTakesItsArchivedSubtasksAndAnEpicLeavesItsArchivedChildren() throws Exception {
        issue("ODT", "epic", "Sign in", null);
        issue("ODT", "story", "Password", "ODT-1");
        issue("ODT", "subtask", "Form", "ODT-2");
        issue("ODT", "subtask", "Mail", "ODT-2");
        issue("ODT", "story", "Passkey", "ODT-1");
        archived("ODT-4");
        archived("ODT-5");
        UUID story = id("ODT-5");
        Map<String, Object> before = marks(story);

        mvc.perform(as(delete("/api/issues/ODT-2"), mario)).andExpect(status().isNoContent());
        for (String key : List.of("ODT-2", "ODT-3", "ODT-4")) {
            mvc.perform(as(get("/api/issues/" + key), mario)).andExpect(status().isNotFound());
        }
        mvc.perform(as(delete("/api/issues/ODT-1"), mario)).andExpect(status().isNoContent());
        assertThat(marks(story)).containsEntry("parent_id", null)
                .containsEntry("archived_at", before.get("archived_at")).containsEntry("archived_by", "mario");
    }

    @Test
    void theExportSaysWhatIsArchived() throws Exception {
        issue("ODT", "epic", "Sign in", null);
        issue("ODT", "story", "Password", "ODT-1");
        issue("ODT", "subtask", "Form", "ODT-2");
        issue("ODT", "subtask", "Mail", "ODT-2");
        issue("ODT", "task", "Linked", null);
        link("ODT-2", "ODT-5");
        mvc.perform(as(get("/api/issues/ODT-2/export"), mario))
                .andExpect(jsonPath("$.issue.archived").value(false))
                .andExpect(jsonPath("$.issue.archivedAt").doesNotExist())
                .andExpect(jsonPath("$.issue.archivedBy").doesNotExist())
                .andExpect(jsonPath("$.issue.parent.archived").value(false))
                .andExpect(jsonPath("$.links[0].archived").value(false))
                .andExpect(jsonPath("$.children[0].archived").value(false));
        assertThat(document("ODT-2", "docx", "en")).doesNotContain("Archived");

        archived("ODT-1");
        archived("ODT-4");
        archived("ODT-5");
        mvc.perform(as(get("/api/issues/ODT-2/export"), mario))
                .andExpect(jsonPath("$.schema").value(1))
                .andExpect(jsonPath("$.issue.archived").value(false))
                .andExpect(jsonPath("$.issue.parent.archived").value(true))
                .andExpect(jsonPath("$.links[0].archived").value(true))
                .andExpect(jsonPath("$.children.length()").value(2))
                .andExpect(jsonPath("$.children[0].archived").value(false))
                .andExpect(jsonPath("$.children[1].archived").value(true));
        // Beside the status of the linked issue and of the archived subtask, not of the other one.
        for (String format : List.of("docx", "odt")) {
            assertThat(document("ODT-2", format, "en").split("To do \\(Archived\\)", -1)).hasSize(3);
            assertThat(document("ODT-2", format, "it").split(" \\(Archiviata\\)", -1)).hasSize(3);
        }

        archived("ODT-2");
        mvc.perform(as(get("/api/issues/ODT-2/export"), mario))
                .andExpect(jsonPath("$.issue.archived").value(true))
                .andExpect(jsonPath("$.issue.archivedAt").isNotEmpty())
                .andExpect(jsonPath("$.issue.archivedBy").value("mario"));
        // Its own status too, and both subtasks.
        assertThat(document("ODT-2", "docx", "en").split("To do \\(Archived\\)", -1)).hasSize(5);
    }

    /** The text of the document that exports the issue: the XML of its body. */
    private String document(String key, String format, String language) throws Exception {
        byte[] file = mvc.perform(as(get("/api/issues/" + key + "/export?format=" + format), mario)
                        .header("Accept-Language", language))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        String part = format.equals("docx") ? "word/document.xml" : "content.xml";
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(file))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (entry.getName().equals(part)) {
                    return new String(zip.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
        }
        throw new IOException("No " + part + " in the file");
    }
}
