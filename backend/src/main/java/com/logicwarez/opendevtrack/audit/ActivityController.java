/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.audit;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.logicwarez.opendevtrack.access.ProjectAccess;
import com.logicwarez.opendevtrack.collaboration.IssueComments;
import com.logicwarez.opendevtrack.collaboration.IssueWorkLogs;
import com.logicwarez.opendevtrack.issue.IssueRef;
import com.logicwarez.opendevtrack.issue.IssueSummary;
import com.logicwarez.opendevtrack.issue.Issues;
import com.logicwarez.opendevtrack.platform.ApiDoc;
import com.logicwarez.opendevtrack.platform.CurrentUser;
import com.logicwarez.opendevtrack.platform.Problems;
import com.logicwarez.opendevtrack.project.ProjectRef;
import com.logicwarez.opendevtrack.project.Projects;
import com.logicwarez.opendevtrack.workflow.Workflows;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.NoSuchMessageException;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.data.domain.Limit;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The activity of an issue, as in Jira: its comments and the changes of its fields in one list, oldest first, for the
 * activity feed of Quadrava ({@code kind} says which is which). And the recent activity of a project, for its Summary
 * (ADR-37).
 */
@RestController
@Transactional(readOnly = true)
@PreAuthorize("hasAuthority('odt.project.browse')")
class ActivityController {

    static final String COMMENT = "comment";
    static final String CHANGE = "change";
    static final String WORKLOG = "worklog";
    static final String CREATED = "created";
    static final String COMMENTED = "commented";
    private static final int MAX_CHANGES = 500;
    static final int PROJECT_ROWS = 50;
    static final int MAX_DAYS = 90;

    private final Issues issues;
    private final IssueChangeRepository changes;
    private final IssueComments comments;
    private final IssueWorkLogs workLogs;
    private final ProjectAccess access;
    private final CurrentUser user;
    private final Projects projects;
    private final Workflows workflows;
    private final ChangeTexts changeTexts;
    private final ResourceBundleMessageSource texts = new ResourceBundleMessageSource();

    ActivityController(Issues issues, IssueChangeRepository changes, IssueComments comments, IssueWorkLogs workLogs,
                       ProjectAccess access, CurrentUser user, Projects projects, Workflows workflows,
                       ChangeTexts changeTexts) {
        this.changeTexts = changeTexts;
        this.workflows = workflows;
        this.projects = projects;
        this.workLogs = workLogs;
        this.issues = issues;
        this.changes = changes;
        this.comments = comments;
        this.access = access;
        this.user = user;
        texts.setBasename("audit/texts");
        texts.setDefaultEncoding("UTF-8");
        texts.setFallbackToSystemLocale(false);
    }

    /**
     * A comment ({@code text}, {@code edited}, {@code version}, {@code _perm} with {@code edit} and {@code delete}), work
     * logged ({@code minutes}, {@code started}, {@code text}, {@code version}, {@code _perm}) or the change of a field
     * ({@code field}, {@code from}, {@code to}, and for the status, the links and an archive or a restore the texts to
     * show, {@code fromLabel} and {@code toLabel}, the statuses with the names of the project the issue is in now, ADR-38).
     */
    record Activity(String kind, UUID id, String author, Instant at, String text, boolean edited, Long version,
                    String field, String from, String to, String fromLabel, String toLabel, Integer minutes, Instant started,
                    @JsonProperty("_perm") Map<String, Boolean> perm) {
    }

    @ApiDoc(value = "The comments and the changes of an issue in one list, oldest first",
            answer = Activity.class, list = true, project = "odt.issue.browse")
    @GetMapping("/api/issues/{issueKey}/activity")
    ResponseEntity<?> activity(@PathVariable String issueKey) {
        Optional<IssueRef> issue = issues.find(issueKey);
        if (issue.isEmpty()) {
            return Problems.notFound("Issue not found");
        }
        Set<String> permissions = access.permissions(issue.get().projectId(), user.username());
        if (!permissions.contains("odt.issue.browse")) {
            return Problems.forbidden("Only the members of the project see its issues");
        }
        List<Activity> all = new ArrayList<>();
        Set<String> allowed = issue.get().allowed(permissions);
        for (IssueComments.Comment c : comments.of(issue.get().id(), allowed)) {
            all.add(new Activity(COMMENT, c.id(), c.author(), c.createdAt(), c.body(), c.edited(), c.version(),
                    null, null, null, null, null, null, null, c.perm()));
        }
        // Work logged sits where it was logged, as in Jira; started is when the work began.
        for (IssueWorkLogs.WorkLog w : workLogs.of(issue.get().id(), allowed)) {
            all.add(new Activity(WORKLOG, w.id(), w.author(), w.createdAt(), w.comment(), false, w.version(),
                    null, null, null, null, null, w.minutes(), w.started(), w.perm()));
        }
        // The newest changes when there are many. The creation, and the values the issue was created with (written at
        // the same instant), are in the details of the issue, not changes.
        List<IssueChangeEntity> rows = changes.findByIssueIdOrderByChangedAtDescIdAsc(issue.get().id(), Limit.of(MAX_CHANGES));
        Instant created = rows.stream().filter(c -> Changelog.CREATED.equals(c.field())).map(IssueChangeEntity::changedAt)
                .findFirst().orElse(null);
        ChangeTexts.Texts shown = changeTexts.of(issue.get().projectId());
        for (IssueChangeEntity c : rows) {
            if (!c.changedAt().equals(created)) {
                all.add(new Activity(CHANGE, null, c.author(), c.changedAt(), null, false, null,
                        c.field(), c.from(), c.to(), shown.from(c), shown.to(c), null, null, Map.of()));
            }
        }
        all.sort(Comparator.comparing(Activity::at));
        return ResponseEntity.ok(all);
    }

    /**
     * A row of the activity of a project: on which issue ({@code key}, {@code summary}, {@code status} with its text to
     * show, {@code statusLabel}, and its {@code category}), by whom, when, and what: {@code created}, {@code commented} or the change of a field
     * ({@code field}, {@code from}, {@code to}, {@code fromLabel} and {@code toLabel} as in {@link Activity}), as the
     * feed of Quadrava reads it; {@code text} says the first two in the language of the request. {@code archived} says
     * whether the issue is archived now (ADR-39).
     */
    record ProjectActivity(String key, String summary, String status, String statusLabel, String category, String author,
                           Instant at, String kind, String field, String from, String to, String fromLabel, String toLabel,
                           String text, boolean archived) {
    }

    @ApiDoc(value = "The changes and comments of the issues of a project the user sees, newest first (the last 50)",
            answer = ProjectActivity.class, list = true, project = "odt.issue.browse")
    @GetMapping("/api/projects/{key}/activity")
    ResponseEntity<?> project(@PathVariable String key, @RequestParam(defaultValue = "30") int days) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound("Project not found");
        }
        if (!access.permissions(project.get().id(), user.username()).contains("odt.issue.browse")) {
            return Problems.forbidden("Only the members of the project see its issues");
        }
        if (days < 1 || days > MAX_DAYS) {
            return Problems.badRequest("days goes from 1 to " + MAX_DAYS);
        }
        // The issues the user sees, security levels included (ADR-34).
        Map<UUID, IssueSummary> seen = new HashMap<>();
        for (IssueSummary i : issues.ofProject(project.get())) {
            seen.put(i.id(), i);
        }
        UUID projectId = project.get().id();
        ChangeTexts.Texts shown = changeTexts.of(projectId);
        Map<String, String> categories = workflows.statuses(projectId).stream()
                .collect(Collectors.toMap(Workflows.Status::code, Workflows.Status::category));
        Instant since = Instant.now().minus(days, ChronoUnit.DAYS);
        List<ProjectActivity> rows = new ArrayList<>();
        for (IssueChangeEntity c : changes.findByIssueIdInAndChangedAtGreaterThanEqualOrderByChangedAtDescIdAsc(
                seen.keySet(), since, Limit.of(MAX_CHANGES))) {
            IssueSummary i = seen.get(c.issueId());
            boolean created = Changelog.CREATED.equals(c.field());
            rows.add(new ProjectActivity(i.key(), i.summary(), i.status(), shown.status(i.status()),
                    categories.get(i.status()), c.author(), c.changedAt(), created ? CREATED : CHANGE, created ? null : c.field(), created ? null : c.from(),
                    created ? null : c.to(), shown.from(c), shown.to(c), created ? text(CREATED, "created the issue") : null,
                    i.archived()));
        }
        // The values an issue was created with are written at the same instant as its creation: not changes.
        Set<String> creations = new HashSet<>();
        rows.stream().filter(r -> r.kind().equals(CREATED)).forEach(r -> creations.add(r.key() + "@" + r.at()));
        rows.removeIf(r -> r.kind().equals(CHANGE) && creations.contains(r.key() + "@" + r.at()));
        for (IssueComments.Posted p : comments.since(seen.keySet(), since, PROJECT_ROWS)) {
            IssueSummary i = seen.get(p.issueId());
            rows.add(new ProjectActivity(i.key(), i.summary(), i.status(), shown.status(i.status()),
                    categories.get(i.status()), p.author(), p.at(), COMMENTED, null, null, null, null, null,
                    text(COMMENTED, "commented"), i.archived()));
        }
        rows.sort(Comparator.comparing(ProjectActivity::at).reversed());
        return ResponseEntity.ok(rows.size() > PROJECT_ROWS ? rows.subList(0, PROJECT_ROWS) : rows);
    }

    /** What a row of the activity of a project says, in the language of the request. */
    private String text(String kind, String otherwise) {
        try {
            return texts.getMessage("activity." + kind, null, LocaleContextHolder.getLocale());
        } catch (NoSuchMessageException e) {
            return otherwise;
        }
    }
}
