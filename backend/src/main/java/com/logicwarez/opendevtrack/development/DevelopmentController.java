/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.development;

import static com.logicwarez.opendevtrack.shared.ConfigurationChanged.values;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.logicwarez.opendevtrack.access.ProjectAccess;
import com.logicwarez.opendevtrack.development.HostEvents.Parsed;
import com.logicwarez.opendevtrack.issue.IssueRef;
import com.logicwarez.opendevtrack.issue.Issues;
import com.logicwarez.opendevtrack.platform.AdminLog;
import com.logicwarez.opendevtrack.platform.ApiDoc;
import com.logicwarez.opendevtrack.platform.CurrentUser;
import com.logicwarez.opendevtrack.platform.Problems;
import com.logicwarez.opendevtrack.platform.SecretBox;
import com.logicwarez.opendevtrack.project.ProjectRef;
import com.logicwarez.opendevtrack.project.Projects;
import com.logicwarez.opendevtrack.shared.ConfigurationChanged;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.text.Normalizer;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * The repositories connected to a project (ADR-35), for its admins; the Development panel of an issue, for its
 * members; and the endpoint the code hosts post their webhooks to, outside the session, checked by their signature.
 */
@RestController
class DevelopmentController {

    static final String HOOK = "/api/hooks/development/";
    static final int MAX_BODY = 1_000_000;
    static final int MAX_CONNECTIONS = 10;
    static final int MAX_HOOKS_A_MINUTE = 120;
    private static final int MAX_SHOWN = 20;
    private static final String NOT_FOUND = "Project not found";
    private static final String NOT_AN_ADMIN = "Only an admin of the project connects repositories";
    private static final String EDIT = "odt.project.edit";
    private static final Logger LOG = LoggerFactory.getLogger(DevelopmentController.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcClient jdbc;
    private final Developments developments;
    private final Projects projects;
    private final Issues issues;
    private final ProjectAccess access;
    private final CurrentUser user;
    private final AdminLog log;
    private final SecretBox secrets;
    private final JsonMapper json;
    private final String publicUrl;
    private final Map<UUID, long[]> minutes = new ConcurrentHashMap<>();

    DevelopmentController(JdbcClient jdbc, Developments developments, Projects projects, Issues issues,
                          ProjectAccess access, CurrentUser user, AdminLog log, SecretBox secrets, JsonMapper json,
                          @Value("${odt.public-url}") String publicUrl) {
        this.jdbc = jdbc;
        this.developments = developments;
        this.projects = projects;
        this.issues = issues;
        this.access = access;
        this.user = user;
        this.log = log;
        this.secrets = secrets;
        this.json = json;
        this.publicUrl = publicUrl.endsWith("/") ? publicUrl.substring(0, publicUrl.length() - 1) : publicUrl;
    }

    /** A connection; {@code secret} only in the answer that creates it, the one time it is shown. */
    record ConnectionView(UUID id, String provider, String repositoryUrl, String hookUrl, Instant createdAt,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String secret,
                          @JsonProperty("_perm") Map<String, Boolean> perm) {
    }

    record ConnectionRequest(String provider, String repositoryUrl) {
    }

    private record Connection(UUID id, String tenantId, UUID projectId, String provider, String repositoryUrl,
                              String secret, Instant createdAt) {
    }

    record BranchRow(String name, String url, boolean deleted) {
    }

    record CommitRow(String sha, String shortSha, String message, String author, String url, Instant at) {
    }

    record PullRequestRow(long number, String title, String state, String url, Instant updatedAt) {
    }

    /** The Development panel: what the repositories of the project say of the issue, newest first. */
    record Panel(boolean connected, String branchName, String checkout, int branchCount, int commitCount,
                 int pullRequestCount, List<BranchRow> branches, List<CommitRow> commits,
                 List<PullRequestRow> pullRequests) {
    }

    @ApiDoc(value = "The repositories connected to a project", answer = ConnectionView.class, list = true, project = EDIT)
    @GetMapping("/api/projects/{key}/connections")
    @Transactional(readOnly = true)
    ResponseEntity<?> list(@PathVariable String key) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!can(project.get())) {
            return Problems.forbidden(NOT_AN_ADMIN);
        }
        return ResponseEntity.ok(connections(project.get().id()).stream().map(c -> view(c, null)).toList());
    }

    @ApiDoc(value = "Connects a repository; the answer has the secret of its webhook, the only time it is shown",
            answer = ConnectionView.class, status = 201, project = EDIT)
    @PostMapping("/api/projects/{key}/connections")
    @Transactional
    ResponseEntity<?> create(@PathVariable String key, @RequestBody ConnectionRequest request) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!can(project.get())) {
            return Problems.forbidden(NOT_AN_ADMIN);
        }
        if (request.provider() == null || !HostEvents.PROVIDERS.contains(request.provider())) {
            return Problems.badRequest("The provider is github, gitlab or gitea");
        }
        String url = request.repositoryUrl() == null ? "" : request.repositoryUrl().strip();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        if (url.length() > 500 || !url.toLowerCase(Locale.ROOT).startsWith("https://") && !url.toLowerCase(Locale.ROOT)
                .startsWith("http://") || HostEvents.host(url).isEmpty()) {
            return Problems.badRequest("The repository is its web address, such as https://github.com/acme/shop");
        }
        List<Connection> existing = connections(project.get().id());
        if (existing.size() >= MAX_CONNECTIONS) {
            return Problems.conflict("A project connects at most " + MAX_CONNECTIONS + " repositories");
        }
        String repository = url;
        if (existing.stream().anyMatch(c -> c.repositoryUrl().equalsIgnoreCase(repository))) {
            return Problems.conflict("The repository is already connected to the project");
        }
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String secret = HexFormat.of().formatHex(random);
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        jdbc.sql("""
                INSERT INTO odt_development.connection (id, tenant_id, project_id, provider, repository_url, secret,
                                                        created_by, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(id, user.tenantId(), project.get().id(), request.provider(), repository, secrets.seal(secret),
                        user.username(), Timestamp.from(now)).update();
        log.project(project.get().id(), "development.connected", repository, null,
                values("provider", request.provider(), "repository", repository, "secret", ConfigurationChanged.ROTATED));
        Connection created = new Connection(id, user.tenantId(), project.get().id(), request.provider(), repository,
                null, now);
        return ResponseEntity.status(HttpStatus.CREATED).body(view(created, secret));
    }

    @ApiDoc(value = "Disconnects a repository, and forgets its branches, commits and pull requests", status = 204,
            project = EDIT)
    @DeleteMapping("/api/projects/{key}/connections/{id}")
    @Transactional
    ResponseEntity<?> delete(@PathVariable String key, @PathVariable UUID id) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!can(project.get())) {
            return Problems.forbidden(NOT_AN_ADMIN);
        }
        Optional<Connection> found = connections(project.get().id()).stream().filter(c -> c.id().equals(id)).findFirst();
        if (found.isEmpty()) {
            return Problems.notFound("Connection not found");
        }
        List<UUID> touched = developments.issuesOf(id);
        jdbc.sql("DELETE FROM odt_development.connection WHERE id = ?").param(id).update();
        developments.forgotten(touched);
        log.project(project.get().id(), "development.disconnected", found.get().repositoryUrl(),
                values("provider", found.get().provider(), "repository", found.get().repositoryUrl()), null);
        return ResponseEntity.noContent().build();
    }

    @ApiDoc(value = "The branches, commits and pull requests of an issue, from the connected repositories",
            answer = Panel.class, project = "odt.issue.browse")
    @GetMapping("/api/issues/{issueKey}/development")
    @Transactional(readOnly = true)
    ResponseEntity<?> panel(@PathVariable String issueKey) {
        Optional<IssueRef> issue = issues.find(issueKey);
        if (issue.isEmpty()) {
            return Problems.notFound("Issue not found");
        }
        if (!browses(issue.get())) {
            return Problems.forbidden("Only the members of the project see its issues");
        }
        UUID id = issue.get().id();
        boolean connected = jdbc.sql("SELECT count(*) FROM odt_development.connection WHERE project_id = ?")
                .param(issue.get().projectId()).query(Long.class).single() > 0;
        String summary = issues.document(id).map(d -> d.summary()).orElse("");
        String branch = branchName(issue.get().key(), summary);
        return ResponseEntity.ok(new Panel(connected, branch, "git checkout -b " + branch,
                count("branch", id, "AND NOT deleted"), count("commit", id, ""), count("pull_request", id, ""),
                branches(id), commits(id), pullRequests(id)));
    }

    @ApiDoc(value = "One list of the Development panel of an issue: branches, commits or pull-requests, newest first",
            list = true, project = "odt.issue.browse")
    @GetMapping("/api/issues/{issueKey}/development/{part}")
    @Transactional(readOnly = true)
    ResponseEntity<?> part(@PathVariable String issueKey, @PathVariable String part) {
        Optional<IssueRef> issue = issues.find(issueKey);
        if (issue.isEmpty()) {
            return Problems.notFound("Issue not found");
        }
        if (!browses(issue.get())) {
            return Problems.forbidden("Only the members of the project see its issues");
        }
        UUID id = issue.get().id();
        return switch (part) {
            case "branches" -> ResponseEntity.ok(branches(id));
            case "commits" -> ResponseEntity.ok(commits(id));
            case "pull-requests" -> ResponseEntity.ok(pullRequests(id));
            default -> Problems.notFound("The parts are branches, commits and pull-requests");
        };
    }

    private boolean browses(IssueRef issue) {
        return access.permissions(issue.projectId(), user.username()).contains("odt.issue.browse");
    }

    private List<BranchRow> branches(UUID issueId) {
        return jdbc.sql("""
                SELECT name, url, deleted FROM odt_development.branch WHERE issue_id = ?
                ORDER BY deleted, updated_at DESC LIMIT ?""").params(issueId, MAX_SHOWN).query(BranchRow.class).list();
    }

    private List<CommitRow> commits(UUID issueId) {
        return jdbc.sql("""
                SELECT sha, substr(sha, 1, 7) AS short_sha, message, author, url, at FROM odt_development.commit
                WHERE issue_id = ? ORDER BY at DESC LIMIT ?""").params(issueId, MAX_SHOWN).query(CommitRow.class).list();
    }

    private List<PullRequestRow> pullRequests(UUID issueId) {
        return jdbc.sql("""
                SELECT number, title, state, url, updated_at FROM odt_development.pull_request WHERE issue_id = ?
                ORDER BY updated_at DESC LIMIT ?""").params(issueId, MAX_SHOWN).query(PullRequestRow.class).list();
    }

    private int count(String table, UUID issueId, String where) {
        return jdbc.sql("SELECT count(*) FROM odt_development." + table + " WHERE issue_id = ? " + where)
                .param(issueId).query(Long.class).single().intValue();
    }

    /**
     * A webhook of a code host. Only a request signed with the secret of the connection is read; a push, a pull or
     * merge request and a branch created or deleted are kept, anything else is accepted and dropped.
     */
    @ApiDoc(value = "Receives the webhook of a code host: push, pull or merge request, branch created or deleted",
            status = 202)
    @PostMapping(HOOK + "{id}")
    ResponseEntity<?> hook(@PathVariable UUID id, HttpServletRequest request,
                           @RequestHeader(name = "X-Hub-Signature-256", required = false) String github,
                           @RequestHeader(name = "X-Gitea-Signature", required = false) String gitea,
                           @RequestHeader(name = "X-Gitlab-Token", required = false) String gitlab,
                           @RequestHeader(name = "X-GitHub-Event", required = false) String githubEvent,
                           @RequestHeader(name = "X-Gitea-Event", required = false) String giteaEvent,
                           @RequestHeader(name = "X-Gitlab-Event", required = false) String gitlabEvent)
            throws IOException {
        Optional<Connection> found = jdbc.sql("""
                SELECT id, tenant_id, project_id, provider, repository_url, secret, created_at
                FROM odt_development.connection WHERE id = ?""").param(id).query(Connection.class).optional();
        if (found.isEmpty()) {
            return Problems.notFound("Connection not found");
        }
        Connection c = found.get();
        if (!allowed(id)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build();
        }
        // Read from the request, not as a body of the API: the signature is over the bytes as the host sent them
        byte[] payload = request.getInputStream().readNBytes(MAX_BODY + 1);
        if (payload.length > MAX_BODY) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).build();
        }
        if (!HostEvents.signed(c.provider(), secrets.open(c.secret()), payload, github, gitea, gitlab)) {
            LOG.warn("Development webhook with a wrong signature for connection {}", id);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (!HostEvents.json(payload, json)) {
            // Answered as an error, so that the host shows the delivery as failed and the admin sees why
            return Problems.of(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "The webhook must send application/json: set its content type on the host");
        }
        String event = switch (c.provider()) {
            case HostEvents.GITHUB -> githubEvent;
            case HostEvents.GITLAB -> gitlabEvent;
            default -> giteaEvent;
        };
        Parsed parsed = HostEvents.parse(c.provider(), event, payload, json, c.repositoryUrl());
        if (!parsed.empty()) {
            projects.byId(c.projectId()).ifPresent(p -> developments.record(c.id(), p, parsed));
        }
        return ResponseEntity.accepted().build();
    }

    /**
     * A branch name from the key and the summary, as Jira suggests it: {@code WEB-4-the-menu-does-not-open}, letters
     * and digits without accents, at most 60 characters.
     */
    static String branchName(String key, String summary) {
        String plain = Normalizer.normalize(summary == null ? "" : summary, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-")
                .replaceAll("(^-|-$)", "");
        String name = plain.isEmpty() ? key : key + "-" + plain;
        if (name.length() > 60) {
            name = name.substring(0, 60).replaceAll("-[^-]*$", "");
        }
        return name;
    }

    private boolean allowed(UUID connectionId) {
        long minute = Instant.now().getEpochSecond() / 60;
        long[] counted = minutes.compute(connectionId, (k, v) -> v == null || v[0] != minute ? new long[] {minute, 0} : v);
        synchronized (counted) {
            if (counted[1] >= MAX_HOOKS_A_MINUTE) {
                return false;
            }
            counted[1]++;
            return true;
        }
    }

    private List<Connection> connections(UUID projectId) {
        return jdbc.sql("""
                SELECT id, tenant_id, project_id, provider, repository_url, secret, created_at
                FROM odt_development.connection WHERE project_id = ? ORDER BY created_at""")
                .param(projectId).query(Connection.class).list();
    }

    private boolean can(ProjectRef project) {
        return access.permissions(project.id(), user.username()).contains(EDIT);
    }

    private ConnectionView view(Connection c, String secret) {
        return new ConnectionView(c.id(), c.provider(), c.repositoryUrl(), publicUrl + HOOK + c.id(), c.createdAt(),
                secret, Map.of("delete", true));
    }
}
