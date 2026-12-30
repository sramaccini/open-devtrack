/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.agile;

import com.logicwarez.opendevtrack.agile.PlanEvents.IssuePlanned;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueArchived;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueChanged;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueCreated;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueDeleted;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueMoved;
import com.logicwarez.opendevtrack.issue.Issues;
import com.logicwarez.opendevtrack.project.ProjectCreated;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The plan of the issues (ADR-15): the one order of a project, the sprint of each issue and what the active sprint
 * held. It listens inside the transactions of the module issue and of the module project, not after them: a new issue
 * is on the boards at once, and a new project has its board.
 */
@Service
@Transactional
class Plans {

    static final String DEFAULT_BOARD = "Board";

    private final PlanRepository plans;
    private final SprintRepository sprints;
    private final SprintIssueRepository history;
    private final BoardRepository boards;
    private final ApplicationEventPublisher events;
    private final Issues issues;
    private final Cards cards;

    Plans(PlanRepository plans, SprintRepository sprints, SprintIssueRepository history, BoardRepository boards,
          ApplicationEventPublisher events, Issues issues, Cards cards) {
        this.issues = issues;
        this.cards = cards;
        this.events = events;
        this.plans = plans;
        this.sprints = sprints;
        this.history = history;
        this.boards = boards;
    }

    /** A new project gets a kanban board with one column per status of its workflow. */
    @EventListener
    void on(ProjectCreated event) {
        boards.save(new BoardEntity(event.projectId(), DEFAULT_BOARD, "kanban", "none", List.of(), null, event.at()));
    }

    /** A new issue goes to the bottom of the order, in the backlog. */
    @EventListener
    void on(IssueCreated event) {
        plan(event.issueId(), event.projectId());
    }

    /** An issue that becomes a subtask loses its story points (ADR-28): its parent has them. */
    @EventListener
    void on(IssueChanged event) {
        if (event.changes().stream().noneMatch(c -> "type".equals(c.field()) && "subtask".equals(c.to()))) {
            return;
        }
        plans.lock(event.projectId());
        plans.findById(event.issueId()).filter(p -> p.points() != null).ifPresent(p -> {
            p.points(null);
            plans.save(p);
            planned(p);
        });
    }

    @EventListener
    void on(IssueDeleted event) {
        plans.lock(event.projectId());
        plans.findById(event.issueId()).ifPresent(p -> {
            sprint(p, null, event.at());
            plans.delete(p);
        });
    }

    /**
     * An archived issue leaves its sprint (ADR-39): a planned one, or the active one when it is not done; a done one
     * stays to be counted at the completion. Its place and its points stay for the restore, which changes nothing here.
     * In the transaction of the archive.
     */
    @EventListener
    void on(IssueArchived event) {
        plans.lock(event.projectId());
        plans.findById(event.issueId()).filter(p -> p.sprintId() != null).ifPresent(p -> {
            if (sprints.findById(p.sprintId()).filter(s -> s.is(SprintEntity.ACTIVE)).isPresent()) {
                Issues.State state = issues.states(List.of(p.issueId())).get(p.issueId());
                if (cards.done(p.projectId()).contains(state.status())) {
                    return;
                }
            }
            sprint(p, null, event.at());
        });
    }

    /**
     * An issue moved to another project (ADR-27) leaves its sprint and goes to the bottom of the backlog of the target,
     * with its points; in the transaction of the move.
     */
    @EventListener
    void on(IssueMoved event) {
        // Both projects before any row, in one order: two moves the other way round do not wait for each other
        Stream.of(event.fromProject(), event.toProject()).sorted().forEach(plans::lock);
        PlanEntity plan = plan(event.issueId(), event.fromProject());
        sprint(plan, null, event.at());
        plan.project(event.toProject(), Rank.after(plans.last(event.toProject()).orElse(null)));
        plans.save(plan);
        planned(plan);
    }

    /** The plan of the issue; one at the bottom of the order for an issue without one. */
    PlanEntity plan(UUID issueId, UUID projectId) {
        return plans.findById(issueId).orElseGet(() -> {
            plans.lock(projectId);
            // Someone else may have made it while this transaction waited for the lock
            return plans.findById(issueId).orElseGet(() -> {
                PlanEntity created = plans.save(new PlanEntity(issueId, projectId, Rank.after(plans.last(projectId).orElse(null))));
                planned(created);
                return created;
            });
        });
    }

    /**
     * Puts the issue just after {@code before}, or just before {@code after} when there is no {@code before}: the cards
     * that will be around it on a board or in the backlog. With neither, it keeps its place.
     */
    void place(PlanEntity plan, Optional<PlanEntity> before, Optional<PlanEntity> after) {
        if (before.isEmpty() && after.isEmpty()) {
            return;
        }
        plans.lock(plan.projectId());
        String rank;
        if (before.isPresent()) {
            String low = before.get().rank();
            rank = Rank.between(low, plans.next(plan.projectId(), low, plan.issueId()).orElse(null));
        } else {
            String high = after.get().rank();
            rank = Rank.between(plans.previous(plan.projectId(), high, plan.issueId()).orElse(null), high);
        }
        plan.rank(rank);
        plans.saveAndFlush(plan);
        planned(plan);
    }

    /** Puts the issue first ({@code top}) or last in the order of its project (ADR-26). */
    void end(PlanEntity plan, boolean top) {
        plans.lock(plan.projectId());
        Optional<String> edge = top ? plans.first(plan.projectId(), plan.issueId())
                : plans.last(plan.projectId(), plan.issueId());
        if (edge.isEmpty()) {
            return;
        }
        plan.rank(top ? Rank.before(edge.get()) : Rank.after(edge.get()));
        plans.saveAndFlush(plan);
        planned(plan);
    }

    /** Moves the issue into a sprint (none: the backlog), and keeps what the active sprint holds. */
    void sprint(PlanEntity plan, SprintEntity sprint, Instant now) {
        UUID to = sprint == null ? null : sprint.id();
        if (java.util.Objects.equals(plan.sprintId(), to)) {
            return;
        }
        if (plan.sprintId() != null) {
            history.findBySprintIdAndIssueIdAndRemovedAtIsNull(plan.sprintId(), plan.issueId())
                    .ifPresent(h -> h.out(SprintIssueEntity.REMOVED, now));
        }
        if (sprint != null && sprint.is(SprintEntity.ACTIVE)) {
            history.save(new SprintIssueEntity(sprint.id(), plan.issueId(), plan.points(), now));
        }
        plan.sprint(to);
        plans.save(plan);
        planned(plan);
    }

    /** Tells the other modules that the plan of the issue changed (ADR-16). */
    void planned(PlanEntity plan) {
        events.publishEvent(new IssuePlanned(plan.issueId(), plan.projectId()));
    }

    /** The sprints not completed of the project: the active one first, then the planned ones, the oldest first. */
    List<SprintEntity> open(UUID projectId) {
        return sprints.findByProjectIdAndStateInOrderByCreatedAtAscIdAsc(projectId,
                        List.of(SprintEntity.ACTIVE, SprintEntity.PLANNED)).stream()
                .sorted((a, b) -> Boolean.compare(b.is(SprintEntity.ACTIVE), a.is(SprintEntity.ACTIVE))).toList();
    }

    /** The active sprint of the project, if there is one. */
    Optional<SprintEntity> active(UUID projectId) {
        return sprints.findByProjectIdAndState(projectId, SprintEntity.ACTIVE);
    }
}
