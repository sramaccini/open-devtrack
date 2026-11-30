/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.collaboration;

import com.logicwarez.opendevtrack.collaboration.CommentEvents.CommentPosted;
import com.logicwarez.opendevtrack.platform.CurrentUser;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The comments of an issue as the user sees them, with what they may do on each: for the API of the comments and for
 * the activity of an issue in the module audit. The caller has checked that the user sees the issue.
 */
@Component
public class IssueComments {

    private final CommentRepository comments;
    private final CurrentUser user;
    private final Mentions mentions;
    private final ApplicationEventPublisher events;

    IssueComments(CommentRepository comments, CurrentUser user, Mentions mentions, ApplicationEventPublisher events) {
        this.comments = comments;
        this.user = user;
        this.mentions = mentions;
        this.events = events;
    }

    /** The text of a comment, for the conditions of the automation rules (ADR-33). */
    @Transactional(readOnly = true)
    public Optional<String> body(UUID commentId) {
        return comments.findById(commentId).map(CommentEntity::body);
    }

    /**
     * A comment posted by an automation rule (ADR-33) under its own name, with its mentions and its event, as one of
     * the API; the caller has checked the issue and the text (at most 5000 characters).
     */
    @Transactional
    public void post(UUID issueId, UUID projectId, String issueKey, String author, String body) {
        Instant now = Instant.now();
        CommentEntity comment = comments.saveAndFlush(new CommentEntity(issueId, author, body.strip(), now));
        List<String> mentioned = mentions.save(comment, projectId, now);
        events.publishEvent(new CommentPosted(comment.id(), issueId, projectId, issueKey, author, now, false, mentioned,
                CommentController.excerpt(comment.body())));
    }

    /** A comment, with {@code edit} and {@code delete} for the user. */
    public record Comment(UUID id, String author, String body, Instant createdAt, Instant updatedAt, boolean edited,
                          long version, Map<String, Boolean> perm) {
    }

    /** A comment as the activity of a project shows it (ADR-37): on which issue, by whom, when. */
    public record Posted(UUID issueId, String author, Instant at) {
    }

    /** The comments posted on these issues since then, newest first, at most {@code limit}. */
    @Transactional(readOnly = true)
    public List<Posted> since(Collection<UUID> issueIds, Instant since, int limit) {
        if (issueIds.isEmpty()) {
            return List.of();
        }
        return comments.findByIssueIdInAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(issueIds, since, Limit.of(limit))
                .stream().map(c -> new Posted(c.issueId(), c.author(), c.createdAt())).toList();
    }

    /** Oldest first; {@code permissions} are those of the user in the project of the issue. */
    public List<Comment> of(UUID issueId, Set<String> permissions) {
        return comments.findByIssueIdOrderByCreatedAtAscIdAsc(issueId).stream().map(c -> view(c, permissions)).toList();
    }

    Comment view(CommentEntity c, Set<String> permissions) {
        return new Comment(c.id(), c.author(), c.body(), c.createdAt(), c.updatedAt(),
                !c.updatedAt().equals(c.createdAt()), c.version(),
                Map.of("edit", canEdit(c, permissions), "delete", canDelete(c, permissions)));
    }

    /** Its author changes a comment while they may comment. */
    boolean canEdit(CommentEntity comment, Set<String> permissions) {
        return permissions.contains("odt.issue.comment") && comment.author().equals(user.username());
    }

    /** Its author, or whoever may delete issues, deletes a comment. */
    boolean canDelete(CommentEntity comment, Set<String> permissions) {
        return canEdit(comment, permissions) || permissions.contains("odt.issue.delete");
    }
}
