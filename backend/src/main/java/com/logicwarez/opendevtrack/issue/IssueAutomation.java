/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.issue;

import com.logicwarez.opendevtrack.access.PermissionSchemes;
import com.logicwarez.opendevtrack.issue.IssueApi.IssuePatch;
import com.logicwarez.opendevtrack.issue.IssueApi.IssueRequest;
import com.logicwarez.opendevtrack.issue.IssueEditor.Fields;
import com.logicwarez.opendevtrack.issue.IssueEditor.InvalidCustom;
import com.logicwarez.opendevtrack.issue.IssueEditor.InvalidField;
import com.logicwarez.opendevtrack.issue.IssueEvents.FieldChange;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueChanged;
import com.logicwarez.opendevtrack.platform.Problems.FieldError;
import com.logicwarez.opendevtrack.project.ProjectRef;
import com.logicwarez.opendevtrack.project.Projects;
import com.logicwarez.opendevtrack.workflow.Workflows;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * What an automation rule does to an issue (ADR-33), for the module {@code automation}. A rule acts as its own actor
 * ({@code automation: <rule>}) with every permission of the project (question A): the checks of the fields, the
 * required fields and the guards of the transitions still apply. The caller runs it with a session of that actor, in
 * the tenant of the issue, so that the checks that read the session see it; the changes are published as any other,
 * with the actor as their author.
 */
@Component
public class IssueAutomation {

    private final IssueRepository issues;
    private final Projects projects;
    private final IssueEditor editor;
    private final Workflows workflows;
    private final ApplicationEventPublisher events;
    private final ArchivedIssues archived;

    IssueAutomation(IssueRepository issues, Projects projects, IssueEditor editor, Workflows workflows,
                    ApplicationEventPublisher events, ArchivedIssues archived) {
        this.archived = archived;
        this.issues = issues;
        this.projects = projects;
        this.editor = editor;
        this.workflows = workflows;
        this.events = events;
    }

    /** An action that cannot be done, and why. */
    public static final class Failed extends Exception {
        public Failed(String message) {
            super(message, null, false, false);
        }
    }

    /**
     * The issue as the conditions see it ({@code issue.status}, {@code issue.custom.customer}…), with its project, and
     * whether it is archived.
     */
    public record Snapshot(UUID issueId, UUID projectId, String tenantId, String key, String reporter,
                           Map<String, Object> issue, boolean archived) {
    }

    /** The issue now; empty when it is gone. */
    @Transactional(readOnly = true)
    public Optional<Snapshot> snapshot(UUID issueId) {
        return issues.findById(issueId).flatMap(i -> projects.byId(i.projectId()).map(p -> {
            String key = IssueController.key(p, i);
            return new Snapshot(i.id(), p.id(), i.tenantId(), key, i.reporter(),
                    IssueEditor.conditionInput(p, key, Fields.of(i), i.status(), i.reporter()), i.archived());
        }));
    }

    /**
     * Locks the issue of a rule of the project for its actions, in the transaction of the caller and before the first of
     * them; false when it is archived, and no action is done (ADR-39).
     */
    public boolean active(UUID projectId, UUID issueId) {
        // An action may be a transition.
        workflows.hold(projectId);
        return archived.among(ArchivedIssues.Lock.CHANGE, List.of(issueId)).isEmpty();
    }

    /** Through a transition of its workflow to {@code status}, whose guard holds for the actor. */
    @Transactional
    public void transition(UUID issueId, String status, String actor) throws Failed {
        IssueEntity issue = issue(issueId);
        ProjectRef project = project(issue);
        if (issue.status().equals(status)) {
            return;
        }
        String key = IssueController.key(project, issue);
        Map<String, Object> input = IssueEditor.conditionInput(project, key, Fields.of(issue), issue.status(),
                issue.reporter());
        Workflows.Transition transition = workflows.available(project.id(), issue.type().value(), issue.status(),
                        input, Map.of("username", actor, "roles", List.of()), PermissionSchemes.CATALOGUE).stream()
                .filter(t -> t.to().equals(status)).findFirst()
                .orElseThrow(() -> new Failed("No transition from " + issue.status() + " to " + status
                        + " whose conditions are met"));
        String from = issue.status();
        Instant now = Instant.now();
        issue.moveTo(transition.to(), now);
        issues.saveAndFlush(issue);
        events.publishEvent(new IssueChanged(issue.id(), project.id(), key, actor, now,
                List.of(new FieldChange("status", from, issue.status()))));
    }

    /** To a member of the project, or to nobody ({@code null}). */
    @Transactional
    public void assign(UUID issueId, String username, String actor) throws Failed {
        IssuePatch patch = new IssuePatch();
        patch.setAssignee(username);
        change(issueId, patch, actor);
    }

    /**
     * One field: {@code priority}, {@code team}, {@code dueOn} (a day, {@code null} to clear), {@code labels.add} and
     * {@code labels.remove} (one label), or {@code custom.<key>}.
     */
    @Transactional
    public void setField(UUID issueId, String field, Object value, String actor) throws Failed {
        IssueEntity issue = issue(issueId);
        IssuePatch patch = new IssuePatch();
        String text = value == null ? null : value.toString();
        switch (field) {
            case "priority" -> patch.setPriority(text);
            case "team" -> patch.setTeam(text);
            case "dueOn" -> patch.setDueOn(text);
            case "labels.add", "labels.remove" -> {
                Set<String> labels = new LinkedHashSet<>(issue.labels());
                if (field.equals("labels.add")) {
                    labels.add(text);
                } else {
                    labels.remove(text);
                }
                patch.setLabels(new ArrayList<>(labels));
            }
            default -> {
                if (!field.startsWith("custom.")) {
                    throw new Failed("No field " + field);
                }
                Map<String, Object> custom = new LinkedHashMap<>();
                custom.put(field.substring("custom.".length()), value);
                patch.setCustom(custom);
            }
        }
        change(issueId, patch, actor);
    }

    private void change(UUID issueId, IssuePatch patch, String actor) throws Failed {
        IssueEntity issue = issue(issueId);
        ProjectRef project = project(issue);
        IssueEditor.Edit edit;
        try {
            IssueRequest request = editor.patched(issue, patch);
            edit = editor.edit(project, issue, request, PermissionSchemes.CATALOGUE);
        } catch (InvalidField e) {
            throw new Failed(e.getMessage());
        } catch (InvalidCustom e) {
            throw new Failed(InvalidCustom.TITLE + ": " + e.errors.stream()
                    .map(FieldError::path).collect(Collectors.joining(", ")));
        }
        List<FieldChange> changes = edit.changes();
        if (changes.isEmpty()) {
            return;
        }
        Instant now = Instant.now();
        editor.apply(issue, edit, now);
        issues.saveAndFlush(issue);
        events.publishEvent(new IssueChanged(issue.id(), project.id(), IssueController.key(project, issue), actor, now,
                changes));
    }

    private IssueEntity issue(UUID issueId) throws Failed {
        return issues.findById(issueId).orElseThrow(() -> new Failed("The issue is gone"));
    }

    private ProjectRef project(IssueEntity issue) throws Failed {
        return projects.byId(issue.projectId()).orElseThrow(() -> new Failed("The project is gone"));
    }
}
