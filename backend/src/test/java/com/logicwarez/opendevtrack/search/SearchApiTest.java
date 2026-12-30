/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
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
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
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
 * Search with ODQL and the saved filters (ADR-16), on the index written after the commit. Users of
 * {@code project/users.sql}: mario admin of ODT and WEB, luisa developer of ODT only, ugo of another tenant.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql("/project/users.sql")
class SearchApiTest {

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
    Searches searches;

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
    private final SessionAuthentication ugo = session("ugo", "BETA", CREATOR);

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        TestInfrastructure.awaitListeners(jdbc);
        jdbc.execute("TRUNCATE odt_project.project, odt_access.project_member, odt_issue.issue, "
                + "odt_issue.field_definition, odt_agile.issue_plan, "
                + "odt_agile.sprint, odt_agile.sprint_issue, odt_agile.board, odt_agile.board_column, "
                + "odt_collaboration.worklog, odt_search.issue_doc, odt_search.filter CASCADE");
        for (String project : List.of("ODT", "WEB")) {
            mvc.perform(as(post("/api/projects"), mario).content("{\"key\":\"" + project + "\",\"name\":\"" + project + "\"}"))
                    .andExpect(status().isCreated());
        }
        mvc.perform(as(post("/api/projects"), ugo).content("{\"key\":\"ODT\",\"name\":\"Other\"}"))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/projects/ODT/members"), mario).content("{\"username\":\"luisa\",\"role\":\"developer\"}"))
                .andExpect(status().isOk());
        issue(mario, "ODT", """
                {"summary":"Login fails","type":"bug","priority":"highest","assignee":"luisa","labels":["backend"]}""");
        issue(mario, "ODT", """
                {"summary":"Checkout with a coupon","type":"story","description":"Il caffè è offerto perché sì"}""");
        issue(luisa, "ODT", """
                {"summary":"50% off banner","type":"task","priority":"low","labels":["frontend","promo"],
                 "custom":{}}""");
        issue(mario, "WEB", """
                {"summary":"Login page colours","type":"bug"}""");
        issue(ugo, "ODT", """
                {"summary":"Login of another tenant","type":"bug"}""");
        await(() -> docs() == 5);
    }

    private void issue(SessionAuthentication who, String project, String body) throws Exception {
        mvc.perform(as(post("/api/projects/" + project + "/issues"), who).content(body)).andExpect(status().isCreated());
    }

    private int docs() {
        return jdbc.queryForObject("SELECT count(*) FROM odt_search.issue_doc", Integer.class);
    }

    /** The index is written after the commit, on another thread: wait until it shows what is expected. */
    private static void await(BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 100 && !done.getAsBoolean(); i++) {
            Thread.sleep(50);
        }
        assertThat(done.getAsBoolean()).isTrue();
    }

    private List<String> keys(SessionAuthentication who, String query) throws Exception {
        String body = mvc.perform(as(post("/api/search"), who).content("{\"query\":" + json(query) + ",\"size\":50}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.items[*].key");
    }

    private static String json(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    @Test
    void queriesFindTheIssuesOfTheProjectsTheUserSees() throws Exception {
        assertThat(keys(mario, "type = bug ORDER BY key")).containsExactly("ODT-1", "WEB-1");
        assertThat(keys(luisa, "type = bug")).containsExactly("ODT-1");
        assertThat(keys(luisa, "project = WEB")).isEmpty();
        assertThat(keys(ugo, "summary ~ login")).containsExactly("ODT-1");
        assertThat(keys(mario, "assignee = luisa")).containsExactly("ODT-1");
        assertThat(keys(luisa, "assignee = currentUser()")).containsExactly("ODT-1");
        assertThat(keys(mario, "priority >= high")).containsExactly("ODT-1");
        assertThat(keys(mario, "priority < medium")).containsExactly("ODT-3");
        assertThat(keys(mario, "labels IN (promo, backend) ORDER BY key DESC")).containsExactly("ODT-3", "ODT-1");
        assertThat(keys(mario, "labels IS EMPTY ORDER BY key")).containsExactly("ODT-2", "WEB-1");
        assertThat(keys(mario, "summary ~ \"50%\"")).containsExactly("ODT-3");
        // Full text without accents, on the start of the words, through the description too.
        assertThat(keys(mario, "text ~ \"caffe perche\"")).containsExactly("ODT-2");
        assertThat(keys(mario, "text ~ caf")).containsExactly("ODT-2");
        assertThat(keys(mario, "status = \"To do\" AND created >= today ORDER BY key")).hasSize(4);
        assertThat(keys(mario, "reporter = luisa OR NOT (type = bug OR type = task) ORDER BY key"))
                .containsExactly("ODT-2", "ODT-3");
    }

    @Test
    void theIndexFollowsChangesPlansAndDeletions() throws Exception {
        String issue = mvc.perform(as(get("/api/issues/ODT-1"), mario)).andReturn().getResponse().getContentAsString();
        int version = JsonPath.read(issue, "$.version");
        mvc.perform(as(post("/api/issues/ODT-1/transitions"), mario).content("{\"transition\":\"start\",\"version\":"
                + version + "}")).andExpect(status().isOk());
        await(() -> jdbc.queryForObject("SELECT category FROM odt_search.issue_doc WHERE tenant_id = 'ALPHA' AND issue_key = 'ODT-1'",
                String.class).equals("in_progress"));
        assertThat(keys(mario, "category = in_progress")).containsExactly("ODT-1");
        assertThat(keys(mario, "status = \"In corso\"")).containsExactly("ODT-1");
        version = JsonPath.read(mvc.perform(as(get("/api/issues/ODT-1"), mario)).andReturn().getResponse()
                .getContentAsString(), "$.version");
        mvc.perform(as(post("/api/issues/ODT-1/transitions"), mario).content("{\"transition\":\"finish\",\"version\":"
                + version + "}")).andExpect(status().isOk());
        await(() -> jdbc.queryForObject("SELECT resolved_at IS NOT NULL FROM odt_search.issue_doc WHERE tenant_id = 'ALPHA' AND issue_key = 'ODT-1'",
                Boolean.class));
        assertThat(keys(mario, "resolved >= today")).containsExactly("ODT-1");

        mvc.perform(as(put("/api/issues/ODT-2/plan"), mario).content("{\"points\":5}")).andExpect(status().isOk());
        await(() -> jdbc.queryForObject("SELECT points FROM odt_search.issue_doc WHERE tenant_id = 'ALPHA' AND issue_key = 'ODT-2'",
                Integer.class) != null);
        assertThat(keys(mario, "points >= 3")).containsExactly("ODT-2");

        // With no sprint yet every issue is in the backlog, as a group and as a sort.
        mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"project = ODT\",\"groupBy\":[\"sprint\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groups.length()").value(1))
                .andExpect(jsonPath("$.groups[0].value").value("Backlog"));
        mvc.perform(as(post("/api/search"), mario).content("""
                        {"query":"project = ODT","sort":{"field":"sprint","direction":"asc"}}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].sprint").value("Backlog"));

        String sprint = mvc.perform(as(post("/api/projects/ODT/sprints"), mario).content("{}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String sprintId = JsonPath.read(sprint, "$.id");
        String sprintName = JsonPath.read(sprint, "$.name");
        mvc.perform(as(post("/api/projects/ODT/backlog/cards/ODT-3/move"), mario).content("{\"column\":\"" + sprintId + "\"}"))
                .andExpect(status().isOk());
        await(() -> jdbc.queryForObject("SELECT sprint_id IS NOT NULL FROM odt_search.issue_doc WHERE tenant_id = 'ALPHA' AND issue_key = 'ODT-3'",
                Boolean.class));
        assertThat(keys(mario, "sprint IN openSprints()")).containsExactly("ODT-3");
        assertThat(keys(mario, "sprint = \"" + sprintName + "\"")).containsExactly("ODT-3");
        assertThat(keys(mario, "project = ODT AND sprint IS EMPTY ORDER BY rank")).containsExactly("ODT-1", "ODT-2");
        // The sprint as a column, a group in its order and a sort (ADR-26): the issues in no sprint are the backlog.
        mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"project = ODT\",\"groupBy\":[\"sprint\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groups[0].value").value(sprintName))
                .andExpect(jsonPath("$.groups[0].count").value(1))
                .andExpect(jsonPath("$.groups[1].value").value("Backlog"))
                .andExpect(jsonPath("$.groups[1].count").value(2));
        mvc.perform(as(post("/api/search"), mario).content("""
                        {"query":"project = ODT","groupBy":["sprint"],"groupPath":[{"field":"sprint","value":"Backlog"}]}"""))
                .andExpect(jsonPath("$.items.length()").value(2));
        mvc.perform(as(post("/api/search"), luisa).content("""
                        {"query":"project = ODT","sort":{"field":"sprint","direction":"asc"}}"""))
                .andExpect(jsonPath("$.items[0].key").value("ODT-3"))
                .andExpect(jsonPath("$.items[0].sprint").value(sprintName))
                .andExpect(jsonPath("$.items[0].sprintState").value("planned"))
                .andExpect(jsonPath("$.items[0]._perm.plan").value(true))
                .andExpect(jsonPath("$.items[1].sprint").value("Backlog"));
        mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"project = ODT\",\"distinct\":\"sprint\"}"))
                .andExpect(jsonPath("$.values").value(org.hamcrest.Matchers.containsInAnyOrder(sprintName, "Backlog")));

        mvc.perform(as(delete("/api/issues/ODT-2"), mario)).andExpect(status().isNoContent());
        await(() -> docs() == 4);
    }

    @Test
    void customFieldsAreSearchedAlsoByOneOfSeveralChoices() throws Exception {
        for (String field : List.of("""
                {"key":"platforms","label":"Platforms","type":"multiselect","options":"web\\nandroid\\nios"}""", """
                {"key":"customer","label":"Customer","type":"text"}""")) {
            mvc.perform(as(post("/api/projects/ODT/field-definitions"), mario).content(field))
                    .andExpect(status().isCreated());
        }
        issue(mario, "ODT", """
                {"summary":"Push messages","type":"story","custom":{"platforms":["ios","android"],"customer":"ACME"}}""");
        issue(mario, "ODT", """
                {"summary":"Web push","type":"story","custom":{"platforms":["web"]}}""");
        await(() -> docs() == 7);
        assertThat(keys(mario, "custom.platforms = ios")).containsExactly("ODT-4");
        assertThat(keys(mario, "custom.platforms IN (web, android) ORDER BY key")).containsExactly("ODT-4", "ODT-5");
        assertThat(keys(mario, "project = ODT AND custom.platforms != ios ORDER BY key"))
                .containsExactly("ODT-1", "ODT-2", "ODT-3", "ODT-5");
        assertThat(keys(mario, "custom.platforms NOT IN (ios, web) AND custom.platforms IS NOT EMPTY")).isEmpty();
        assertThat(keys(mario, "custom.platforms ~ andr")).containsExactly("ODT-4");
        assertThat(keys(mario, "custom.customer = ACME")).containsExactly("ODT-4");
    }

    @Test
    void linksAreSearchedAsInJira() throws Exception {
        link("ODT-1", "blocks", "ODT-2");
        link("ODT-3", "relates", "WEB-1");
        await(() -> jdbc.queryForObject("SELECT count(*) FROM odt_search.issue_doc WHERE cardinality(links) > 0",
                Integer.class) == 4);
        assertThat(keys(mario, "linked = ODT-1")).containsExactly("ODT-2");
        assertThat(keys(mario, "linked IN (ODT-1, WEB-1) ORDER BY key")).containsExactly("ODT-2", "ODT-3");
        assertThat(keys(mario, "linkType = blocks ORDER BY key")).containsExactly("ODT-1", "ODT-2");
        assertThat(keys(mario, "linkType != blocks AND linked IS NOT EMPTY ORDER BY key")).containsExactly("ODT-3", "WEB-1");
        assertThat(keys(mario, "linked IS EMPTY")).isEmpty();
        // As the issue named reads the link: ODT-1 blocks ODT-2, which is blocked by ODT-1; relates reads alike from both ends.
        assertThat(keys(mario, "key IN linkedIssues(ODT-1, blocks)")).containsExactly("ODT-2");
        assertThat(keys(mario, "key IN linkedIssues(ODT-2, blocks)")).isEmpty();
        assertThat(keys(mario, "key IN linkedIssues(ODT-2, blocked_by)")).containsExactly("ODT-1");
        assertThat(keys(mario, "key IN linkedIssues(WEB-1, relates)")).containsExactly("ODT-3");
        assertThat(keys(mario, "key IN (ODT-1, linkedIssues(ODT-3)) ORDER BY key")).containsExactly("ODT-1", "WEB-1");
        assertThat(keys(mario, "project = ODT AND key NOT IN linkedIssues(ODT-1) ORDER BY key"))
                .containsExactly("ODT-1", "ODT-3");
        // An issue of a project the user does not see is not named by the links.
        assertThat(keys(luisa, "linked = WEB-1")).isEmpty();
        assertThat(keys(luisa, "key IN linkedIssues(WEB-1)")).isEmpty();
        for (String wrong : List.of("linkType = causes", "key IN linkedIssues(ODT-1, causes)", "key IN linkedIssues()")) {
            mvc.perform(as(post("/api/search"), mario).content("{\"query\":" + json(wrong) + "}"))
                    .andExpect(status().isBadRequest());
        }
        // The links of a deleted issue go from the issues at their other ends.
        mvc.perform(as(delete("/api/issues/ODT-2"), mario)).andExpect(status().isNoContent());
        await(() -> {
            try {
                return keys(mario, "linkType = blocks").isEmpty();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private void link(String from, String relation, String to) throws Exception {
        mvc.perform(as(post("/api/issues/" + from + "/links"), mario)
                .content("{\"relation\":\"" + relation + "\",\"issue\":\"" + to + "\"}")).andExpect(status().isCreated());
    }

    @Test
    void flaggedIssuesAreSearchedAsInJira() throws Exception {
        mvc.perform(as(put("/api/issues/ODT-2/flag"), mario)).andExpect(status().isNoContent());
        await(() -> jdbc.queryForObject("SELECT flagged IS NOT NULL FROM odt_search.issue_doc WHERE tenant_id = 'ALPHA'"
                + " AND issue_key = 'ODT-2'", Boolean.class));
        assertThat(keys(mario, "flagged = Impediment")).containsExactly("ODT-2");
        assertThat(keys(mario, "flagged IS NOT EMPTY")).containsExactly("ODT-2");
        assertThat(keys(mario, "flagged IS EMPTY ORDER BY key")).containsExactly("ODT-1", "ODT-3", "WEB-1");
        // The rows carry the flag, for the highlight of the tables.
        mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"key IN (ODT-1, ODT-2) ORDER BY key\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].flag").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.items[1].flag").value("impediment"));
        mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"flagged = yes\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(delete("/api/issues/ODT-2/flag"), mario)).andExpect(status().isNoContent());
        await(() -> jdbc.queryForObject("SELECT flagged IS NULL FROM odt_search.issue_doc WHERE tenant_id = 'ALPHA'"
                + " AND issue_key = 'ODT-2'", Boolean.class));
        assertThat(keys(mario, "flagged IS NOT EMPTY")).isEmpty();
    }

    @Test
    void archivedIssuesAreSearchedOnlyByTheFieldArchived() throws Exception {
        String issue = mvc.perform(as(get("/api/issues/ODT-2"), mario)).andReturn().getResponse().getContentAsString();
        int version = JsonPath.read(issue, "$.version");
        mvc.perform(as(post("/api/issues/ODT-2/archive"), mario).content("{\"version\":" + version + "}"))
                .andExpect(status().isOk());
        assertThat(keys(mario, "ORDER BY key")).containsExactly("ODT-1", "ODT-3", "WEB-1");
        assertThat(keys(mario, "archived = true")).containsExactly("ODT-2");
        assertThat(keys(mario, "project = ODT AND archived = TRUE")).containsExactly("ODT-2");
        assertThat(keys(mario, "archived = false ORDER BY key")).containsExactly("ODT-1", "ODT-3", "WEB-1");
        assertThat(keys(mario, "archived IN (true, false) ORDER BY key"))
                .containsExactly("ODT-1", "ODT-2", "ODT-3", "WEB-1");
        // Who does not see the project finds nothing more with the field.
        assertThat(keys(ugo, "archived = true")).isEmpty();
        mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"archived = yes\"}"))
                .andExpect(status().isBadRequest());
        words("arch", "arch", "archived ");
        words("archived = ", "", "true ", "false ");
    }

    private void archive(String key) throws Exception {
        int version = JsonPath.read(mvc.perform(as(get("/api/issues/" + key), mario)).andReturn().getResponse()
                .getContentAsString(), "$.version");
        mvc.perform(as(post("/api/issues/" + key + "/archive"), mario).content("{\"version\":" + version + "}"))
                .andExpect(status().isOk());
        await(() -> jdbc.queryForObject("SELECT archived FROM odt_search.issue_doc WHERE tenant_id = 'ALPHA'"
                + " AND issue_key = ?", Boolean.class, key));
    }

    /** What the table of a list gets: the request of the search with {@code activeOnly}. */
    private Object active(SessionAuthentication who, String query, String rest, String path) throws Exception {
        String body = mvc.perform(as(post("/api/search"), who)
                        .content("{\"query\":" + json(query) + ",\"activeOnly\":true" + rest + "}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, path);
    }

    @Test
    void theListsAskForActiveIssuesOnlyWhateverTheQuerySays() throws Exception {
        assertThat(quick(mario, "promo")).containsExactly("ODT-3");
        words("labels = ", "", "backend ", "frontend ", "promo ");
        mvc.perform(as(post("/api/filters"), luisa).content(
                "{\"name\":\"Mine\",\"query\":\"reporter = currentUser()\",\"onDashboard\":true}"))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/filters"), luisa).content(
                "{\"name\":\"Old\",\"query\":\"archived = true\",\"onDashboard\":true}"))
                .andExpect(status().isCreated());
        mvc.perform(as(get("/api/me/summary"), luisa)).andExpect(jsonPath("$.reported").value(1));
        archive("ODT-3");

        // Rows, totals, groups and values of a column: no archived issue, whatever the query says.
        for (String query : List.of("", "archived = true", "archived IN (true, false) OR key = ODT-1")) {
            List<String> expected = query.equals("") ? List.of("ODT-1", "ODT-2", "WEB-1")
                    : query.equals("archived = true") ? List.of() : List.of("ODT-1", "ODT-2", "WEB-1");
            String sorted = ",\"sort\":{\"field\":\"key\",\"direction\":\"asc\"}";
            assertThat(active(mario, query, sorted, "$.items[*].key")).as(query).isEqualTo(expected);
            assertThat(active(mario, query, "", "$.total")).as(query).isEqualTo(expected.size());
            assertThat(active(mario, query, ",\"groupBy\":[\"type\"]", "$.groups[*].value")).as(query)
                    .isEqualTo(expected.isEmpty() ? List.of() : List.of("bug", "story"));
            assertThat(active(mario, query, ",\"distinct\":\"key\"", "$.values")).as(query).isEqualTo(expected);
        }
        // Without the field, the query says what it finds, as ODQL has it.
        assertThat(keys(mario, "archived = true")).containsExactly("ODT-3");
        assertThat(keys(mario, "archived IN (true, false) OR key = ODT-1 ORDER BY key"))
                .containsExactly("ODT-1", "ODT-2", "ODT-3", "WEB-1");

        // A row says whether it is archived, and an archived one is not planned, ranked or edited.
        mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"archived = true\"}"))
                .andExpect(jsonPath("$.items[0].archived").value(true))
                .andExpect(jsonPath("$.items[0]._perm.plan").value(false))
                .andExpect(jsonPath("$.items[0]._perm.rank").value(false))
                .andExpect(jsonPath("$.items[0]._perm.edit").value(false));
        mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"key = ODT-1\"}"))
                .andExpect(jsonPath("$.items[0].archived").value(false))
                .andExpect(jsonPath("$.items[0]._perm.plan").value(true))
                .andExpect(jsonPath("$.items[0]._perm.edit").value(true));

        // The box of the top bar, not by a word, a label or the key; the labels offered.
        assertThat(quick(mario, "banner")).isEmpty();
        assertThat(quick(mario, "promo")).isEmpty();
        assertThat(quick(mario, "odt-3")).isEmpty();
        words("labels = ", "", "backend ");

        // The counts of the dashboard, and a saved filter that names the field.
        mvc.perform(as(get("/api/me/summary"), luisa)).andExpect(jsonPath("$.reported").value(0));
        mvc.perform(as(get("/api/me/filters"), luisa))
                .andExpect(jsonPath("$[*].name").value(contains("Mine", "Old")))
                .andExpect(jsonPath("$[*].count").value(contains(0, 1)));

        // Neither widens what the user sees: another project, another tenant, a security level.
        archive("WEB-1");
        assertThat(keys(luisa, "archived = true")).containsExactly("ODT-3");
        assertThat(active(luisa, "archived IN (true, false)", "", "$.total")).isEqualTo(2);
        assertThat(keys(ugo, "archived = true")).isEmpty();
        assertThat(active(ugo, "archived IN (true, false)", "", "$.total")).isEqualTo(1);
        mvc.perform(as(post("/api/projects/ODT/security-levels"), mario)
                .content("{\"name\":\"Staff\",\"members\":\"role:admin\"}")).andExpect(status().isCreated());
        int version = JsonPath.read(mvc.perform(as(get("/api/issues/ODT-1"), mario)).andReturn().getResponse()
                .getContentAsString(), "$.version");
        mvc.perform(as(patch("/api/issues/ODT-1"), mario)
                .content("{\"securityLevel\":\"Staff\",\"version\":" + version + "}")).andExpect(status().isOk());
        await(() -> jdbc.queryForObject("SELECT security_level_id IS NOT NULL FROM odt_search.issue_doc"
                + " WHERE tenant_id = 'ALPHA' AND issue_key = 'ODT-1'", Boolean.class));
        archive("ODT-1");
        assertThat(keys(luisa, "archived = true")).containsExactly("ODT-3");
        assertThat(active(luisa, "archived IN (true, false)", "", "$.total")).isEqualTo(1);
    }

    @Test
    void estimatesAndTimeSpentAreSearched() throws Exception {
        int version = JsonPath.read(mvc.perform(as(get("/api/issues/ODT-1"), mario)).andReturn().getResponse()
                .getContentAsString(), "$.version");
        mvc.perform(as(patch("/api/issues/ODT-1"), mario).content("""
                        {"originalEstimate":"1d","version":%d}""".formatted(version)))
                .andExpect(status().isOk());
        mvc.perform(as(post("/api/issues/ODT-1/worklogs"), mario).content("{\"timeSpent\":\"1d 2h\"}"))
                .andExpect(status().isCreated());
        await(() -> jdbc.queryForObject("SELECT time_spent FROM odt_search.issue_doc WHERE tenant_id = 'ALPHA'"
                + " AND issue_key = 'ODT-1'", Integer.class) == 600);
        assertThat(keys(mario, "timeSpent > 1d")).containsExactly("ODT-1");
        assertThat(keys(mario, "originalEstimate = 8h AND remainingEstimate = 0")).containsExactly("ODT-1");
        assertThat(keys(mario, "originalEstimate IS EMPTY ORDER BY key")).containsExactly("ODT-2", "ODT-3", "WEB-1");
        mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"key = ODT-1\"}"))
                .andExpect(jsonPath("$.items[0].timeSpent").value("1d 2h"))
                .andExpect(jsonPath("$.items[0].originalEstimate").value("1d"))
                .andExpect(jsonPath("$.items[0].remainingEstimate").value("0m"));
        mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"key = ODT-2\"}"))
                .andExpect(jsonPath("$.items[0].timeSpent").value("0m"))
                .andExpect(jsonPath("$.items[0].originalEstimate").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    void dueDatesAndReviewersAreSearched() throws Exception {
        String yesterday = searches.today().minusDays(1).toString();
        int version = JsonPath.read(mvc.perform(as(get("/api/issues/ODT-1"), mario)).andReturn().getResponse()
                .getContentAsString(), "$.version");
        mvc.perform(as(put("/api/issues/ODT-1"), mario).content("""
                        {"summary":"Login fails","type":"bug","priority":"highest","assignee":"luisa","reviewer":"mario",
                         "startOn":"%s","dueOn":"%s","labels":["backend"],"version":%d}""".formatted(yesterday, yesterday,
                        version)))
                .andExpect(status().isOk());
        await(() -> jdbc.queryForObject("SELECT reviewer IS NOT NULL FROM odt_search.issue_doc WHERE tenant_id = 'ALPHA'"
                + " AND issue_key = 'ODT-1'", Boolean.class));
        assertThat(keys(mario, "reviewer = currentUser()")).containsExactly("ODT-1");
        assertThat(keys(mario, "due < today")).containsExactly("ODT-1");
        assertThat(keys(mario, "due IS EMPTY ORDER BY key")).containsExactly("ODT-2", "ODT-3", "WEB-1");
        assertThat(keys(mario, "start <= today ORDER BY start")).containsExactly("ODT-1");
        mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"key = ODT-1\"}"))
                .andExpect(jsonPath("$.items[0].due").value(yesterday))
                .andExpect(jsonPath("$.items[0].start").value(yesterday))
                .andExpect(jsonPath("$.items[0].reviewer").value("mario"))
                .andExpect(jsonPath("$.items[0].overdue").value("overdue"));
        // The personal dashboard: overdue for the assignee; in review for the reviewer once the work has started.
        mvc.perform(as(get("/api/me/summary"), luisa)).andExpect(jsonPath("$.overdue").value(1));
        mvc.perform(as(get("/api/me/summary"), mario)).andExpect(jsonPath("$.reviewing").value(0));
        version = JsonPath.read(mvc.perform(as(get("/api/issues/ODT-1"), mario)).andReturn().getResponse()
                .getContentAsString(), "$.version");
        mvc.perform(as(post("/api/issues/ODT-1/transitions"), mario).content("{\"transition\":\"start\",\"version\":"
                + version + "}")).andExpect(status().isOk());
        await(() -> jdbc.queryForObject("SELECT category FROM odt_search.issue_doc WHERE tenant_id = 'ALPHA'"
                + " AND issue_key = 'ODT-1'", String.class).equals("in_progress"));
        mvc.perform(as(get("/api/me/summary"), mario)).andExpect(jsonPath("$.reviewing").value(1));
    }

    @Test
    void theTableGroupsFiltersAndSorts() throws Exception {
        mvc.perform(as(post("/api/search"), mario).content("""
                        {"query":"project = ODT","groupBy":["type"],"groupPath":[]}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.groups[0].value").value("bug"))
                .andExpect(jsonPath("$.groups[0].count").value(1));
        mvc.perform(as(post("/api/search"), mario).content("""
                        {"query":"project = ODT","groupBy":["type"],"groupPath":[{"field":"type","value":"story"}]}"""))
                .andExpect(jsonPath("$.items[0].key").value("ODT-2"))
                .andExpect(jsonPath("$.total").value(1));
        mvc.perform(as(post("/api/search"), mario).content("""
                        {"query":"","filters":[{"field":"summary","kind":"text","text":"login"},
                                               {"field":"project","kind":"select","values":["WEB"]}]}"""))
                .andExpect(jsonPath("$.items[*].key").value(org.hamcrest.Matchers.contains("WEB-1")));
        mvc.perform(as(post("/api/search"), mario).content("""
                        {"query":"","sort":{"field":"key","direction":"asc"},"page":1,"size":2}"""))
                .andExpect(jsonPath("$.total").value(4))
                .andExpect(jsonPath("$.items[*].key").value(org.hamcrest.Matchers.contains("ODT-3", "WEB-1")));
        mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"\",\"distinct\":\"type\"}"))
                .andExpect(jsonPath("$.values").value(org.hamcrest.Matchers.contains("bug", "story", "task")));
        mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"\",\"groupBy\":[\"summary\"]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"status IN (todo\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Expected )"))
                .andExpect(jsonPath("$.position").value(16))
                .andExpect(jsonPath("$.expected").value(")"));
        mvc.perform(as(get("/api/search/check").param("q", "colour = red"), mario))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.code").value("odql"))
                .andExpect(jsonPath("$.params.position").value(1))
                .andExpect(jsonPath("$.params.reason").value("Unknown field 'colour'"));
        mvc.perform(as(get("/api/search/check").param("q", "type = bug"), mario))
                .andExpect(jsonPath("$.valid").value(true));
    }

    private List<String> quick(SessionAuthentication who, String text) throws Exception {
        String body = mvc.perform(as(get("/api/search/quick").param("q", text), who))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$[*].key");
    }

    @Test
    void theSearchBoxFindsIssuesByKeyOrWords() throws Exception {
        assertThat(quick(mario, "odt-1")).containsExactly("ODT-1");
        assertThat(quick(mario, "log")).containsExactlyInAnyOrder("ODT-1", "WEB-1");
        assertThat(quick(mario, "login col")).containsExactly("WEB-1");
        assertThat(quick(mario, "caffe")).containsExactly("ODT-2");
        assertThat(quick(luisa, "log")).containsExactly("ODT-1");
        assertThat(quick(ugo, "login")).containsExactly("ODT-1");
        assertThat(quick(mario, " ")).isEmpty();
        mvc.perform(as(get("/api/search/quick").param("q", "coupon"), mario))
                .andExpect(jsonPath("$[0].summary").value("Checkout with a coupon"))
                .andExpect(jsonPath("$[0].projectKey").value("ODT"))
                .andExpect(jsonPath("$[0].type").value("story"));
    }

    @Test
    void suggestionsFollowTheQuery() throws Exception {
        mvc.perform(as(get("/api/search/words").param("q", "stat").param("word", "stat"), mario))
                .andExpect(jsonPath("$[*].insert").value(org.hamcrest.Matchers.contains("status ")));
        mvc.perform(as(get("/api/search/words").param("q", "status ").param("word", ""), mario))
                .andExpect(jsonPath("$[*].label").value(org.hamcrest.Matchers.hasItems("=", "IN (", "IS EMPTY")));
        mvc.perform(as(get("/api/search/words").param("q", "status = ").param("word", ""), mario))
                .andExpect(jsonPath("$[*].insert").value(org.hamcrest.Matchers.contains("todo ", "in_progress ", "done ")));
        mvc.perform(as(get("/api/search/words").param("q", "type = bug ").param("word", ""), mario))
                .andExpect(jsonPath("$[*].label").value(org.hamcrest.Matchers.contains("AND", "OR", "ORDER BY")));
        mvc.perform(as(get("/api/search/words").param("q", "labels IN (fr").param("word", "fr"), mario))
                .andExpect(jsonPath("$[*].insert").value(org.hamcrest.Matchers.contains("frontend ")));
        mvc.perform(as(get("/api/search/words").param("q", "project=").param("word", "project="), luisa))
                .andExpect(jsonPath("$[*].insert").value(org.hamcrest.Matchers.contains("project=ODT ")));
    }

    /** A status of the category In progress in the workflow of the project, with a name, or with none when null. */
    private void addStatus(String project, String code, String name) throws Exception {
        mvc.perform(as(post("/api/projects/" + project + "/workflow/statuses"), mario).content("{\"code\":\"" + code
                        + "\",\"category\":\"in_progress\"" + (name == null ? "" : ",\"name\":" + json(name)) + "}"))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/projects/" + project + "/workflow/transitions"), mario)
                .content("{\"code\":\"to_" + code + "\",\"to\":\"" + code + "\"}")).andExpect(status().isCreated());
    }

    private int workflowVersion(String project) throws Exception {
        return JsonPath.read(mvc.perform(as(get("/api/projects/" + project + "/workflow/statuses"), mario)).andReturn()
                .getResponse().getContentAsString(), "$[0].version");
    }

    /** Runs a transition of the issue and waits until the index has its new status. */
    private void move(String key, String transition, String to) throws Exception {
        int version = JsonPath.read(mvc.perform(as(get("/api/issues/" + key), mario)).andReturn().getResponse()
                .getContentAsString(), "$.version");
        mvc.perform(as(post("/api/issues/" + key + "/transitions"), mario).content("{\"transition\":\"" + transition
                + "\",\"version\":" + version + "}")).andExpect(status().isOk());
        await(() -> to.equals(jdbc.queryForObject(
                "SELECT status FROM odt_search.issue_doc WHERE tenant_id = 'ALPHA' AND issue_key = ?", String.class, key)));
    }

    /**
     * ODT calls in_review «In review». WEB calls qa so, and in_review «Waiting for an answer»; its in_progress is «Doing».
     * ODT-1 and WEB-2 are in in_review, WEB-1 in qa, WEB-3 in in_progress, ODT-2 and ODT-3 in todo.
     */
    private void namedStatuses() throws Exception {
        addStatus("ODT", "in_review", "In review");
        addStatus("WEB", "qa", "In review");
        addStatus("WEB", "in_review", "Waiting for an answer");
        mvc.perform(as(put("/api/projects/WEB/workflow/statuses/in_progress"), mario)
                .content("{\"name\":\"Doing\",\"version\":" + workflowVersion("WEB") + "}")).andExpect(status().isOk());
        issue(mario, "WEB", "{\"summary\":\"Second\"}");
        issue(mario, "WEB", "{\"summary\":\"Third\"}");
        await(() -> docs() == 7);
        move("ODT-1", "to_in_review", "in_review");
        move("WEB-1", "to_qa", "qa");
        move("WEB-2", "to_in_review", "in_review");
        move("WEB-3", "start", "in_progress");
    }

    @Test
    void aStatusIsFoundByTheNamesOfTheProjectsTheUserSees() throws Exception {
        namedStatuses();
        // One name for two codes: also WEB-2, whose status has one of the two codes and another name (the guide says it).
        assertThat(keys(mario, "status = \"In review\" ORDER BY key")).containsExactly("ODT-1", "WEB-1", "WEB-2");
        assertThat(keys(mario, "status = \"in REVIEW\" ORDER BY key")).containsExactly("ODT-1", "WEB-1", "WEB-2");
        assertThat(keys(mario, "status != \"In review\" ORDER BY key")).containsExactly("ODT-2", "ODT-3", "WEB-3");
        assertThat(keys(mario, "status IN (\"In review\", in_progress) ORDER BY key"))
                .containsExactly("ODT-1", "WEB-1", "WEB-2", "WEB-3");
        assertThat(keys(mario, "status NOT IN (\"In review\", in_progress) ORDER BY key")).containsExactly("ODT-2", "ODT-3");
        assertThat(keys(mario, "status = qa")).containsExactly("WEB-1");
        // A built-in name works also where the project gives the status another one.
        assertThat(keys(mario, "status = \"In progress\"")).containsExactly("WEB-3");
        assertThat(keys(mario, "status = \"in corso\"")).containsExactly("WEB-3");
        assertThat(keys(mario, "status = doing")).containsExactly("WEB-3");
        mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"status = nothing_like_it\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void theNamesOfAProjectNotSeenChangeNothing() throws Exception {
        namedStatuses();
        // ODT-1 is in in_review, which WEB calls «Waiting for an answer»: who sees WEB finds it so, luisa does not.
        assertThat(keys(mario, "status = \"Waiting for an answer\" ORDER BY key")).containsExactly("ODT-1", "WEB-2");
        assertThat(keys(luisa, "status = \"In review\"")).containsExactly("ODT-1");
        // The answer to the check is the one of a word that nobody uses.
        for (String word : List.of("Waiting for an answer", "Doing", "qa", "Nobody calls it so")) {
            mvc.perform(as(get("/api/search/check").param("q", "status = \"" + word + "\""), luisa))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.valid").value(false))
                    .andExpect(jsonPath("$.params.reason").value("No status is called '" + word + "'"));
        }
        mvc.perform(as(get("/api/search/words").param("q", "status = ").param("word", ""), luisa).header("Accept-Language", "en"))
                .andExpect(jsonPath("$[*].insert").value(contains("todo ", "in_progress ", "done ", "in_review ")))
                .andExpect(jsonPath("$[*].label").value(contains("To do", "In progress", "Done", "In review")));
        for (String word : List.of("wait", "doing", "qa")) {
            mvc.perform(as(get("/api/search/words").param("q", "status = " + word).param("word", word), luisa))
                    .andExpect(jsonPath("$.length()").value(0));
        }
        // A code wins over a name, but not the code of a project that the user does not see: it would tell that it exists.
        mvc.perform(as(put("/api/projects/ODT/workflow/statuses/in_review"), mario)
                .content("{\"name\":\"QA\",\"version\":" + workflowVersion("ODT") + "}")).andExpect(status().isOk());
        assertThat(keys(luisa, "status = qa")).containsExactly("ODT-1");
        assertThat(keys(mario, "status = qa")).containsExactly("WEB-1");
    }

    @Test
    void suggestionsOfStatusesShowTheNameAndWriteTheCode() throws Exception {
        namedStatuses();
        mvc.perform(as(get("/api/search/words").param("q", "status = ").param("word", ""), mario).header("Accept-Language", "it"))
                .andExpect(jsonPath("$[*].insert").value(contains("todo ", "in_progress ", "done ", "in_review ", "qa ")))
                // One suggestion for a code, with the names of the projects that call it differently.
                .andExpect(jsonPath("$[*].label").value(contains("Da fare", "In corso / Doing", "Fatta",
                        "In review / Waiting for an answer", "In review")))
                .andExpect(jsonPath("$[*].example").value(contains("todo", "in_progress", "done", "in_review", "qa")));
        // By the name or by the code, also with the operator glued to the word.
        mvc.perform(as(get("/api/search/words").param("q", "status = ans").param("word", "ans"), mario))
                .andExpect(jsonPath("$[*].insert").value(contains("in_review ")))
                .andExpect(jsonPath("$[*].label").value(contains("Waiting for an answer")));
        mvc.perform(as(get("/api/search/words").param("q", "status IN (in_r").param("word", "in_r"), luisa))
                .andExpect(jsonPath("$[*].label").value(contains("In review")));
        mvc.perform(as(get("/api/search/words").param("q", "status=REV").param("word", "status=REV"), luisa))
                .andExpect(jsonPath("$[*].insert").value(contains("status=in_review ")))
                .andExpect(jsonPath("$[*].label").value(contains("In review")));
        // After a quote: the first word is replaced with the code, the ones after a space with the rest of the name.
        words("status = \"wait", "\"wait", "in_review ");
        words("status=\"wait", "status=\"wait", "status=in_review ");
        words("status = \"waiting for a", "a", "an answer\" ");
        words("status = \"Waiting ", "", "for an answer\" ");
        words("status IN (todo, \"in r", "r", "review\" ");
        words("status = \"in r\" AND status = \"waiting f", "f", "for an answer\" ");
        words("status = \"nothing f", "f");
        words("summary ~ \"waiting f", "f");
        words("\"waiting f", "f");
        // Without a name the code is the label, and is not said twice.
        addStatus("ODT", "blocked", null);
        mvc.perform(as(get("/api/search/words").param("q", "status = blo").param("word", "blo"), luisa))
                .andExpect(jsonPath("$[*].label").value(contains("blocked")))
                .andExpect(jsonPath("$[0].example").value(nullValue()));
    }

    /** What mario is suggested to insert for the word, in this order. */
    private void words(String query, String word, String... inserts) throws Exception {
        String answer = mvc.perform(as(get("/api/search/words").param("q", query).param("word", word), mario))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<String>>read(answer, "$[*].insert")).as(query).containsExactly(inserts);
    }

    @Test
    void theRowsSayWhatToShowForTheStatusInTheirProject() throws Exception {
        namedStatuses();
        mvc.perform(as(post("/api/search"), mario).header("Accept-Language", "it")
                        .content("{\"query\":\"ORDER BY key\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].status").value(contains("in_review", "todo", "todo", "qa", "in_review",
                        "in_progress")))
                .andExpect(jsonPath("$.items[*].statusLabel").value(contains("In review", "Da fare", "Da fare", "In review",
                        "Waiting for an answer", "Doing")))
                .andExpect(jsonPath("$.items[*].category").value(contains("in_progress", "todo", "todo", "in_progress",
                        "in_progress", "in_progress")));
    }

    @Test
    void theRowsSayThatTheirParentIsArchived() throws Exception {
        issue(mario, "ODT", "{\"summary\":\"Sign in\",\"type\":\"epic\"}");
        issue(mario, "ODT", "{\"summary\":\"Payments\",\"type\":\"epic\"}");
        issue(mario, "ODT", "{\"summary\":\"Password\",\"type\":\"story\",\"parent\":\"ODT-4\"}");
        issue(mario, "ODT", "{\"summary\":\"Card\",\"type\":\"story\",\"parent\":\"ODT-5\"}");
        await(() -> docs() == 9);
        labels(mario, "en", null, "ODT-4", "ODT-5");
        archive("ODT-4");
        labels(mario, "en", null, "ODT-4 (Archived)", "ODT-5");
        labels(mario, "it", null, "ODT-4 (Archiviata)", "ODT-5");
        labels(luisa, "en", null, "ODT-4 (Archived)", "ODT-5");
        // The key alone in the field of the filters and of the groups, and to who does not see the parent (ADR-34).
        assertThat(keys(mario, "parent = ODT-4")).containsExactly("ODT-6");
        mvc.perform(as(post("/api/projects/ODT/security-levels"), mario)
                .content("{\"name\":\"Staff\",\"members\":\"role:admin\"}")).andExpect(status().isCreated());
        restore("ODT-4");
        int version = JsonPath.read(mvc.perform(as(get("/api/issues/ODT-4"), mario)).andReturn().getResponse()
                .getContentAsString(), "$.version");
        mvc.perform(as(patch("/api/issues/ODT-4"), mario)
                .content("{\"securityLevel\":\"Staff\",\"version\":" + version + "}")).andExpect(status().isOk());
        await(() -> jdbc.queryForObject("SELECT security_level_id IS NOT NULL FROM odt_search.issue_doc"
                + " WHERE tenant_id = 'ALPHA' AND issue_key = 'ODT-4'", Boolean.class));
        archive("ODT-4");
        labels(luisa, "en", null, "ODT-4", "ODT-5");
        labels(mario, "en", null, "ODT-4 (Archived)", "ODT-5");
    }

    /** What the backlog shows for the parent of ODT-1, ODT-6 and ODT-7, whose keys are the same in every language. */
    private void labels(SessionAuthentication who, String language, String... expected) throws Exception {
        String body = mvc.perform(as(post("/api/search"), who).header("Accept-Language", language).content(
                        "{\"query\":\"key IN (ODT-1, ODT-6, ODT-7) ORDER BY key\",\"activeOnly\":true}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<String>>read(body, "$.items[*].parentLabel")).containsExactly(expected);
        assertThat(JsonPath.<List<String>>read(body, "$.items[*].parent")).containsExactly(null, "ODT-4", "ODT-5");
    }

    private void restore(String key) throws Exception {
        int version = JsonPath.read(mvc.perform(as(get("/api/issues/" + key), mario)).andReturn().getResponse()
                .getContentAsString(), "$.version");
        mvc.perform(as(post("/api/issues/" + key + "/restore"), mario).content("{\"version\":" + version + "}"))
                .andExpect(status().isOk());
        await(() -> !jdbc.queryForObject("SELECT archived FROM odt_search.issue_doc WHERE tenant_id = 'ALPHA'"
                + " AND issue_key = ?", Boolean.class, key));
    }

    /** How many times the statuses and their names are read while the request runs. */
    private List<Long> reads(MockHttpServletRequestBuilder request) throws Exception {
        // The listeners of the changes made before read the statuses too, on other threads.
        TestInfrastructure.awaitListeners(jdbc);
        Statistics statistics = entities.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        statistics.setStatisticsEnabled(true);
        try {
            mvc.perform(request).andExpect(status().isOk());
            return Stream.of("StatusEntity", "StatusNameEntity").map(entity -> Arrays.stream(statistics.getQueries())
                    .filter(q -> q.contains(entity))
                    .mapToLong(q -> statistics.getQueryStatistics(q).getExecutionCount()).sum()).toList();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    @Test
    void theStatusesAreReadOnceAndOnlyForAQueryThatNamesOne() throws Exception {
        assertThat(reads(as(get("/api/search/check").param("q", "type = bug AND category != done AND status IS EMPTY"), mario)))
                .containsExactly(0L, 0L);
        assertThat(reads(as(get("/api/search/check").param("q", "status = todo OR status IN (\"In review\", done)"), mario)))
                .containsExactly(1L, 1L);
        assertThat(reads(as(get("/api/search/words").param("q", "status = ").param("word", ""), mario)))
                .containsExactly(1L, 1L);
        // The names for the rows, once for the page.
        assertThat(reads(as(post("/api/search"), mario).content("{\"query\":\"type = bug\"}"))).containsExactly(0L, 1L);
    }

    /** How many statements the search of mario sends through the entities. */
    private long statements() throws Exception {
        TestInfrastructure.awaitListeners(jdbc);
        Statistics statistics = entities.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        statistics.setStatisticsEnabled(true);
        try {
            mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"ORDER BY key\"}")).andExpect(status().isOk());
            return statistics.getPrepareStatementCount();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    @Test
    void aSearchSendsAsManyQueriesForManyProjectsAsForFew() throws Exception {
        statements();
        long few = statements();
        for (String key : List.of("APP", "LAB", "OPS")) {
            mvc.perform(as(post("/api/projects"), mario).content("{\"key\":\"" + key + "\",\"name\":\"" + key + "\"}"))
                    .andExpect(status().isCreated());
            issue(mario, key, "{\"summary\":\"One\"}");
        }
        await(() -> docs() == 8);
        // The permission scheme of a project is read once, then kept.
        statements();
        assertThat(statements()).isEqualTo(few);
    }

    @Test
    void savedFiltersArePrivateOrShared() throws Exception {
        String own = mvc.perform(as(post("/api/filters"), luisa).content("""
                        {"name":"My bugs","query":"type = bug AND assignee = currentUser()","onDashboard":true}"""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$._perm.edit").value(true))
                .andReturn().getResponse().getContentAsString();
        mvc.perform(as(post("/api/filters"), mario).content("""
                        {"name":"All bugs","query":"type = bug","shared":true}""")).andExpect(status().isCreated());
        String marioPrivate = mvc.perform(as(post("/api/filters"), mario).content("""
                        {"name":"Mine","query":"reporter = currentUser()"}"""))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        mvc.perform(as(post("/api/filters"), mario).content("{\"name\":\"Wrong\",\"query\":\"type = \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.position").value(8));
        mvc.perform(as(get("/api/filters"), luisa))
                .andExpect(jsonPath("$[*].name").value(org.hamcrest.Matchers.contains("All bugs", "My bugs")))
                .andExpect(jsonPath("$[0]._perm.edit").value(false));
        mvc.perform(as(get("/api/filters"), ugo)).andExpect(jsonPath("$.length()").value(0));
        // Someone else's filter, even shared, is not found for a change.
        String marioId = JsonPath.read(marioPrivate, "$.id");
        mvc.perform(as(delete("/api/filters/" + marioId), luisa)).andExpect(status().isNotFound());
        String id = JsonPath.read(own, "$.id");
        mvc.perform(as(put("/api/filters/" + id), luisa).content("""
                        {"name":"My open bugs","query":"type = bug AND category != done","onDashboard":false,"version":0}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));
        mvc.perform(as(put("/api/filters/" + id), luisa).content("""
                        {"name":"Again","query":"type = bug","version":0}"""))
                .andExpect(status().isPreconditionFailed());
        mvc.perform(as(delete("/api/filters/" + id), luisa)).andExpect(status().isNoContent());
    }

    @Test
    void onlyTheAdminOfTheTenantRebuildsTheIndex() throws Exception {
        jdbc.execute("DELETE FROM odt_search.issue_doc WHERE project_key = 'WEB'");
        mvc.perform(as(post("/api/search/reindex"), luisa)).andExpect(status().isForbidden());
        SessionAuthentication admin = session("mario", "ALPHA", List.of("odt.project.browse", "odt.project.admin"));
        mvc.perform(as(post("/api/search/reindex"), admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.issues").value(4));
        assertThat(docs()).isEqualTo(5);
    }
}
