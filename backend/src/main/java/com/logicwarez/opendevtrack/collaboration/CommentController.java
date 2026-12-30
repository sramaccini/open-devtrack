/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.collaboration;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.logicwarez.opendevtrack.access.ProjectAccess;
import com.logicwarez.opendevtrack.collaboration.CommentEvents.CommentPosted;
import com.logicwarez.opendevtrack.issue.ArchivedIssues;
import com.logicwarez.opendevtrack.issue.IssueRef;
import com.logicwarez.opendevtrack.issue.Issues;
import com.logicwarez.opendevtrack.platform.ApiDoc;
import com.logicwarez.opendevtrack.platform.CurrentUser;
import com.logicwarez.opendevtrack.platform.Problems;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Comments of the issues (E4), in restricted Markdown. Whoever sees the issue reads them; {@code odt.issue.comment}
 * (developer) writes them; the author edits and deletes their own, an admin of the project ({@code odt.issue.delete})
 * also deletes those of others. The members named as {@code @username} are its mentions (ADR-13): each comment written
 * or edited is published with the people it newly mentions.
 */
@RestController
@Transactional(readOnly = true)
@PreAuthorize("hasAuthority('odt.project.browse')")
class CommentController {

    private static final int MAX_BODY = 32_000;
    private static final int EXCERPT = 140;
    private static final String ISSUE_NOT_FOUND = "Issue not found";
    private static final String NOT_FOUND = "Comment not found";

    private final Issues issues;
    private final CommentRepository comments;
    private final ProjectAccess access;
    private final CurrentUser user;
    private final Mentions mentions;
    private final ApplicationEventPublisher events;
    private final IssueComments shown;
    private final ArchivedIssues archived;

    CommentController(Issues issues, CommentRepository comments, ProjectAccess access, CurrentUser user,
                      Mentions mentions, ApplicationEventPublisher events, IssueComments shown,
                      ArchivedIssues archived) {
        this.archived = archived;
        this.issues = issues;
        this.comments = comments;
        this.access = access;
        this.user = user;
        this.mentions = mentions;
        this.events = events;
        this.shown = shown;
    }

    record CommentView(UUID id, String author, String body, Instant createdAt, Instant updatedAt, boolean edited,
                       long version, @JsonProperty("_perm") Map<String, Boolean> perm) {
    }

    record CommentRequest(String body, Long version) {
    }

    @ApiDoc(value = "The comments of an issue, oldest first",
            answer = CommentView.class, list = true, project = "odt.issue.browse")
    @GetMapping("/api/issues/{issueKey}/comments")
    ResponseEntity<?> list(@PathVariable String issueKey) {
        Optional<IssueRef> issue = issues.find(issueKey);
        if (issue.isEmpty()) {
            return Problems.notFound(ISSUE_NOT_FOUND);
        }
        Set<String> permissions = permissions(issue.get());
        if (!permissions.contains("odt.issue.browse")) {
            return Problems.forbidden("Only the members of the project see its issues");
        }
        return ResponseEntity.ok(shown.of(issue.get().id(), issue.get().allowed(permissions)).stream()
                .map(CommentController::view).toList());
    }

    @ApiDoc(value = "Posts a comment (Markdown, @ mentions the members)",
            answer = CommentView.class, status = 201, project = "odt.issue.comment")
    @PostMapping("/api/issues/{issueKey}/comments")
    @Transactional
    ResponseEntity<?> add(@PathVariable String issueKey, @RequestBody CommentRequest request) {
        Optional<IssueRef> issue = issues.find(issueKey);
        if (issue.isEmpty()) {
            return Problems.notFound(ISSUE_NOT_FOUND);
        }
        Set<String> permissions = permissions(issue.get());
        if (!permissions.contains("odt.issue.comment")) {
            return Problems.forbidden("Only a developer or an admin of the project comments");
        }
        Optional<ResponseEntity<?>> refused = archived.refuse(ArchivedIssues.Lock.BESIDE, issue.get());
        if (refused.isPresent()) {
            return refused.get();
        }
        Optional<String> invalid = check(request.body());
        if (invalid.isPresent()) {
            return Problems.badRequest(invalid.get());
        }
        Instant now = Instant.now();
        CommentEntity comment = comments.saveAndFlush(new CommentEntity(issue.get().id(), user.username(),
                request.body().strip(), now));
        publish(comment, issue.get(), now, false);
        return ResponseEntity.status(HttpStatus.CREATED).body(view(comment, permissions));
    }

    /** Only the author, from the version read, or 412 if it changed in the meantime. */
    @ApiDoc(value = "Edits a comment: its author", answer = CommentView.class, project = "odt.issue.comment")
    @PutMapping("/api/issues/{issueKey}/comments/{id}")
    @Transactional
    ResponseEntity<?> edit(@PathVariable String issueKey, @PathVariable UUID id, @RequestBody CommentRequest request) {
        Optional<Found> found = find(issueKey, id);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        CommentEntity comment = found.get().comment();
        if (!shown.canEdit(comment, found.get().permissions())) {
            return Problems.forbidden("Only the author edits a comment");
        }
        Optional<ResponseEntity<?>> refused = archived.refuse(ArchivedIssues.Lock.BESIDE, found.get().issue());
        if (refused.isPresent()) {
            return refused.get();
        }
        Optional<String> invalid = check(request.body());
        if (invalid.isPresent()) {
            return Problems.badRequest(invalid.get());
        }
        if (request.version() == null || request.version() != comment.version()) {
            return Problems.changedMeanwhile();
        }
        Instant now = Instant.now();
        comment.edit(request.body().strip(), now);
        try {
            comments.saveAndFlush(comment);
        } catch (ObjectOptimisticLockingFailureException e) {
            return Problems.changedMeanwhile();
        }
        publish(comment, found.get().issue(), now, true);
        return ResponseEntity.ok(view(comment, found.get().permissions()));
    }

    @ApiDoc(value = "Deletes a comment: its author, or an admin of the project",
            status = 204, project = {"odt.issue.comment", "odt.issue.delete"})
    @DeleteMapping("/api/issues/{issueKey}/comments/{id}")
    @Transactional
    ResponseEntity<?> delete(@PathVariable String issueKey, @PathVariable UUID id) {
        Optional<Found> found = find(issueKey, id);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!shown.canDelete(found.get().comment(), found.get().permissions())) {
            return Problems.forbidden("Only the author or an admin of the project deletes a comment");
        }
        Optional<ResponseEntity<?>> refused = archived.refuse(ArchivedIssues.Lock.BESIDE, found.get().issue());
        if (refused.isPresent()) {
            return refused.get();
        }
        comments.delete(found.get().comment());
        return ResponseEntity.noContent().build();
    }

    private record Found(CommentEntity comment, IssueRef issue, Set<String> permissions) {
    }

    /** Keeps the mentions of the comment and tells the other modules, with the people it newly mentions. */
    private void publish(CommentEntity comment, IssueRef issue, Instant now, boolean edited) {
        List<String> mentioned = mentions.save(comment, issue.projectId(), now);
        events.publishEvent(new CommentPosted(comment.id(), issue.id(), issue.projectId(), issue.key(), user.username(),
                now, edited, mentioned, excerpt(comment.body())));
    }

    /** The beginning of the text on one line, for the messages. */
    static String excerpt(String body) {
        String line = body.replaceAll("\\s+", " ").strip();
        return line.length() <= EXCERPT ? line : line.substring(0, EXCERPT - 1).strip() + "…";
    }

    /** The comment of that issue, seen by the user; another issue's comment is not found. */
    private Optional<Found> find(String issueKey, UUID id) {
        return issues.find(issueKey).flatMap(issue -> {
            Set<String> permissions = permissions(issue);
            if (!permissions.contains("odt.issue.browse")) {
                return Optional.empty();
            }
            return comments.findById(id).filter(c -> c.issueId().equals(issue.id())).map(c -> new Found(c, issue, permissions));
        });
    }

    private Set<String> permissions(IssueRef issue) {
        return access.permissions(issue.projectId(), user.username());
    }

    private static Optional<String> check(String body) {
        if (body == null || body.isBlank()) {
            return Optional.of("The comment is empty");
        }
        if (body.length() > MAX_BODY) {
            return Optional.of("A comment is at most " + MAX_BODY + " characters");
        }
        return Optional.empty();
    }

    private CommentView view(CommentEntity c, Set<String> permissions) {
        return view(shown.view(c, permissions));
    }

    private static CommentView view(IssueComments.Comment c) {
        return new CommentView(c.id(), c.author(), c.body(), c.createdAt(), c.updatedAt(), c.edited(), c.version(), c.perm());
    }
}
