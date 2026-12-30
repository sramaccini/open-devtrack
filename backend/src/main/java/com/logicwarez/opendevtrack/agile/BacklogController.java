/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.agile;

import com.logicwarez.opendevtrack.agile.AgileApi.ColumnRow;
import com.logicwarez.opendevtrack.agile.AgileApi.MoveRequest;
import com.logicwarez.opendevtrack.agile.AgileApi.PlanManyRequest;
import com.logicwarez.opendevtrack.agile.AgileApi.PlanRequest;
import com.logicwarez.opendevtrack.agile.AgileApi.PlanView;
import com.logicwarez.opendevtrack.agile.Scopes.Scope;
import com.logicwarez.opendevtrack.issue.ArchivedIssues;
import com.logicwarez.opendevtrack.issue.IssueRef;
import com.logicwarez.opendevtrack.issue.Issues;
import com.logicwarez.opendevtrack.platform.ApiDoc;
import com.logicwarez.opendevtrack.platform.Problems;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The planning of a project (ADR-15, ADR-26). The backlog screen is a search: its rows go into a sprint not completed,
 * or back to the backlog ({@code odt.sprint.manage}), chosen among the columns here (the active sprint first, then the
 * planned ones, the backlog last); they also go to the top or the bottom of the one order of the project, or between
 * two issues ({@code odt.issue.edit}). Here also the plan of one issue: its sprint and its story points.
 */
@RestController
@Transactional(readOnly = true)
@PreAuthorize("hasAuthority('odt.project.browse')")
class BacklogController {

    static final String BACKLOG = "backlog";
    static final Set<String> ENDS = Set.of("top", "bottom");
    /** The most issues planned at once: a page of the backlog table is 50. */
    static final int MANY = 200;

    private final Scopes scopes;
    private final Plans plans;
    private final Issues issues;
    private final PlanRepository planRepository;
    private final SprintRepository sprints;
    private final Texts texts;
    private final ArchivedIssues archived;

    BacklogController(Scopes scopes, Plans plans, Issues issues, PlanRepository planRepository,
                      SprintRepository sprints, Texts texts, ArchivedIssues archived) {
        this.archived = archived;
        this.scopes = scopes;
        this.plans = plans;
        this.issues = issues;
        this.planRepository = planRepository;
        this.sprints = sprints;
        this.texts = texts;
    }

    @ApiDoc(value = "The columns of the backlog: the sprints not completed, then the backlog",
            answer = ColumnRow.class, list = true, project = "odt.issue.browse")
    @GetMapping("/api/projects/{key}/backlog/columns")
    ResponseEntity<?> columns(@PathVariable String key) {
        Optional<Scope> scope = member(key);
        if (scope.isEmpty()) {
            return notVisible(key);
        }
        List<ColumnRow> rows = new ArrayList<>();
        for (SprintEntity s : plans.open(scope.get().projectId())) {
            rows.add(new ColumnRow(s.id().toString(), s.name(), s.is(SprintEntity.ACTIVE) ? "primary" : null, null));
        }
        rows.add(new ColumnRow(BACKLOG, texts.backlog(), null, null));
        return ResponseEntity.ok(rows);
    }

    /** A card dropped on a sprint or on the backlog, between two cards; or an issue sent to the top or the bottom. */
    @ApiDoc(value = "Moves an issue to a sprint or the backlog, between two others, or to the top or the bottom",
            answer = Map.class, project = {"odt.sprint.manage", "odt.issue.edit"})
    @PostMapping("/api/projects/{key}/backlog/cards/{issueKey}/move")
    @Transactional
    ResponseEntity<?> move(@PathVariable String key, @PathVariable String issueKey, @RequestBody MoveRequest request) {
        Optional<Scope> scope = member(key);
        if (scope.isEmpty()) {
            return notVisible(key);
        }
        Optional<IssueRef> issue = issue(issueKey, scope.get());
        if (issue.isEmpty()) {
            return Problems.notFound("Issue not found");
        }
        if (present(request.to())) {
            if (!ENDS.contains(request.to())) {
                return Problems.badRequest("An issue moves to the top or the bottom");
            }
            if (!scope.get().can(Scopes.RANK)) {
                return Problems.forbidden("Only a developer or an admin of the project changes the order of the issues");
            }
            // The row of the issue first, then the lock of the project, as an edit of the issue takes them.
            Optional<ResponseEntity<?>> refused = archived.refuse(ArchivedIssues.Lock.BESIDE, issue.get());
            if (refused.isPresent()) {
                return refused.get();
            }
            planRepository.lock(scope.get().projectId());
            plans.end(plans.plan(issue.get().id(), scope.get().projectId()), request.to().equals("top"));
            return ResponseEntity.ok(Map.of("to", request.to()));
        }
        Map<String, SprintEntity> open = plans.open(scope.get().projectId()).stream()
                .collect(Collectors.toMap(s -> s.id().toString(), Function.identity()));
        String column = request.column() == null ? "" : request.column();
        if (!column.equals(BACKLOG) && !open.containsKey(column)) {
            return Problems.badRequest("No sprint not completed with this id in the project");
        }
        boolean placed = present(request.beforeId()) || present(request.afterId());
        Optional<ResponseEntity<?>> refused = archived.refuse(ArchivedIssues.Lock.BESIDE, issue.get());
        if (refused.isPresent()) {
            return refused.get();
        }
        // Before the sprint writes the row: every change of a plan takes the lock first, then the row
        planRepository.lock(scope.get().projectId());
        PlanEntity plan = plans.plan(issue.get().id(), scope.get().projectId());
        SprintEntity to = open.get(column);
        boolean replanned = !Objects.equals(plan.sprintId(), to == null ? null : to.id());
        if (replanned && !scope.get().can(Scopes.SPRINTS)) {
            return Problems.forbidden("Only a developer or an admin of the project plans the sprints");
        }
        if (placed && !scope.get().can(Scopes.RANK)) {
            return Problems.forbidden("Only a developer or an admin of the project changes the order of the issues");
        }
        if (replanned) {
            plans.sprint(plan, to, Instant.now());
        }
        if (placed) {
            plans.place(plan, neighbour(request.beforeId(), scope.get()), neighbour(request.afterId(), scope.get()));
        }
        return ResponseEntity.ok(Map.of("column", column));
    }

    /** The rows chosen in the backlog, into one sprint or back to the backlog: all of them, or none. */
    @ApiDoc(value = "Moves issues of the project to a sprint not completed or to the backlog",
            answer = Map.class, project = "odt.sprint.manage")
    @PostMapping("/api/projects/{key}/backlog/plan")
    @Transactional
    ResponseEntity<?> planMany(@PathVariable String key, @RequestBody PlanManyRequest request) {
        Optional<Scope> scope = member(key);
        if (scope.isEmpty()) {
            return notVisible(key);
        }
        if (!scope.get().can(Scopes.SPRINTS)) {
            return Problems.forbidden("Only a developer or an admin of the project plans the sprints");
        }
        List<String> keys = request.issues() == null ? List.of() : request.issues().stream().distinct().toList();
        if (keys.isEmpty() || keys.size() > MANY) {
            return Problems.badRequest("From 1 to " + MANY + " issues are planned at once");
        }
        Map<String, SprintEntity> open = plans.open(scope.get().projectId()).stream()
                .collect(Collectors.toMap(s -> s.id().toString(), Function.identity()));
        String column = request.column() == null ? "" : request.column();
        if (!column.equals(BACKLOG) && !open.containsKey(column)) {
            return Problems.badRequest("No sprint not completed with this id in the project");
        }
        List<IssueRef> chosen = new ArrayList<>();
        for (String issueKey : keys) {
            Optional<IssueRef> issue = issue(issueKey, scope.get());
            if (issue.isEmpty()) {
                return Problems.badRequest("The issue " + issueKey + " is not in the project " + key);
            }
            chosen.add(issue.get());
        }
        SprintEntity to = open.get(column);
        Instant now = Instant.now();
        int moved = 0;
        // Every row in one call, before the lock of the project: an archived issue refuses them all.
        List<UUID> ids = chosen.stream().map(IssueRef::id).toList();
        Set<UUID> readOnly = archived.among(ArchivedIssues.Lock.BESIDE, ids);
        Optional<IssueRef> first = chosen.stream().filter(i -> readOnly.contains(i.id())).findFirst();
        if (first.isPresent()) {
            return Problems.conflict(first.get().key() + " is archived: restore it first");
        }
        if (!archived.stillIn(scope.get().projectId(), ids)) {
            return Problems.changedMeanwhile();
        }
        planRepository.lock(scope.get().projectId());
        // In one order everywhere: the search rows are locked one by one before the commit
        chosen.sort(Comparator.comparing(IssueRef::id));
        for (IssueRef issue : chosen) {
            PlanEntity plan = plans.plan(issue.id(), scope.get().projectId());
            if (!Objects.equals(plan.sprintId(), to == null ? null : to.id())) {
                plans.sprint(plan, to, now);
                moved++;
            }
        }
        return ResponseEntity.ok(Map.of("column", column, "moved", moved));
    }

    /** The plan of an issue: its story points and its sprint not completed. */
    @ApiDoc(value = "The estimate and the sprint of an issue", answer = PlanView.class, project = "odt.issue.browse")
    @GetMapping("/api/issues/{issueKey}/plan")
    ResponseEntity<?> plan(@PathVariable String issueKey) {
        Optional<IssueRef> issue = issues.find(issueKey);
        Optional<Scope> scope = issue.flatMap(i -> scopes.of(i.projectId()));
        if (scope.isEmpty()) {
            return Problems.notFound("Issue not found");
        }
        if (!scope.get().can(Scopes.BROWSE)) {
            return Problems.forbidden("Only the members of the project see its issues");
        }
        Optional<PlanEntity> plan = planRepository.findById(issue.get().id());
        return ResponseEntity.ok(view(scope.get(), plan.orElse(null), issue.get().archived()));
    }

    @ApiDoc(value = "Sets the estimate of an issue, in story points",
            answer = PlanView.class, project = "odt.issue.edit")
    @PutMapping("/api/issues/{issueKey}/plan")
    @Transactional
    ResponseEntity<?> points(@PathVariable String issueKey, @RequestBody PlanRequest request) {
        Optional<IssueRef> issue = issues.find(issueKey);
        Optional<Scope> scope = issue.flatMap(i -> scopes.of(i.projectId()));
        if (scope.isEmpty()) {
            return Problems.notFound("Issue not found");
        }
        if (!scope.get().can(Scopes.RANK)) {
            return Problems.forbidden("Only a developer or an admin of the project estimates issues");
        }
        Optional<ResponseEntity<?>> refused = archived.refuse(ArchivedIssues.Lock.BESIDE, issue.get());
        if (refused.isPresent()) {
            return refused.get();
        }
        if (request.points() != null && (request.points() < 0 || request.points() > 999)) {
            return Problems.badRequest("The story points are from 0 to 999");
        }
        if (request.points() != null && issues.subtask(issue.get().id())) {
            return Problems.badRequest("A subtask has no story points: its parent has them (ADR-28)");
        }
        if (request.points() == null && issues.pointsRequired(issue.get().id())) {
            return Problems.invalidFields("Some fields are not valid",
                    List.of(new Problems.FieldError("/points", "fieldRequired")));
        }
        // The lock first: two saves cannot both pass the comparison, and two first saves cannot write over each other
        // (saving an entity that has an id is a merge).
        planRepository.lock(scope.get().projectId());
        PlanEntity plan = plans.plan(issue.get().id(), scope.get().projectId());
        if (request.version() != null && request.version() != plan.pointsVersion()) {
            return Problems.changedMeanwhile();
        }
        plan.points(request.points());
        planRepository.save(plan);
        plans.planned(plan);
        return ResponseEntity.ok(view(scope.get(), plan, false));
    }

    private PlanView view(Scope scope, PlanEntity plan, boolean readOnly) {
        Optional<SprintEntity> sprint = plan == null || plan.sprintId() == null ? Optional.empty()
                : sprints.findById(plan.sprintId());
        return new PlanView(plan == null ? null : plan.points(), sprint.map(SprintEntity::name).orElse(null),
                sprint.map(SprintEntity::state).orElse(null), sprint.map(s -> s.id().toString()).orElse(BACKLOG),
                plan == null ? 0 : plan.pointsVersion(),
                Map.of("edit", !readOnly && scope.can(Scopes.RANK), "plan", !readOnly && scope.can(Scopes.SPRINTS)));
    }

    private Optional<Scope> member(String key) {
        return scopes.of(key).filter(s -> s.can(Scopes.BROWSE));
    }

    private ResponseEntity<?> notVisible(String key) {
        return scopes.of(key).isEmpty() ? Problems.notFound(Scopes.NOT_FOUND) : Problems.forbidden(Scopes.NOT_A_MEMBER);
    }

    private Optional<IssueRef> issue(String issueKey, Scope scope) {
        return issues.find(issueKey).filter(i -> i.projectId().equals(scope.projectId()));
    }

    private static boolean present(String issueKey) {
        return issueKey != null && !issueKey.isBlank() && !issueKey.equals("null");
    }

    private Optional<PlanEntity> neighbour(String issueKey, Scope scope) {
        if (!present(issueKey)) {
            return Optional.empty();
        }
        return issue(issueKey, scope).map(i -> plans.plan(i.id(), scope.projectId()));
    }
}
