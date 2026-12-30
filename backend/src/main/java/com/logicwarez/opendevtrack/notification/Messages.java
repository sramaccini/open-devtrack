/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.notification;

import com.logicwarez.opendevtrack.access.ProjectAccess;
import com.logicwarez.opendevtrack.access.ProjectMember;
import com.logicwarez.opendevtrack.access.ProjectRole;
import com.logicwarez.opendevtrack.access.SecurityLevels;
import com.logicwarez.opendevtrack.collaboration.CommentEvents.CommentPosted;
import com.logicwarez.opendevtrack.issue.IssueEvents.FieldChange;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueArchived;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueChanged;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueCreated;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueShared;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueDeleted;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueMoved;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueRestored;
import com.logicwarez.opendevtrack.issue.IssueDocument;
import com.logicwarez.opendevtrack.issue.Issues;
import com.logicwarez.opendevtrack.issue.Watchers;
import com.logicwarez.opendevtrack.notification.Preferences.Preference;
import com.logicwarez.opendevtrack.project.ProjectRef;
import com.logicwarez.opendevtrack.project.Projects;
import com.logicwarez.opendevtrack.shared.WebhookTurnedOff;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * Writes the messages of ADR-13 from the events of issue and collaboration, after their commit and in a transaction of
 * their own: mentions, assignments, comments and status changes of the issues a user watches, and the archive or restore
 * of an issue they follow (ADR-39). A user gets at most one message per change, the most direct one, and never for what
 * they did themselves.
 */
@Component
class Messages {

    private final MessageRepository messages;
    private final Watchers watchers;
    private final Projects projects;
    private final Preferences preferences;
    private final MailSettings mail;
    private final ProjectAccess access;
    private final Issues issues;
    private final SecurityLevels levels;

    Messages(MessageRepository messages, Watchers watchers, Projects projects, Preferences preferences, MailSettings mail,
             ProjectAccess access, Issues issues, SecurityLevels levels) {
        this.issues = issues;
        this.levels = levels;
        this.access = access;
        this.messages = messages;
        this.watchers = watchers;
        this.projects = projects;
        this.preferences = preferences;
        this.mail = mail;
    }

    @ApplicationModuleListener
    void on(IssueCreated event) {
        Recipients to = new Recipients(event.by());
        changed(event.fields(), "assignee").ifPresent(a -> to.add(a.to(), MessageKind.ASSIGNED, Map.of()));
        changed(event.fields(), "reviewer").ifPresent(r -> to.add(r.to(), MessageKind.REVIEW_REQUESTED, Map.of()));
        save(to, event.issueId(), event.projectId(), event.key(), event.at());
    }

    @ApplicationModuleListener
    void on(IssueChanged event) {
        // Only the settings change an archived issue (ADR-39): of that nobody is told. A change made before the archive is.
        if (issues.document(event.issueId()).map(IssueDocument::archivedAt)
                .filter(archivedAt -> !event.at().isBefore(archivedAt)).isPresent()) {
            return;
        }
        Recipients to = new Recipients(event.by());
        changed(event.changes(), "assignee").ifPresent(a -> to.add(a.to(), MessageKind.ASSIGNED, Map.of()));
        changed(event.changes(), "reviewer").ifPresent(r -> to.add(r.to(), MessageKind.REVIEW_REQUESTED, Map.of()));
        changed(event.changes(), "status").ifPresent(s -> {
            Map<String, String> params = values("from", s.from(), "to", s.to());
            watchers.of(event.issueId()).forEach(w -> to.add(w, MessageKind.TRANSITIONED, params));
        });
        save(to, event.issueId(), event.projectId(), event.key(), event.at());
    }

    @ApplicationModuleListener
    void on(CommentPosted event) {
        Recipients to = new Recipients(event.by());
        Map<String, String> params = values("excerpt", event.excerpt(), null, null);
        event.mentioned().forEach(m -> to.add(m, MessageKind.MENTIONED, params));
        if (!event.edited()) {
            watchers.of(event.issueId()).forEach(w -> to.add(w, MessageKind.COMMENTED, params));
        }
        save(to, event.issueId(), event.projectId(), event.issueKey(), event.at());
    }

    /** An issue shared with members of its project: a message to each, with the message of who shared it. */
    @ApplicationModuleListener
    void on(IssueShared event) {
        Recipients to = new Recipients(event.by());
        Map<String, String> params = values("message", event.message(), null, null);
        event.to().forEach(u -> to.add(u, MessageKind.SHARED, params));
        save(to, event.issueId(), event.projectId(), event.key(), event.at());
    }

    /**
     * An issue moved to another project (ADR-27): a message to its watchers who are members of the target, with its old
     * key. Those who are not stay watchers and get nothing while they cannot see it.
     */
    @ApplicationModuleListener
    void on(IssueMoved event) {
        Recipients to = new Recipients(event.by());
        Map<String, String> params = values("from", event.fromKey(), null, null);
        watchers.of(event.issueId()).stream()
                .filter(w -> access.role(event.toProject(), w).isPresent())
                .forEach(w -> to.add(w, MessageKind.MOVED, params));
        save(to, event.issueId(), event.toProject(), event.toKey(), event.at());
    }

    @ApplicationModuleListener
    void on(IssueArchived event) {
        marked(event.issueId(), event.projectId(), event.key(), event.by(), event.at(), event.with(), Map.of());
    }

    @ApplicationModuleListener
    void on(IssueRestored event) {
        marked(event.issueId(), event.projectId(), event.key(), event.by(), event.at(), event.with(),
                Map.of("restored", "true"));
    }

    /**
     * An archive or a restore (ADR-39): a message to the watchers, the assignee and the reporter who are members of the
     * project. None for a subtask that followed its parent ({@code with}): who follows the parent has had one.
     */
    private void marked(UUID issueId, UUID projectId, String key, String by, Instant at, String with,
                        Map<String, String> params) {
        if (with != null) {
            return;
        }
        issues.document(issueId).ifPresent(issue -> {
            Recipients to = new Recipients(by);
            Stream.concat(watchers.of(issueId).stream(), Stream.of(issue.assignee(), issue.reporter()))
                    .filter(u -> u != null && access.role(projectId, u).isPresent())
                    .forEach(u -> to.add(u, MessageKind.ARCHIVED, params));
            save(to, issueId, projectId, key, at);
        });
    }

    @ApplicationModuleListener
    void on(IssueDeleted event) {
        messages.deleteByIssue(event.projectId(), event.key());
    }

    /**
     * A webhook turned off (ADR-21, B11): a message to each admin of the project, in the application only and whatever
     * their settings, since there is no issue for a mail to open.
     */
    @ApplicationModuleListener
    void on(WebhookTurnedOff event) {
        Optional<ProjectRef> project = projects.byId(event.projectId());
        if (project.isEmpty()) {
            return;
        }
        Map<String, String> params = Map.of("name", event.name(), "project", project.get().key());
        messages.saveAll(access.members(event.projectId()).stream().filter(m -> m.role() == ProjectRole.ADMIN)
                .map(ProjectMember::username)
                .map(admin -> new MessageEntity(event.projectId(), admin, MessageKind.WEBHOOK_OFF, "", "", params, event.at()))
                .toList());
    }

    /**
     * One message per recipient, as their preferences say (ADR-18): none when they want it neither in the application
     * nor by email; hidden from the bell when they want only the mail; in the outbox when email is on for the kind.
     */
    private void save(Recipients to, UUID issueId, UUID projectId, String issueKey, Instant at) {
        Optional<String> tenant = projects.byId(projectId).map(ProjectRef::tenantId);
        if (tenant.isEmpty()) {
            return;
        }
        // A restricted issue (ADR-34): only those its security level lets in hear of it.
        Optional<IssueDocument> issue = issues.document(issueId);
        if (issue.isPresent() && issue.get().securityLevelId() != null) {
            IssueDocument i = issue.get();
            to.byUser.keySet().removeIf(u -> !levels.sees(projectId, i.securityLevelId(), i.reporter(), i.assignee(), u));
        }
        List<MessageEntity> saved = new ArrayList<>();
        to.byUser.forEach((username, message) -> {
            Preference wanted = preferences.of(tenant.get(), username).get(message.kind());
            String email = mail.enabled() ? wanted.email() : Preferences.OFF;
            if (!wanted.inApp() && email.equals(Preferences.OFF)) {
                return;
            }
            MessageEntity m = new MessageEntity(projectId, username, message.kind(), issueKey, to.actor, message.params(), at);
            if (!wanted.inApp()) {
                m.hide();
            }
            if (!email.equals(Preferences.OFF)) {
                m.mail(email, mail.due(email, at));
            }
            saved.add(m);
        });
        messages.saveAll(saved);
    }

    private static Optional<FieldChange> changed(List<FieldChange> changes, String field) {
        return changes.stream().filter(c -> c.field().equals(field)).findFirst();
    }

    private static Map<String, String> values(String k1, String v1, String k2, String v2) {
        Map<String, String> values = new LinkedHashMap<>();
        if (v1 != null) {
            values.put(k1, v1);
        }
        if (k2 != null && v2 != null) {
            values.put(k2, v2);
        }
        return values;
    }

    private record Message(MessageKind kind, Map<String, String> params) {
    }

    /** Who gets which message for one change: the first, most direct kind wins; never the actor. */
    private static final class Recipients {
        private final String actor;
        private final Map<String, Message> byUser = new LinkedHashMap<>();

        Recipients(String actor) {
            this.actor = actor;
        }

        void add(String username, MessageKind kind, Map<String, String> params) {
            if (username == null || username.equals(actor)) {
                return;
            }
            byUser.merge(username, new Message(kind, params), (a, b) -> a.kind().ordinal() <= b.kind().ordinal() ? a : b);
        }
    }
}
