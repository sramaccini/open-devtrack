/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.development;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The webhooks of the code hosts (ADR-35) as OpenDevTrack reads them: the check of the signature of each host, and the
 * branches, commits and pull requests of a push or a pull request, in one shape for all of them. Everything else is
 * nothing. All of it is text from outside: it is kept as text, cut to the sizes of the tables.
 */
final class HostEvents {

    static final String GITHUB = "github";
    static final String GITLAB = "gitlab";
    static final String GITEA = "gitea";
    static final List<String> PROVIDERS = List.of(GITHUB, GITLAB, GITEA);
    private static final String ZEROS = "0000000000000000000000000000000000000000";

    private HostEvents() {
    }

    /** A branch, created or deleted. */
    record Branch(String name, boolean deleted, String url) {
    }

    /** A commit: the first line of its message, kept, and the whole message (at most 10 000 characters), only read. */
    record Commit(String sha, String message, String author, String url, Instant at, String branch, String body) {
    }

    /** A pull or merge request: open, draft, merged or closed. */
    record PullRequest(long number, String title, String state, String sourceBranch, String url, Instant updatedAt) {
    }

    /** What an event of a host brings. */
    record Parsed(List<Branch> branches, List<Commit> commits, List<PullRequest> pullRequests) {
        static final Parsed NOTHING = new Parsed(List.of(), List.of(), List.of());

        boolean empty() {
            return branches.isEmpty() && commits.isEmpty() && pullRequests.isEmpty();
        }
    }

    /**
     * Whether the request is signed with the secret, as the host signs: GitHub {@code X-Hub-Signature-256}
     * ({@code sha256=} and the HMAC-SHA256 of the body in hex), Gitea and Forgejo {@code X-Gitea-Signature} (the HMAC
     * in hex), GitLab {@code X-Gitlab-Token} (the secret itself). Compared in constant time.
     */
    static boolean signed(String provider, String secret, byte[] body, String githubSignature, String giteaSignature,
                          String gitlabToken) {
        return switch (provider) {
            case GITHUB -> githubSignature != null && githubSignature.startsWith("sha256=")
                    && same(githubSignature.substring("sha256=".length()).toLowerCase(Locale.ROOT), hmac(secret, body));
            case GITEA -> giteaSignature != null && same(giteaSignature.toLowerCase(Locale.ROOT), hmac(secret, body));
            case GITLAB -> gitlabToken != null && same(gitlabToken, secret);
            default -> false;
        };
    }

    static String hmac(String secret, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 not available", e);
        }
    }

    private static boolean same(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Whether the body is a JSON object, as every event of the hosts is when the webhook sends {@code application/json};
     * GitHub can also send it as a form ({@code payload=…}), which OpenDevTrack does not read.
     */
    static boolean json(byte[] body, JsonMapper json) {
        try {
            JsonNode root = json.readTree(body);
            return root != null && root.isObject();
        } catch (JacksonException e) {
            return false;
        }
    }

    /**
     * The event {@code event} (the header {@code X-GitHub-Event}, {@code X-Gitea-Event} or {@code X-Gitlab-Event}) of
     * the host; links kept only on the host of {@code repository}.
     */
    static Parsed parse(String provider, String event, byte[] body, JsonMapper json, String repository) {
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (JacksonException e) {
            return Parsed.NOTHING;
        }
        if (root == null || !root.isObject() || event == null) {
            return Parsed.NOTHING;
        }
        String host = host(repository).orElse(null);
        return switch (provider + ":" + event.toLowerCase(Locale.ROOT)) {
            case "github:push", "gitea:push" -> push(root, false, host);
            case "gitlab:push hook" -> push(root, true, host);
            case "github:pull_request", "gitea:pull_request" -> pullRequest(root, host);
            case "gitlab:merge request hook" -> mergeRequest(root, host);
            case "github:create", "gitea:create", "github:delete", "gitea:delete" ->
                    branchEvent(root, event.equalsIgnoreCase("delete"), host);
            default -> Parsed.NOTHING;
        };
    }

    private static Parsed push(JsonNode root, boolean gitlab, String host) {
        String ref = text(root, "ref");
        if (ref == null || !ref.startsWith("refs/heads/")) {
            return Parsed.NOTHING;
        }
        String branch = cut(ref.substring("refs/heads/".length()), 255);
        boolean deleted = gitlab ? ZEROS.equals(text(root, "after")) : root.path("deleted").asBoolean(false);
        String web = gitlab ? text(root.path("project"), "web_url") : text(root.path("repository"), "html_url");
        String branchUrl = web == null ? null : web + (gitlab ? "/-/tree/" : "/tree/") + branch;
        List<Commit> commits = new ArrayList<>();
        for (JsonNode c : root.path("commits")) {
            String sha = text(c, "id");
            String message = text(c, "message");
            if (sha == null || message == null) {
                continue;
            }
            commits.add(new Commit(cut(sha, 64), cut(message.lines().findFirst().orElse("").strip(), 200),
                    cut(text(c.path("author"), "name"), 255), link(text(c, "url"), host), instant(text(c, "timestamp")),
                    branch, cut(message, 10_000)));
        }
        return new Parsed(List.of(new Branch(branch, deleted, link(branchUrl, host))), commits, List.of());
    }

    private static Parsed pullRequest(JsonNode root, String host) {
        JsonNode pr = root.path("pull_request");
        if (!pr.isObject() || !pr.path("number").canConvertToLong()) {
            return Parsed.NOTHING;
        }
        String state;
        if (pr.path("merged").asBoolean(false)) {
            state = "merged";
        } else if ("closed".equals(text(pr, "state"))) {
            state = "closed";
        } else {
            state = pr.path("draft").asBoolean(false) ? "draft" : "open";
        }
        return new Parsed(List.of(), List.of(), List.of(new PullRequest(pr.path("number").asLong(),
                cut(text(pr, "title"), 500), state, cut(text(pr.path("head"), "ref"), 255),
                link(text(pr, "html_url"), host), instant(text(pr, "updated_at")))));
    }

    private static Parsed mergeRequest(JsonNode root, String host) {
        JsonNode mr = root.path("object_attributes");
        if (!mr.isObject() || !mr.path("iid").canConvertToLong()) {
            return Parsed.NOTHING;
        }
        String state = switch (String.valueOf(text(mr, "state"))) {
            case "merged" -> "merged";
            case "closed", "locked" -> "closed";
            default -> mr.path("draft").asBoolean(mr.path("work_in_progress").asBoolean(false)) ? "draft" : "open";
        };
        return new Parsed(List.of(), List.of(), List.of(new PullRequest(mr.path("iid").asLong(), cut(text(mr, "title"), 500),
                state, cut(text(mr, "source_branch"), 255), link(text(mr, "url"), host),
                instant(text(mr, "updated_at")))));
    }

    private static Parsed branchEvent(JsonNode root, boolean deleted, String host) {
        if (!"branch".equals(text(root, "ref_type")) || text(root, "ref") == null) {
            return Parsed.NOTHING;
        }
        String branch = cut(text(root, "ref"), 255);
        String web = text(root.path("repository"), "html_url");
        return new Parsed(List.of(new Branch(branch, deleted, link(web == null ? null : web + "/tree/" + branch, host))),
                List.of(), List.of());
    }

    /** A link only to the host of the repository, over http or https; none otherwise. */
    static String link(String url, String host) {
        if (url == null || host == null || url.length() > 1000) {
            return null;
        }
        Optional<String> its = host(url);
        String scheme = url.toLowerCase(Locale.ROOT);
        return its.isPresent() && its.get().equals(host) && (scheme.startsWith("https://") || scheme.startsWith("http://"))
                ? url : null;
    }

    static Optional<String> host(String url) {
        if (url == null) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(new URI(url).getHost()).map(h -> h.toLowerCase(Locale.ROOT));
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isValueNode() && !value.isNull() ? value.asString() : null;
    }

    private static String cut(String text, int max) {
        return text == null || text.length() <= max ? text : text.substring(0, max);
    }

    private static Instant instant(String text) {
        if (text == null) {
            return Instant.now();
        }
        try {
            // GitLab writes the times of a merge request as 2026-11-21 10:00:00 UTC
            return text.endsWith(" UTC") ? LocalDateTime.parse(text.substring(0, text.length() - 4).replace(' ', 'T'))
                    .toInstant(ZoneOffset.UTC) : OffsetDateTime.parse(text).toInstant();
        } catch (DateTimeParseException e) {
            return Instant.now();
        }
    }
}
