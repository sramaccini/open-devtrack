/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.audit;

import com.logicwarez.opendevtrack.access.ProjectAccess;
import com.logicwarez.opendevtrack.issue.IssueRef;
import com.logicwarez.opendevtrack.issue.Issues;
import com.logicwarez.opendevtrack.platform.ApiDoc;
import com.logicwarez.opendevtrack.platform.CurrentUser;
import com.logicwarez.opendevtrack.platform.Problems;
import com.logicwarez.opendevtrack.workflow.Labels;
import com.logicwarez.opendevtrack.workflow.Workflows;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.Limit;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** The changelog of an issue, for whoever sees the issue ({@code odt.issue.browse} in its project). */
@RestController
@Transactional(readOnly = true)
@PreAuthorize("hasAuthority('odt.project.browse')")
class HistoryController {

    private static final int MAX_ROWS = 500;

    private final Issues issues;
    private final IssueChangeRepository changes;
    private final ProjectAccess access;
    private final CurrentUser user;
    private final Workflows workflows;

    HistoryController(Issues issues, IssueChangeRepository changes, ProjectAccess access, CurrentUser user,
                      Workflows workflows) {
        this.workflows = workflows;
        this.issues = issues;
        this.changes = changes;
        this.access = access;
        this.user = user;
    }

    /**
     * The change of a field; {@code fromLabel} and {@code toLabel} are the texts to show for a change of the status, with
     * the names of the project the issue is in now (ADR-38), and null for the other fields.
     */
    record Change(Instant at, String author, String field, String from, String to, String fromLabel, String toLabel) {
    }

    /** What to show for a value of a change ({@code from} or {@code to}) of an issue of the project: only a status has it. */
    static String label(Labels labels, UUID projectId, IssueChangeEntity change, String value) {
        return value != null && "status".equals(change.field()) ? labels.status(projectId, value) : null;
    }

    /** Newest first: one row per field changed, and one {@code created} row with the key. */
    @ApiDoc(value = "The changes of an issue, newest first",
            answer = Change.class, list = true, project = "odt.issue.browse")
    @GetMapping("/api/issues/{issueKey}/history")
    ResponseEntity<?> history(@PathVariable String issueKey) {
        Optional<IssueRef> issue = issues.find(issueKey);
        if (issue.isEmpty()) {
            return Problems.notFound("Issue not found");
        }
        if (!access.permissions(issue.get().projectId(), user.username()).contains("odt.issue.browse")) {
            return Problems.forbidden("Only the members of the project see its issues");
        }
        UUID projectId = issue.get().projectId();
        Labels labels = workflows.labels(List.of(projectId), LocaleContextHolder.getLocale());
        return ResponseEntity.ok(changes.findByIssueIdOrderByChangedAtDescIdAsc(issue.get().id(), Limit.of(MAX_ROWS)).stream()
                .map(c -> new Change(c.changedAt(), c.author(), c.field(), c.from(), c.to(),
                        label(labels, projectId, c, c.from()), label(labels, projectId, c, c.to())))
                .toList());
    }
}
