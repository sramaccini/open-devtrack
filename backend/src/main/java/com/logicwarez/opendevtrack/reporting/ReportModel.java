/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.reporting;

import static org.jooq.impl.DSL.count;
import static org.jooq.impl.DSL.select;
import static org.jooq.impl.DSL.sum;

import com.logicwarez.opendevtrack.agile.PlanEvents.IssuePlanned;
import com.logicwarez.opendevtrack.agile.Planning;
import com.logicwarez.opendevtrack.agile.SprintEvents.SprintCompleted;
import com.logicwarez.opendevtrack.agile.SprintEvents.SprintIssue;
import com.logicwarez.opendevtrack.agile.SprintEvents.SprintStarted;
import com.logicwarez.opendevtrack.collaboration.WorkLogEvents.WorkLogChanged;
import com.logicwarez.opendevtrack.collaboration.WorkLogEvents.WorkLogDeleted;
import com.logicwarez.opendevtrack.collaboration.WorkLogEvents.WorkLogged;
import com.logicwarez.opendevtrack.issue.IssueDocument;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueArchived;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueChanged;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueCreated;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueDeleted;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueMoved;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueRestored;
import com.logicwarez.opendevtrack.issue.Issues;
import com.logicwarez.opendevtrack.reporting.Tables.Member;
import com.logicwarez.opendevtrack.reporting.Tables.Result;
import com.logicwarez.opendevtrack.reporting.Tables.ResultPart;
import com.logicwarez.opendevtrack.reporting.Tables.Snapshot;
import com.logicwarez.opendevtrack.reporting.Tables.SnapshotPart;
import com.logicwarez.opendevtrack.reporting.Tables.State;
import com.logicwarez.opendevtrack.reporting.Tables.WorkLog;
import com.logicwarez.opendevtrack.workflow.Workflows;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.jooq.Record2;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Keeps {@code odt_reporting} (ADR-17) from the events of {@code issue} and {@code agile}, after the commit. An issue
 * event rewrites the row of the issue, read again through the public APIs, and the snapshot of the day of its project
 * and of the active sprint; a job writes the snapshot of every project each night, so a day with no event has its row.
 * Writers of one issue, and of the snapshots of one project, take turns on advisory locks. Next to each total, the
 * part of it that comes from the issues of each security level (ADR-34), which a report takes away for a user outside
 * that level. The work logs by day and the issues of each sprint, for the time reports (ADR-36). An archived issue
 * (ADR-39) keeps its rows, for what happened; the snapshot of the day of its project leaves it out.
 */
@Component
class ReportModel {

    private static final Logger log = LoggerFactory.getLogger(ReportModel.class);

    private final DSLContext sql;
    private final Issues issues;
    private final Planning planning;
    private final Workflows workflows;
    private final TransactionTemplate transactions;
    private final ZoneId zone;

    ReportModel(DSLContext sql, Issues issues, Planning planning, Workflows workflows, TransactionTemplate transactions,
                @Value("${odt.reporting.zone:UTC}") String zone) {
        this.sql = sql;
        this.issues = issues;
        this.planning = planning;
        this.workflows = workflows;
        this.transactions = transactions;
        this.zone = ZoneId.of(zone);
    }

    @ApplicationModuleListener
    void on(IssueCreated event) {
        issue(event.issueId(), event.projectId());
    }

    @ApplicationModuleListener
    void on(IssueChanged event) {
        issue(event.issueId(), event.projectId());
    }

    @ApplicationModuleListener
    void on(IssuePlanned event) {
        issue(event.issueId(), event.projectId());
    }

    @ApplicationModuleListener
    void on(IssueArchived event) {
        issue(event.issueId(), event.projectId());
    }

    @ApplicationModuleListener
    void on(IssueRestored event) {
        issue(event.issueId(), event.projectId());
    }

    /**
     * An issue moved to another project (ADR-27): its state follows it, and the source counts without it from today; the
     * snapshots of the past stay with the source, as they were true on their day.
     */
    @ApplicationModuleListener
    void on(IssueMoved event) {
        issue(event.issueId(), event.toProject());
        snapshot(event.fromProject());
    }

    @ApplicationModuleListener
    void on(IssueDeleted event) {
        lock("issue:" + event.issueId());
        sql.deleteFrom(State.TABLE).where(State.ISSUE_ID.eq(event.issueId())).execute();
        sql.deleteFrom(WorkLog.TABLE).where(WorkLog.ISSUE_ID.eq(event.issueId())).execute();
        sql.deleteFrom(Member.TABLE).where(Member.ISSUE_ID.eq(event.issueId())).execute();
        snapshot(event.projectId());
    }

    @ApplicationModuleListener
    void on(SprintStarted event) {
        lock("project:" + event.projectId());
        sql.deleteFrom(Result.TABLE).where(Result.SPRINT_ID.eq(event.sprintId())).execute();
        sql.deleteFrom(ResultPart.TABLE).where(ResultPart.SPRINT_ID.eq(event.sprintId())).execute();
        sql.insertInto(Result.TABLE)
                .set(Result.SPRINT_ID, event.sprintId())
                .set(Result.PROJECT_ID, event.projectId())
                .set(Result.NAME, event.name())
                .set(Result.STARTS_ON, event.startsOn())
                .set(Result.ENDS_ON, event.endsOn())
                .set(Result.COMMITTED_POINTS, event.committedPoints())
                .execute();
        Map<UUID, Integer> committed = new HashMap<>();
        Map<UUID, UUID> levels = levels(event.issues());
        for (SprintIssue i : event.issues()) {
            UUID level = levels.get(i.issueId());
            if (level != null) {
                committed.merge(level, i.points(), Integer::sum);
            }
        }
        committed.forEach((level, points) -> sql.insertInto(ResultPart.TABLE)
                .set(ResultPart.SPRINT_ID, event.sprintId())
                .set(ResultPart.SECURITY_LEVEL_ID, level)
                .set(ResultPart.COMMITTED_POINTS, points)
                .execute());
        members(event.sprintId(), event.projectId(), event.issues());
        snapshot(event.projectId());
    }

    /**
     * The last day of the sprint is written from the event: its issues done leave the sprint at the completion, so
     * counting the issues still in it would give nothing left. Then the sprint is no longer active.
     */
    @ApplicationModuleListener
    void on(SprintCompleted event) {
        lock("project:" + event.projectId());
        sql.update(Result.TABLE)
                .set(Result.DONE_POINTS, event.donePoints())
                .set(Result.CARRIED_POINTS, event.carriedPoints())
                .set(Result.COMPLETED_AT, event.at().atOffset(ZoneOffset.UTC))
                .where(Result.SPRINT_ID.eq(event.sprintId()))
                .execute();
        members(event.sprintId(), event.projectId(), event.issues());
        Map<UUID, UUID> levels = levels(event.issues());
        // For each level: the issues carried and done, the points carried and done.
        Map<UUID, int[]> parts = new HashMap<>();
        for (SprintIssue i : event.issues()) {
            UUID level = levels.get(i.issueId());
            if (level != null) {
                int[] p = parts.computeIfAbsent(level, l -> new int[4]);
                p[i.done() ? 1 : 0]++;
                p[i.done() ? 3 : 2] += i.points();
            }
        }
        sql.update(ResultPart.TABLE).set(ResultPart.DONE_POINTS, 0).set(ResultPart.CARRIED_POINTS, 0)
                .where(ResultPart.SPRINT_ID.eq(event.sprintId())).execute();
        Map<UUID, int[]> lastDay = new HashMap<>();
        parts.forEach((level, p) -> {
            sql.insertInto(ResultPart.TABLE)
                    .set(ResultPart.SPRINT_ID, event.sprintId())
                    .set(ResultPart.SECURITY_LEVEL_ID, level)
                    .set(ResultPart.COMMITTED_POINTS, 0)
                    .set(ResultPart.DONE_POINTS, p[3])
                    .set(ResultPart.CARRIED_POINTS, p[2])
                    .onConflict(ResultPart.SPRINT_ID, ResultPart.SECURITY_LEVEL_ID).doUpdate()
                    .set(ResultPart.DONE_POINTS, p[3])
                    .set(ResultPart.CARRIED_POINTS, p[2])
                    .execute();
            lastDay.put(level, new int[] {p[0], 0, p[1], p[2]});
        });
        write(event.projectId(), event.sprintId(), today(), event.carried(), 0, event.done(), event.carriedPoints(),
                lastDay);
    }

    @ApplicationModuleListener
    void on(WorkLogged event) {
        workLog(event.workLogId(), event.issueId(), event.author(), event.startedAt(), event.minutes());
    }

    @ApplicationModuleListener
    void on(WorkLogChanged event) {
        workLog(event.workLogId(), event.issueId(), event.author(), event.startedAt(), event.minutes());
    }

    @ApplicationModuleListener
    void on(WorkLogDeleted event) {
        lock("issue:" + event.issueId());
        sql.deleteFrom(WorkLog.TABLE).where(WorkLog.WORKLOG_ID.eq(event.workLogId())).execute();
    }

    /** The row of a work log as it is now; its project and level are those of its issue, in {@code issue_state}. */
    private void workLog(UUID id, UUID issueId, String author, Instant startedAt, int minutes) {
        lock("issue:" + issueId);
        LocalDate day = startedAt.atZone(zone).toLocalDate();
        sql.insertInto(WorkLog.TABLE)
                .set(WorkLog.WORKLOG_ID, id)
                .set(WorkLog.ISSUE_ID, issueId)
                .set(WorkLog.AUTHOR, author)
                .set(WorkLog.DAY, day)
                .set(WorkLog.MINUTES, minutes)
                .onConflict(WorkLog.WORKLOG_ID).doUpdate()
                .set(WorkLog.DAY, day)
                .set(WorkLog.MINUTES, minutes)
                .execute();
    }

    /**
     * The issues of a sprint, as the event of its start or of its completion gives them. One the completion does not
     * name stays too when it is archived now and still of the project: it left the sprint at the archive, and the time
     * logged on it does not leave with it (ADR-39). The issue itself is asked, as the listeners of the archive may not
     * have run yet.
     */
    private void members(UUID sprintId, UUID projectId, List<SprintIssue> of) {
        List<UUID> named = of == null ? List.of() : of.stream().map(SprintIssue::issueId).toList();
        List<UUID> gone = sql.select(Member.ISSUE_ID).from(Member.TABLE)
                .where(Member.SPRINT_ID.eq(sprintId)).and(Member.ISSUE_ID.notIn(named))
                .fetch(Member.ISSUE_ID).stream()
                .filter(id -> issues.document(id)
                        .filter(i -> i.archivedAt() != null && i.projectId().equals(projectId)).isEmpty())
                .toList();
        sql.deleteFrom(Member.TABLE).where(Member.SPRINT_ID.eq(sprintId)).and(Member.ISSUE_ID.in(gone)).execute();
        named.forEach(id -> sql.insertInto(Member.TABLE).set(Member.SPRINT_ID, sprintId).set(Member.ISSUE_ID, id)
                .onConflictDoNothing().execute());
    }

    /** Each night the snapshot of every project with issues, each in its own transaction. */
    @Scheduled(cron = "${odt.reporting.snapshot-cron:0 5 0 * * *}", zone = "${odt.reporting.zone:UTC}")
    void nightly() {
        List<UUID> projects = sql.selectDistinct(State.PROJECT_ID).from(State.TABLE).fetch(State.PROJECT_ID);
        for (UUID project : projects) {
            try {
                transactions.executeWithoutResult(status -> snapshot(project));
            } catch (RuntimeException e) {
                log.warn("Snapshot of project {} not written: {}", project, e.getMessage());
            }
        }
    }

    /** Writes the row of the issue as it is now and the snapshot of its project, in the transaction of the caller. */
    void issue(UUID issueId, UUID projectId) {
        lock("issue:" + issueId);
        Optional<IssueDocument> found = issues.document(issueId);
        Record2<java.time.LocalDate, java.time.LocalDate> before = sql.select(State.STARTED_ON, State.RESOLVED_ON)
                .from(State.TABLE).where(State.ISSUE_ID.eq(issueId)).fetchOne();
        sql.deleteFrom(State.TABLE).where(State.ISSUE_ID.eq(issueId)).execute();
        if (found.isPresent()) {
            IssueDocument issue = found.get();
            Optional<Planning.IssuePlan> plan = planning.of(issueId);
            String category = workflows.statuses(issue.projectId()).stream()
                    .filter(s -> s.code().equals(issue.status())).map(Workflows.Status::category).findFirst().orElse("todo");
            LocalDate day = issue.updatedAt().atZone(zone).toLocalDate();
            LocalDate started = before == null ? null : before.value1();
            if (started == null && category.equals("in_progress")) {
                started = day;
            }
            LocalDate resolved = before == null ? null : before.value2();
            resolved = category.equals("done") ? (resolved == null ? day : resolved) : null;
            sql.insertInto(State.TABLE)
                    .set(State.ISSUE_ID, issueId)
                    .set(State.TENANT_ID, issue.tenantId())
                    .set(State.PROJECT_ID, issue.projectId())
                    .set(State.TYPE, issue.type())
                    .set(State.PRIORITY, issue.priority())
                    .set(State.STATUS, issue.status())
                    .set(State.CATEGORY, category)
                    .set(State.ASSIGNEE, issue.assignee())
                    .set(State.POINTS, plan.map(Planning.IssuePlan::points).orElse(null))
                    .set(State.SPRINT_ID, plan.map(Planning.IssuePlan::sprintId).orElse(null))
                    .set(State.CREATED_ON, issue.createdAt().atZone(zone).toLocalDate())
                    .set(State.STARTED_ON, started)
                    .set(State.RESOLVED_ON, resolved)
                    .set(State.SECURITY_LEVEL_ID, issue.securityLevelId())
                    .set(State.REPORTER, issue.reporter())
                    .set(State.ORIGINAL_ESTIMATE, issue.originalEstimate())
                    .set(State.REMAINING_ESTIMATE, issue.remainingEstimate())
                    .set(State.UPDATED_ON, day)
                    .set(State.DUE_ON, issue.dueOn())
                    .set(State.ARCHIVED, issue.archivedAt() != null)
                    .execute();
            sprint(issueId, issue.projectId(), plan.map(Planning.IssuePlan::sprintId).orElse(null),
                    issue.archivedAt() != null);
        }
        snapshot(projectId);
    }

    /**
     * The issue in the active sprint of its project it is planned in, and out of any other: under the lock of the
     * project, as the events of the sprints write the same rows. The issues of a completed sprint stay as its
     * completion left them; an issue moved out of an active sprint of another project leaves it at its completion. An
     * archived one is taken out of none (ADR-39): its time stays in the sprint it left at the archive.
     */
    private void sprint(UUID issueId, UUID projectId, UUID planned, boolean archived) {
        lock("project:" + projectId);
        if (!archived) {
            Condition others = Member.SPRINT_ID.in(select(Result.SPRINT_ID).from(Result.TABLE)
                    .where(Result.PROJECT_ID.eq(projectId)).and(Result.COMPLETED_AT.isNull()));
            sql.deleteFrom(Member.TABLE).where(Member.ISSUE_ID.eq(issueId))
                    .and(planned == null ? others : others.and(Member.SPRINT_ID.ne(planned)))
                    .execute();
        }
        if (planned != null
                && sql.fetchExists(Result.TABLE, Result.SPRINT_ID.eq(planned).and(Result.COMPLETED_AT.isNull()))) {
            sql.insertInto(Member.TABLE).set(Member.SPRINT_ID, planned).set(Member.ISSUE_ID, issueId)
                    .onConflictDoNothing().execute();
        }
    }

    /**
     * The snapshot of today of the project and of its active sprint, from the rows of the issues. The project counts
     * what there is, without the archived ones (ADR-39); the sprint counts those still in it, the done ones.
     */
    void snapshot(UUID projectId) {
        lock("project:" + projectId);
        LocalDate today = today();
        tally(projectId, null, State.PROJECT_ID.eq(projectId).and(State.ARCHIVED.isFalse()), today);
        sql.select(Result.SPRINT_ID).from(Result.TABLE)
                .where(Result.PROJECT_ID.eq(projectId)).and(Result.COMPLETED_AT.isNull())
                .fetchOptional(Result.SPRINT_ID)
                .ifPresent(sprint -> tally(projectId, sprint, State.SPRINT_ID.eq(sprint), today));
    }

    private void tally(UUID projectId, UUID sprintId, Condition issuesOf, LocalDate day) {
        int todo = 0;
        int inProgress = 0;
        int done = 0;
        int remaining = 0;
        for (Record r : sql.select(State.CATEGORY, count(), sum(State.POINTS)).from(State.TABLE).where(issuesOf)
                .groupBy(State.CATEGORY).fetch()) {
            int n = r.get(1, Integer.class);
            Integer points = r.get(2, Integer.class);
            switch (r.get(State.CATEGORY)) {
                case "done" -> done = n;
                case "in_progress" -> inProgress = n;
                default -> todo = n;
            }
            if (!"done".equals(r.get(State.CATEGORY)) && points != null) {
                remaining += points;
            }
        }
        Map<UUID, int[]> parts = new HashMap<>();
        for (Record r : sql.select(State.SECURITY_LEVEL_ID, State.CATEGORY, count(), sum(State.POINTS)).from(State.TABLE)
                .where(issuesOf).and(State.SECURITY_LEVEL_ID.isNotNull())
                .groupBy(State.SECURITY_LEVEL_ID, State.CATEGORY).fetch()) {
            int[] p = parts.computeIfAbsent(r.get(State.SECURITY_LEVEL_ID), l -> new int[4]);
            int n = r.get(2, Integer.class);
            Integer points = r.get(3, Integer.class);
            switch (r.get(State.CATEGORY)) {
                case "done" -> p[2] = n;
                case "in_progress" -> p[1] = n;
                default -> p[0] = n;
            }
            if (!"done".equals(r.get(State.CATEGORY)) && points != null) {
                p[3] += points;
            }
        }
        write(projectId, sprintId, day, todo, inProgress, done, remaining, parts);
    }

    /** The issues among these that have a security level, with it, by their id. */
    private Map<UUID, UUID> levels(List<SprintIssue> issues) {
        Map<UUID, UUID> levels = new HashMap<>();
        if (issues == null || issues.isEmpty()) {
            return levels;
        }
        sql.select(State.ISSUE_ID, State.SECURITY_LEVEL_ID).from(State.TABLE)
                .where(State.ISSUE_ID.in(issues.stream().map(SprintIssue::issueId).toList()))
                .and(State.SECURITY_LEVEL_ID.isNotNull())
                .forEach(r -> levels.put(r.value1(), r.value2()));
        return levels;
    }

    /** {@code parts}: for each level, todo, in progress, done and the remaining points of its issues. */
    private void write(UUID projectId, UUID sprintId, LocalDate day, int todo, int inProgress, int done, int remaining,
                       Map<UUID, int[]> parts) {
        sql.deleteFrom(SnapshotPart.TABLE)
                .where(SnapshotPart.PROJECT_ID.eq(projectId))
                .and(sprintId == null ? SnapshotPart.SPRINT_ID.isNull() : SnapshotPart.SPRINT_ID.eq(sprintId))
                .and(SnapshotPart.DAY.eq(day))
                .execute();
        parts.forEach((level, p) -> sql.insertInto(SnapshotPart.TABLE)
                .set(SnapshotPart.PROJECT_ID, projectId)
                .set(SnapshotPart.SPRINT_ID, sprintId)
                .set(SnapshotPart.DAY, day)
                .set(SnapshotPart.SECURITY_LEVEL_ID, level)
                .set(SnapshotPart.TODO, p[0])
                .set(SnapshotPart.IN_PROGRESS, p[1])
                .set(SnapshotPart.DONE, p[2])
                .set(SnapshotPart.REMAINING_POINTS, p[3])
                .execute());
        sql.deleteFrom(Snapshot.TABLE)
                .where(Snapshot.PROJECT_ID.eq(projectId))
                .and(sprintId == null ? Snapshot.SPRINT_ID.isNull() : Snapshot.SPRINT_ID.eq(sprintId))
                .and(Snapshot.DAY.eq(day))
                .execute();
        sql.insertInto(Snapshot.TABLE)
                .set(Snapshot.PROJECT_ID, projectId)
                .set(Snapshot.SPRINT_ID, sprintId)
                .set(Snapshot.DAY, day)
                .set(Snapshot.TODO, todo)
                .set(Snapshot.IN_PROGRESS, inProgress)
                .set(Snapshot.DONE, done)
                .set(Snapshot.REMAINING_POINTS, remaining)
                .execute();
    }

    private LocalDate today() {
        return LocalDate.now(zone);
    }

    /** Until the commit: listeners run concurrently, and a rebuild must not read before another one commits. */
    private void lock(String key) {
        sql.execute("select pg_advisory_xact_lock(hashtextextended(?, 0))", "reporting:" + key);
    }
}
