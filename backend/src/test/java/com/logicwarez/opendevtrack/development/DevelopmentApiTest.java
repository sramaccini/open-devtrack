/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.development;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.logicwarez.authz.session.SessionAuthentication;
import com.logicwarez.authz.session.SessionContext;
import com.logicwarez.opendevtrack.TestInfrastructure;
import com.logicwarez.opendevtrack.access.ArchivePermission;
import com.logicwarez.opendevtrack.access.PermissionSchemes;
import com.logicwarez.opendevtrack.platform.SecretBox;
import jakarta.servlet.Filter;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Development panel (ADR-35): repositories connected by their webhooks, with short payloads of GitHub, GitLab
 * and Gitea written by hand in {@code development/}, and the deliveries recorded from each host in
 * {@code development/recorded/}. Users of {@code project/users.sql}: mario admin of ODT, luisa developer.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@Sql("/project/users.sql")
class DevelopmentApiTest {
    private static final String ORIGIN = "http://localhost:8090";
    private static final List<String> MEMBER = List.of("odt.project.browse", "odt.user.browse");
    private static final List<String> CREATOR = List.of("odt.project.browse", "odt.user.browse", "odt.project.create");
    private static final String CONNECTIONS = "/api/projects/ODT/connections";

    @Autowired
    WebApplicationContext context;

    @Autowired
    @Qualifier("springSecurityFilterChain")
    Filter security;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    SecretBox secrets;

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

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        TestInfrastructure.awaitListeners(jdbc);
        jdbc.execute("TRUNCATE odt_project.project, odt_access.project_member, odt_issue.issue, "
                + "odt_development.connection, odt_development.branch, odt_development.commit, "
                + "odt_development.pull_request, odt_audit.admin_event CASCADE");
        mvc.perform(as(post("/api/projects"), mario).content("{\"key\":\"ODT\",\"name\":\"OpenDevTrack\"}"))
                .andExpect(status().isCreated());
        mvc.perform(as(post("/api/projects/ODT/members"), mario).content("{\"username\":\"luisa\",\"role\":\"developer\"}"))
                .andExpect(status().isOk());
        for (String summary : List.of("The menu does not open", "Export the issues", "The title of the page")) {
            mvc.perform(as(post("/api/projects/ODT/issues"), luisa)
                    .content("{\"type\":\"task\",\"summary\":\"" + summary + "\"}")).andExpect(status().isCreated());
        }
    }

    private record Created(String id, String secret, String hookUrl) {
    }

    private Created connect(String provider, String repository) throws Exception {
        String body = mvc.perform(as(post(CONNECTIONS), mario)
                        .content("{\"provider\":\"" + provider + "\",\"repositoryUrl\":\"" + repository + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return new Created(JsonPath.read(body, "$.id"), JsonPath.read(body, "$.secret"), JsonPath.read(body, "$.hookUrl"));
    }

    private static byte[] recorded(String name) throws IOException {
        try (InputStream in = DevelopmentApiTest.class.getResourceAsStream("/development/" + name)) {
            return in.readAllBytes();
        }
    }

    /** A webhook as the host sends it: no session, no CSRF token, no Origin. */
    private static MockHttpServletRequestBuilder hook(String id, byte[] body) {
        return post("/api/hooks/development/" + id).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private String panel(String key, SessionAuthentication who) throws Exception {
        return mvc.perform(as(get("/api/issues/" + key + "/development"), who)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private List<String> found(String query) throws Exception {
        String body = mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"" + query + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.items[*].key");
    }

    private static void await(BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 200 && !done.getAsBoolean(); i++) {
            Thread.sleep(50);
        }
        assertThat(done.getAsBoolean()).isTrue();
    }

    private boolean finds(String query, List<String> keys) {
        try {
            return found(query).equals(keys);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void theAdminsConnectRepositoriesAndSeeTheSecretOnce() throws Exception {
        Created github = connect("github", "https://github.com/acme/shop/");
        assertThat(github.secret()).hasSize(64);
        assertThat(github.hookUrl()).endsWith("/api/hooks/development/" + github.id());
        mvc.perform(as(get(CONNECTIONS), mario)).andExpect(jsonPath("$[0].repositoryUrl").value("https://github.com/acme/shop"))
                .andExpect(jsonPath("$[0].provider").value("github"))
                .andExpect(jsonPath("$[0].secret").doesNotExist());
        // sealed in the database, never in clear
        assertThat(jdbc.queryForObject("SELECT secret FROM odt_development.connection", String.class))
                .isNotEqualTo(github.secret());
        mvc.perform(as(get(CONNECTIONS), luisa)).andExpect(status().isForbidden());
        mvc.perform(as(post(CONNECTIONS), luisa).content("{\"provider\":\"github\",\"repositoryUrl\":\"https://github.com/a/b\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(as(post(CONNECTIONS), mario).content("{\"provider\":\"bitbucket\",\"repositoryUrl\":\"https://x.org/a\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(post(CONNECTIONS), mario).content("{\"provider\":\"github\",\"repositoryUrl\":\"javascript:alert(1)\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(post(CONNECTIONS), mario).content("{\"provider\":\"github\",\"repositoryUrl\":\"https://GITHUB.com/acme/shop\"}"))
                .andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_audit.admin_event WHERE action = 'development.connected'",
                Integer.class)).isEqualTo(1);
        // the panel says there is a connection, and the branch to create
        String empty = panel("ODT-1", luisa);
        assertThat((Boolean) JsonPath.read(empty, "$.connected")).isTrue();
        assertThat((String) JsonPath.read(empty, "$.branchName")).isEqualTo("ODT-1-the-menu-does-not-open");
        assertThat((String) JsonPath.read(empty, "$.checkout")).isEqualTo("git checkout -b ODT-1-the-menu-does-not-open");
    }

    @Test
    void aGithubPushAndPullRequestReachTheIssueTheyName() throws Exception {
        Created github = connect("github", "https://github.com/acme/shop");
        byte[] push = recorded("github-push.json");
        // not signed, or signed with another secret: refused and nothing kept
        mvc.perform(hook(github.id(), push).header("X-GitHub-Event", "push")).andExpect(status().isUnauthorized());
        mvc.perform(hook(github.id(), push).header("X-GitHub-Event", "push")
                .header("X-Hub-Signature-256", "sha256=" + HostEvents.hmac("another", push))).andExpect(status().isUnauthorized());
        mvc.perform(hook("6f1c1f9e-0000-4000-8000-000000000000", push).header("X-GitHub-Event", "push"))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM odt_development.commit", Integer.class)).isZero();

        mvc.perform(hook(github.id(), push).header("X-GitHub-Event", "push")
                .header("X-Hub-Signature-256", "sha256=" + HostEvents.hmac(github.secret(), push)))
                .andExpect(status().isAccepted());
        String panel = panel("ODT-1", luisa);
        assertThat((Integer) JsonPath.read(panel, "$.branchCount")).isEqualTo(1);
        assertThat((Integer) JsonPath.read(panel, "$.commitCount")).isEqualTo(2);
        assertThat((String) JsonPath.read(panel, "$.branches[0].name")).isEqualTo("ODT-1-the-menu-does-not-open");
        assertThat((String) JsonPath.read(panel, "$.branches[0].url"))
                .isEqualTo("https://github.com/acme/shop/tree/ODT-1-the-menu-does-not-open");
        assertThat((String) JsonPath.read(panel, "$.commits[1].message")).isEqualTo("ODT-1 open the menu on click");
        assertThat((String) JsonPath.read(panel, "$.commits[1].shortSha")).isEqualTo("a1b2c3d");
        assertThat((String) JsonPath.read(panel, "$.commits[1].author")).isEqualTo("Luisa Verdi");
        // the second commit names WEB-3, a key of another project, but is on the branch of ODT-1: it belongs to ODT-1,
        // and its link, which leaves the host of the repository, is dropped
        assertThat((String) JsonPath.read(panel, "$.commits[0].sha")).startsWith("b1b2");
        assertThat((Object) JsonPath.read(panel, "$.commits[0].url")).isNull();
        await(() -> finds("development = commit", List.of("ODT-1")));
        assertThat(found("development = branch")).containsExactly("ODT-1");
        assertThat(found("development IS EMPTY ORDER BY key")).containsExactly("ODT-2", "ODT-3");

        byte[] pull = recorded("github-pull-request.json");
        mvc.perform(hook(github.id(), pull).header("X-GitHub-Event", "pull_request")
                .header("X-Hub-Signature-256", "sha256=" + HostEvents.hmac(github.secret(), pull)))
                .andExpect(status().isAccepted());
        panel = panel("ODT-1", luisa);
        assertThat((Integer) JsonPath.read(panel, "$.pullRequestCount")).isEqualTo(1);
        assertThat((String) JsonPath.read(panel, "$.pullRequests[0].state")).isEqualTo("open");
        assertThat((String) JsonPath.read(panel, "$.pullRequests[0].url")).isEqualTo("https://github.com/acme/shop/pull/7");
        await(() -> finds("development = pr-open", List.of("ODT-1")));
        String row = mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"key = ODT-1\"}"))
                .andReturn().getResponse().getContentAsString();
        assertThat((String) JsonPath.read(row, "$.items[0].development")).isEqualTo("pr-open");

        // an event the panel does not read is accepted and dropped
        byte[] star = "{\"action\":\"started\"}".getBytes();
        mvc.perform(hook(github.id(), star).header("X-GitHub-Event", "watch")
                .header("X-Hub-Signature-256", "sha256=" + HostEvents.hmac(github.secret(), star)))
                .andExpect(status().isAccepted());
        mvc.perform(as(post("/api/search"), mario).content("{\"query\":\"development = merged\"}"))
                .andExpect(status().isBadRequest());
        // the default content type of GitHub, a form: refused, so that the host shows the delivery as failed
        byte[] form = ("payload=" + URLEncoder.encode(new String(push, StandardCharsets.UTF_8),
                StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
        mvc.perform(post("/api/hooks/development/" + github.id()).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content(form).header("X-GitHub-Event", "push")
                        .header("X-Hub-Signature-256", "sha256=" + HostEvents.hmac(github.secret(), form)))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.title").value("The webhook must send application/json: set its content type on the host"));
    }

    @Test
    void anArchivedIssueGoesOnBeingToldByTheRepository() throws Exception {
        Created github = connect("github", "https://github.com/acme/shop");
        String issue = "/api/issues/ODT-1";
        // Given by this test only: no role holds it yet.
        ArchivePermission.give(schemes, jdbc, "ALPHA");
        try {
            mvc.perform(as(post(issue + "/archive"), mario).content("{\"version\":0}")).andExpect(status().isOk());
            String before = jdbc.queryForObject("SELECT to_jsonb(i)::text FROM odt_issue.issue i WHERE number = 1",
                    String.class);

            byte[] push = recorded("github-push.json");
            mvc.perform(hook(github.id(), push).header("X-GitHub-Event", "push")
                    .header("X-Hub-Signature-256", "sha256=" + HostEvents.hmac(github.secret(), push)))
                    .andExpect(status().isAccepted());
            TestInfrastructure.awaitListeners(jdbc);

            String panel = panel("ODT-1", luisa);
            assertThat((Integer) JsonPath.read(panel, "$.branchCount")).isEqualTo(1);
            assertThat((Integer) JsonPath.read(panel, "$.commitCount")).isEqualTo(2);
            // The status, the version and every other column of the issue are as they were
            assertThat(jdbc.queryForObject("SELECT to_jsonb(i)::text FROM odt_issue.issue i WHERE number = 1",
                    String.class)).isEqualTo(before);
            mvc.perform(as(get(issue), luisa)).andExpect(jsonPath("$.status").value("todo"))
                    .andExpect(jsonPath("$.archived").value(true));
        } finally {
            ArchivePermission.take(schemes, jdbc);
        }
    }

    @Test
    void aLateEventDoesNotTakeAPullRequestBack() throws Exception {
        Created github = connect("github", "https://github.com/acme/shop");
        byte[] opened = recorded("github-pull-request.json");
        byte[] merged = new String(opened, StandardCharsets.UTF_8).replace("\"merged\": false", "\"merged\": true")
                .replace("\"state\": \"open\"", "\"state\": \"closed\"")
                .replace("2026-11-20T11:00:00Z", "2026-11-20T12:00:00Z").getBytes(StandardCharsets.UTF_8);
        // merged first, then the older «opened» delivered late: the pull request stays merged
        for (byte[] event : List.of(merged, opened)) {
            mvc.perform(hook(github.id(), event).header("X-GitHub-Event", "pull_request")
                    .header("X-Hub-Signature-256", "sha256=" + HostEvents.hmac(github.secret(), event)))
                    .andExpect(status().isAccepted());
        }
        assertThat((String) JsonPath.read(panel("ODT-1", luisa), "$.pullRequests[0].state")).isEqualTo("merged");
    }

    @Test
    void gitlabAndGiteaSignTheirOwnWay() throws Exception {
        Created gitlab = connect("gitlab", "https://gitlab.example.com/acme/shop");
        Created gitea = connect("gitea", "https://git.example.net/acme/shop");
        byte[] push = recorded("gitlab-push.json");
        mvc.perform(hook(gitlab.id(), push).header("X-Gitlab-Event", "Push Hook").header("X-Gitlab-Token", "wrong"))
                .andExpect(status().isUnauthorized());
        mvc.perform(hook(gitlab.id(), push).header("X-Gitlab-Event", "Push Hook").header("X-Gitlab-Token", gitlab.secret()))
                .andExpect(status().isAccepted());
        byte[] merge = recorded("gitlab-merge-request.json");
        mvc.perform(hook(gitlab.id(), merge).header("X-Gitlab-Event", "Merge Request Hook")
                .header("X-Gitlab-Token", gitlab.secret())).andExpect(status().isAccepted());
        String panel = panel("ODT-2", luisa);
        assertThat((String) JsonPath.read(panel, "$.branches[0].url"))
                .isEqualTo("https://gitlab.example.com/acme/shop/-/tree/feature/ODT-2");
        assertThat((Integer) JsonPath.read(panel, "$.commitCount")).isEqualTo(1);
        assertThat((String) JsonPath.read(panel, "$.pullRequests[0].state")).isEqualTo("merged");

        byte[] giteaPush = recorded("gitea-push.json");
        mvc.perform(hook(gitea.id(), giteaPush).header("X-Gitea-Event", "push")
                .header("X-Gitea-Signature", HostEvents.hmac("wrong", giteaPush))).andExpect(status().isUnauthorized());
        mvc.perform(hook(gitea.id(), giteaPush).header("X-Gitea-Event", "push")
                .header("X-Gitea-Signature", HostEvents.hmac(gitea.secret(), giteaPush))).andExpect(status().isAccepted());
        panel = panel("ODT-3", luisa);
        assertThat((Integer) JsonPath.read(panel, "$.commitCount")).isEqualTo(1);
        // main names no issue: no branch
        assertThat((Integer) JsonPath.read(panel, "$.branchCount")).isZero();
        await(() -> finds("development = pr-merged", List.of("ODT-2")));

        // disconnected: its branches, commits and pull requests go, and the search follows
        mvc.perform(as(delete(CONNECTIONS + "/" + gitlab.id()), luisa)).andExpect(status().isForbidden());
        mvc.perform(as(delete(CONNECTIONS + "/" + gitlab.id()), mario)).andExpect(status().isNoContent());
        assertThat((Integer) JsonPath.read(panel("ODT-2", luisa), "$.commitCount")).isZero();
        await(() -> finds("development IS NOT EMPTY", List.of("ODT-3")));
        mvc.perform(hook(gitlab.id(), push).header("X-Gitlab-Event", "Push Hook").header("X-Gitlab-Token", gitlab.secret()))
                .andExpect(status().isNotFound());
    }

    /** The events of {@code development/recorded/<host>/}, in the order of their names, as the host sent them. */
    private Resource[] deliveries(String host) throws IOException {
        Resource[] all = new PathMatchingResourcePatternResolver()
                .getResources("classpath:development/recorded/" + host + "/*.json");
        return Arrays.stream(all).filter(r -> !r.getFilename().endsWith(".headers.json"))
                .sorted(Comparator.comparing(Resource::getFilename)).toArray(Resource[]::new);
    }

    /**
     * Gitea 1.24, Forgejo 11 and GitLab 18.5, recorded from their containers (a branch {@code odt-1_the-menu} with a
     * commit naming ODT-1 in its body, a pull or merge request opened, pushed to, renamed without the key and merged,
     * the branch deleted): replayed with the headers and the signatures they sent, under the secret they were recorded
     * with.
     */
    @Test
    void theEventsRecordedFromGiteaForgejoAndGitlabReachTheIssue() throws Exception {
        Map<String, String[]> hosts = Map.of(
                "gitea", new String[] {"gitea", "http://localhost:39300/recorder/shop", "/recorder/shop/pulls/1"},
                "forgejo", new String[] {"gitea", "http://localhost:39301/recorder/shop", "/recorder/shop/pulls/1"},
                "gitlab", new String[] {"gitlab", "http://localhost:39302/root/menu", "/root/menu/-/merge_requests/1"});
        for (String host : List.of("gitea", "forgejo", "gitlab")) {
            jdbc.execute("TRUNCATE odt_development.connection CASCADE");
            Created c = connect(hosts.get(host)[0], hosts.get(host)[1]);
            jdbc.update("UPDATE odt_development.connection SET secret = ? WHERE id = ?::uuid",
                    secrets.seal("recorded-secret"), c.id());
            for (Resource event : deliveries(host)) {
                byte[] body = event.getContentAsByteArray();
                String name = event.getFilename().replace(".json", ".headers.json");
                Map<String, String> headers = JsonMapper.builder().build().readValue(
                        recorded("recorded/" + host + "/" + name), new TypeReference<Map<String, String>>() { });
                MockHttpServletRequestBuilder request = hook(c.id(), body);
                headers.forEach(request::header);
                mvc.perform(request).andExpect(status().isAccepted());
            }
            String panel = panel("ODT-1", luisa);
            assertThat((Integer) JsonPath.read(panel, "$.branchCount")).as(host).isZero();
            assertThat((Boolean) JsonPath.read(panel, "$.branches[0].deleted")).as(host).isTrue();
            assertThat((List<String>) JsonPath.read(panel, "$.commits[*].message")).as(host)
                    .contains("Open the menu on click", "ODT-1 a second commit");
            assertThat((Integer) JsonPath.read(panel, "$.pullRequestCount")).as(host).isEqualTo(1);
            assertThat((String) JsonPath.read(panel, "$.pullRequests[0].state")).as(host).isEqualTo("merged");
            assertThat((String) JsonPath.read(panel, "$.pullRequests[0].title")).as(host).isEqualTo("Open the menu");
            assertThat((String) JsonPath.read(panel, "$.pullRequests[0].url")).as(host).endsWith(hosts.get(host)[2]);
        }
    }

    /**
     * GitHub, from the examples of its deliveries published by Octokit (@octokit/webhooks-examples 7.6.1, MIT): a push
     * and the same pull request opened, synchronised, made a draft and closed. The examples name no key: one is put in
     * the commit and the title before signing.
     */
    @Test
    void theEventsOfGithubReachTheIssue() throws Exception {
        Created github = connect("github", "https://github.com/Codertocat/Hello-World");
        for (Resource event : deliveries("github")) {
            byte[] body = new String(event.getContentAsByteArray(), StandardCharsets.UTF_8)
                    .replace("\"Initial commit\"", "\"ODT-1 Initial commit\"")
                    .replace("\"Update the README with new information.\"", "\"ODT-1 Update the README\"")
                    .getBytes(StandardCharsets.UTF_8);
            String type = event.getFilename().replaceAll("^\\d+-|\\.json$", "");
            mvc.perform(hook(github.id(), body).header("X-GitHub-Event", type)
                    .header("X-Hub-Signature-256", "sha256=" + HostEvents.hmac(github.secret(), body)))
                    .andExpect(status().isAccepted());
        }
        String panel = panel("ODT-1", luisa);
        assertThat((String) JsonPath.read(panel, "$.commits[0].message")).isEqualTo("ODT-1 Initial commit");
        assertThat((String) JsonPath.read(panel, "$.commits[0].author")).isEqualTo("Codertocat");
        assertThat((Integer) JsonPath.read(panel, "$.pullRequestCount")).isEqualTo(1);
        assertThat((String) JsonPath.read(panel, "$.pullRequests[0].state")).isEqualTo("closed");
        assertThat((String) JsonPath.read(panel, "$.pullRequests[0].url"))
                .isEqualTo("https://github.com/Codertocat/Hello-World/pull/2");
    }

    @Test
    void theBranchNameIsTheKeyAndTheSummary() {
        assertThat(DevelopmentController.branchName("WEB-4", "Il menù non si apre!")).isEqualTo("WEB-4-il-menu-non-si-apre");
        assertThat(DevelopmentController.branchName("WEB-4", "  ")).isEqualTo("WEB-4");
        assertThat(DevelopmentController.branchName("WEB-4", "a very long summary that goes on and on past the sixty "
                + "characters of a branch")).hasSizeLessThanOrEqualTo(60).doesNotEndWith("-");
        assertThat(Developments.keys("ODT-1 and ODT-1, WEB-22; not-A-1 nor ab-3")).containsExactly("ODT-1", "WEB-22");
        assertThat(Developments.keys("ODT-1_fix, aODT-2, ODT-3x and ODT-44")).containsExactly("ODT-1", "ODT-3", "ODT-44");
        assertThat(Developments.keys(Developments.branch("feature/odt-5-fix"))).containsExactly("ODT-5");
    }

    @Test
    void aKeyCountsInTheWholeMessageAndInALowerCaseBranch() throws Exception {
        Created github = connect("github", "https://github.com/acme/shop");
        byte[] push = """
                {"ref": "refs/heads/odt-2_export", "deleted": false,
                 "repository": {"html_url": "https://github.com/acme/shop"},
                 "commits": [{"id": "c1c2c3d4e5f60718293a4b5c6d7e8f9012345678", "message": "Fix the title\\n\\nCloses ODT-3",
                              "timestamp": "2026-11-20T10:15:00+01:00", "author": {"name": "Luisa Verdi"}}]}"""
                .getBytes(StandardCharsets.UTF_8);
        mvc.perform(hook(github.id(), push).header("X-GitHub-Event", "push")
                .header("X-Hub-Signature-256", "sha256=" + HostEvents.hmac(github.secret(), push)))
                .andExpect(status().isAccepted());
        // the branch odt-2_export names ODT-2, and so does its commit; the body of the commit names ODT-3
        assertThat((Integer) JsonPath.read(panel("ODT-2", luisa), "$.branchCount")).isEqualTo(1);
        assertThat((Integer) JsonPath.read(panel("ODT-2", luisa), "$.commitCount")).isEqualTo(1);
        String three = panel("ODT-3", luisa);
        assertThat((Integer) JsonPath.read(three, "$.commitCount")).isEqualTo(1);
        assertThat((String) JsonPath.read(three, "$.commits[0].message")).isEqualTo("Fix the title");

        // a pull request whose title no longer names ODT-3 leaves it, and stays with ODT-1 of its branch
        byte[] pull = recorded("github-pull-request.json");
        byte[] named = new String(pull, StandardCharsets.UTF_8).replace("Open the menu on click", "ODT-3 and the menu")
                .getBytes(StandardCharsets.UTF_8);
        byte[] renamed = new String(pull, StandardCharsets.UTF_8).replace("2026-11-20T11:00:00Z", "2026-11-20T12:00:00Z")
                .getBytes(StandardCharsets.UTF_8);
        for (byte[] event : List.of(named, renamed)) {
            mvc.perform(hook(github.id(), event).header("X-GitHub-Event", "pull_request")
                    .header("X-Hub-Signature-256", "sha256=" + HostEvents.hmac(github.secret(), event)))
                    .andExpect(status().isAccepted());
            if (event == named) {
                assertThat((Integer) JsonPath.read(panel("ODT-3", luisa), "$.pullRequestCount")).isEqualTo(1);
            }
        }
        assertThat((Integer) JsonPath.read(panel("ODT-3", luisa), "$.pullRequestCount")).isZero();
        assertThat((Integer) JsonPath.read(panel("ODT-1", luisa), "$.pullRequestCount")).isEqualTo(1);
    }
}
