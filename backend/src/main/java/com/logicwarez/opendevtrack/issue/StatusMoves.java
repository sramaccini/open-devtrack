/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.issue;

import com.logicwarez.opendevtrack.issue.IssueEvents.FieldChange;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueChanged;
import com.logicwarez.opendevtrack.platform.CurrentUser;
import com.logicwarez.opendevtrack.project.ProjectRef;
import com.logicwarez.opendevtrack.project.Projects;
import com.logicwarez.opendevtrack.shared.IssueStatuses;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The issues of a status removed from a workflow, or of a type that moves to another workflow, move to another status
 * (ADR-20, A.3 and B.5), in the transaction of the change: one {@link IssueChanged} of the status per issue, so the
 * history, the search and the reports follow.
 */
@Component
class StatusMoves implements IssueStatuses {

    private final IssueRepository issues;
    private final Projects projects;
    private final CurrentUser user;
    private final ApplicationEventPublisher events;
    private final ArchivedIssues archived;

    StatusMoves(IssueRepository issues, Projects projects, CurrentUser user, ApplicationEventPublisher events,
                ArchivedIssues archived) {
        this.archived = archived;
        this.issues = issues;
        this.projects = projects;
        this.user = user;
        this.events = events;
    }

    @Override
    public List<String> types() {
        return IssueType.names();
    }

    @Override
    @Transactional(readOnly = true)
    public long count(UUID projectId, Collection<String> types, String status) {
        return types.isEmpty() ? 0 : issues.countByProjectIdAndTypeInAndStatus(projectId, of(types), status);
    }

    @Override
    @Transactional
    public int move(UUID projectId, List<Move> moves) {
        List<Move> real = moves.stream().filter(m -> !m.from().equals(m.to())).toList();
        if (real.isEmpty()) {
            return 0;
        }
        ProjectRef project = projects.get(projectId).orElseThrow();
        // No issue enters these statuses any more: who puts one there holds the workflows (Workflows.hold), which this
        // change has for itself. The rows of every move in one call, before the first change, so that this and an
        // archive or a delete of the same issues do not wait for each other. Settings change archived issues too
        // (ADR-39): the answer is not asked.
        Set<UUID> taken = new HashSet<>();
        real.forEach(m -> taken.addAll(issues.findIds(projectId, of(List.of(m.type())), m.from())));
        archived.among(ArchivedIssues.Lock.CHANGE, taken);
        Instant now = Instant.now();
        int moved = 0;
        for (Move m : real) {
            // Read once the rows are taken: those still there, as they are now
            for (IssueEntity issue : issues.findByProjectIdAndTypeInAndStatus(projectId, of(List.of(m.type())), m.from())) {
                issue.moveTo(m.to(), now);
                issues.save(issue);
                events.publishEvent(new IssueChanged(issue.id(), projectId, IssueController.key(project, issue),
                        user.username(), now, List.of(new FieldChange("status", m.from(), m.to()))));
                moved++;
            }
        }
        issues.flush();
        return moved;
    }

    private static List<IssueType> of(Collection<String> types) {
        return types.stream().map(t -> IssueType.parse(t).orElseThrow()).toList();
    }
}
