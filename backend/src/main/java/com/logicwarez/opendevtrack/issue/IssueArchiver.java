/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.issue;

import com.logicwarez.opendevtrack.access.ProjectAccess;
import com.logicwarez.opendevtrack.issue.ArchivedIssues.Lock;
import com.logicwarez.opendevtrack.issue.IssueApi.ArchiveRequest;
import com.logicwarez.opendevtrack.issue.IssueApi.IssueView;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueArchived;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueRestored;
import com.logicwarez.opendevtrack.issue.Issues.Found;
import com.logicwarez.opendevtrack.platform.CurrentUser;
import com.logicwarez.opendevtrack.platform.Problems;
import com.logicwarez.opendevtrack.project.ProjectRef;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Component;

/**
 * Archives and restores an issue (ADR-39), with {@code odt.issue.archive} in its project. Archived is a mark on the
 * issue: its status, fields and key stay as they are, and the writes that ask {@link ArchivedIssues} are refused until
 * it is restored.
 */
@Component
class IssueArchiver {

    static final String ARCHIVE = "odt.issue.archive";
    private static final String NOT_ALLOWED = "Only who may archive the issues of the project archives and restores them";
    private static final String NOT_FOUND = "Issue not found";

    private final ProjectAccess access;
    private final CurrentUser user;
    private final IssueRepository issues;
    private final ArchivedIssues archived;
    private final ApplicationEventPublisher events;

    IssueArchiver(ProjectAccess access, CurrentUser user, IssueRepository issues, ArchivedIssues archived,
                  ApplicationEventPublisher events) {
        this.access = access;
        this.user = user;
        this.issues = issues;
        this.archived = archived;
        this.events = events;
    }

    /**
     * Archives {@code found}, already seen by the user, from the version read, and with a story, task or bug its
     * active subtasks: the answer with the issue as {@code view} draws it, or a Problem.
     */
    ResponseEntity<?> archive(Found found, ArchiveRequest request, BiFunction<ProjectRef, IssueEntity, IssueView> view) {
        ProjectRef project = found.project();
        IssueEntity issue = found.issue();
        if (!access.permissions(project.id(), user.username()).contains(ARCHIVE)) {
            return Problems.forbidden(NOT_ALLOWED);
        }
        Set<UUID> already = leads(issue) ? archived.withChildren(issue.id())
                : archived.among(Lock.CHANGE, List.of(issue.id()));
        if (!archived.reread(issue)) {
            return Problems.notFound(NOT_FOUND);
        }
        if (already.contains(issue.id())) {
            return Problems.conflict("The issue is already archived");
        }
        if (stale(request, issue)) {
            return Problems.changedMeanwhile();
        }
        // A subtask archived on its own before stays as it is, and will not come back with its parent.
        List<IssueEntity> all = withSubtasks(issue, subtask -> !already.contains(subtask.id()));
        Instant now = Instant.now();
        all.forEach(one -> one.archive(user.username(), one == issue ? null : issue.id(), now));
        try {
            all.forEach(issues::saveAndFlush);
        } catch (ObjectOptimisticLockingFailureException e) {
            return Problems.changedMeanwhile();
        }
        String key = IssueController.key(project, issue);
        all.forEach(one -> events.publishEvent(new IssueArchived(one.id(), project.id(),
                IssueController.key(project, one), user.username(), now, one == issue ? null : key)));
        return ResponseEntity.ok(view.apply(project, issue));
    }

    /**
     * Restores {@code found}, as {@link #archive} archives it: with the subtasks that were archived with it. A subtask
     * comes back alone, and only while its parent is not archived.
     */
    ResponseEntity<?> restore(Found found, ArchiveRequest request, BiFunction<ProjectRef, IssueEntity, IssueView> view) {
        ProjectRef project = found.project();
        IssueEntity issue = found.issue();
        if (!access.permissions(project.id(), user.username()).contains(ARCHIVE)) {
            return Problems.forbidden(NOT_ALLOWED);
        }
        UUID above = issue.type() == IssueType.SUBTASK ? issue.parentId() : null;
        Set<UUID> locked = leads(issue) ? archived.withChildren(issue.id())
                : archived.among(Lock.CHANGE, above == null ? List.of(issue.id()) : List.of(above, issue.id()));
        if (!archived.reread(issue)) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!locked.contains(issue.id())) {
            return Problems.conflict("The issue is not archived");
        }
        if (above != null && locked.contains(above)) {
            return Problems.conflict("The subtask is restored after its parent: restore "
                    + IssueController.key(project, issues.findById(above).orElseThrow()) + " first");
        }
        if (stale(request, issue)) {
            return Problems.changedMeanwhile();
        }
        List<IssueEntity> all = withSubtasks(issue, subtask -> issue.id().equals(subtask.archivedWith()));
        Instant now = Instant.now();
        all.forEach(one -> one.restore(now));
        try {
            all.forEach(issues::saveAndFlush);
        } catch (ObjectOptimisticLockingFailureException e) {
            return Problems.changedMeanwhile();
        }
        String key = IssueController.key(project, issue);
        all.forEach(one -> events.publishEvent(new IssueRestored(one.id(), project.id(),
                IssueController.key(project, one), user.username(), now, one == issue ? null : key)));
        return ResponseEntity.ok(view.apply(project, issue));
    }

    /** Whether its subtasks follow it (ADR-39, point 4): a story, task or bug; an epic and a subtask are taken alone. */
    private static boolean leads(IssueEntity issue) {
        return issue.type() != IssueType.EPIC && issue.type() != IssueType.SUBTASK;
    }

    /**
     * The issue and those of its subtasks that follow it, in the order of their ids: the rows of the search are locked
     * one by one before the commit, as the events are published.
     */
    private List<IssueEntity> withSubtasks(IssueEntity issue, Predicate<IssueEntity> follows) {
        List<IssueEntity> all = new ArrayList<>();
        all.add(issue);
        if (leads(issue)) {
            issues.findByParentIdOrderByNumber(issue.id()).stream().filter(follows).forEach(all::add);
        }
        all.sort(Comparator.comparing(IssueEntity::id));
        return all;
    }

    private static boolean stale(ArchiveRequest request, IssueEntity issue) {
        return request == null || request.version() == null || request.version() != issue.version();
    }
}
