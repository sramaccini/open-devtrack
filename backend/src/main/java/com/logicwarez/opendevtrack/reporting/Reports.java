/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.reporting;

import static org.jooq.impl.DSL.count;
import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.percentileCont;
import static org.jooq.impl.DSL.sum;
import static org.jooq.impl.DSL.trueCondition;

import com.logicwarez.opendevtrack.access.SecurityLevels;
import com.logicwarez.opendevtrack.issue.IssueDocument;
import com.logicwarez.opendevtrack.issue.Issues;
import com.logicwarez.opendevtrack.reporting.Tables.Member;
import com.logicwarez.opendevtrack.reporting.Tables.Result;
import com.logicwarez.opendevtrack.reporting.Tables.ResultPart;
import com.logicwarez.opendevtrack.reporting.Tables.Snapshot;
import com.logicwarez.opendevtrack.reporting.Tables.SnapshotPart;
import com.logicwarez.opendevtrack.reporting.Tables.State;
import com.logicwarez.opendevtrack.reporting.Tables.WorkLog;
import com.logicwarez.opendevtrack.workflow.Labels;
import com.logicwarez.opendevtrack.workflow.Workflows;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.impl.SQLDataType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The reports of a project (ADR-17), all from the rows of {@code odt_reporting}: nothing is computed from the tables of
 * other modules when a report is opened. A day with no snapshot takes the one before (the nightly job had not run).
 * They count what the user sees ({@link Seen}, ADR-34). The time reports (ADR-36) read the key and the summary of the
 * issues they list through {@link Issues}.
 */
@Service
@Transactional(readOnly = true)
class Reports {

    static final int DAYS = 30;
    static final int SPRINTS = 6;
    static final int WEEKS = 8;

    private final DSLContext sql;
    private final Issues issues;
    private final Workflows workflows;
    private final ZoneId zone;

    Reports(DSLContext sql, Issues issues, Workflows workflows, @Value("${odt.reporting.zone:UTC}") String zone) {
        this.sql = sql;
        this.issues = issues;
        this.workflows = workflows;
        this.zone = ZoneId.of(zone);
    }

    LocalDate today() {
        return LocalDate.now(zone);
    }

    /**
     * What a user sees of a project (ADR-34): {@code issues}, the condition on the rows of the issues, as the search
     * has it; {@code hidden}, the levels the user is not in, whose parts are taken away from the totals. An issue the
     * user sees only as its reporter or assignee is in the counts of the issues, not in those totals.
     */
    record Seen(Condition issues, Set<UUID> hidden) {

        static final Seen ALL = new Seen(trueCondition(), Set.of());

        static Seen of(SecurityLevels.Reach reach, Collection<UUID> levels, String username) {
            Condition issues = State.SECURITY_LEVEL_ID.isNull();
            if (!reach.always().isEmpty()) {
                issues = issues.or(State.SECURITY_LEVEL_ID.in(reach.always()));
            }
            if (!reach.asReporter().isEmpty()) {
                issues = issues.or(State.SECURITY_LEVEL_ID.in(reach.asReporter()).and(State.REPORTER.eq(username)));
            }
            if (!reach.asAssignee().isEmpty()) {
                issues = issues.or(State.SECURITY_LEVEL_ID.in(reach.asAssignee()).and(State.ASSIGNEE.eq(username)));
            }
            Set<UUID> hidden = new java.util.HashSet<>(levels);
            hidden.removeAll(reach.always());
            return hidden.isEmpty() ? ALL : new Seen(issues, Set.copyOf(hidden));
        }
    }

    /** The parts of the hidden levels in the snapshots of the project (or of a sprint), from this day, by day. */
    private Map<LocalDate, int[]> hidden(Seen seen, UUID projectId, UUID sprintId, LocalDate from) {
        Map<LocalDate, int[]> parts = new HashMap<>();
        if (seen.hidden().isEmpty()) {
            return parts;
        }
        sql.select(SnapshotPart.DAY, sum(SnapshotPart.TODO), sum(SnapshotPart.IN_PROGRESS), sum(SnapshotPart.DONE),
                        sum(SnapshotPart.REMAINING_POINTS))
                .from(SnapshotPart.TABLE)
                .where(SnapshotPart.PROJECT_ID.eq(projectId))
                .and(sprintId == null ? SnapshotPart.SPRINT_ID.isNull() : SnapshotPart.SPRINT_ID.eq(sprintId))
                .and(SnapshotPart.SECURITY_LEVEL_ID.in(seen.hidden()))
                .and(from == null ? trueCondition() : SnapshotPart.DAY.ge(from))
                .groupBy(SnapshotPart.DAY)
                .forEach(p -> parts.put(p.value1(), new int[] {p.get(1, Integer.class), p.get(2, Integer.class),
                        p.get(3, Integer.class), p.get(4, Integer.class)}));
        return parts;
    }

    /** The points of the hidden levels in a sprint: committed, done, carried. */
    private int[] hidden(Seen seen, UUID sprintId) {
        if (seen.hidden().isEmpty()) {
            return new int[3];
        }
        Record p = sql.select(sum(ResultPart.COMMITTED_POINTS), sum(ResultPart.DONE_POINTS), sum(ResultPart.CARRIED_POINTS))
                .from(ResultPart.TABLE)
                .where(ResultPart.SPRINT_ID.eq(sprintId)).and(ResultPart.SECURITY_LEVEL_ID.in(seen.hidden()))
                .fetchOne();
        int[] points = new int[3];
        for (int i = 0; i < 3; i++) {
            Integer v = p == null ? null : p.get(i, Integer.class);
            points[i] = v == null ? 0 : v;
        }
        return points;
    }

    private static int less(Integer total, int part) {
        return Math.max((total == null ? 0 : total) - part, 0);
    }

    /**
     * Open, in progress, resolved in the last 30 days, the median days from start to resolution of those. Open and in
     * progress are what there is, without the archived issues (ADR-39); the other two are what happened, with them.
     */
    Map<String, Object> summary(UUID projectId, Seen seen) {
        LocalDate since = today().minusDays(DAYS - 1);
        Record counts = sql.select(
                        count().filterWhere(State.CATEGORY.ne("done").and(State.ARCHIVED.isFalse())),
                        count().filterWhere(State.CATEGORY.eq("in_progress").and(State.ARCHIVED.isFalse())),
                        count().filterWhere(State.RESOLVED_ON.ge(since)))
                .from(State.TABLE).where(State.PROJECT_ID.eq(projectId)).and(seen.issues()).fetchOne();
        Field<Integer> days = field("{0} - {1}", SQLDataType.INTEGER, State.RESOLVED_ON, State.STARTED_ON);
        BigDecimal median = sql.select(percentileCont(0.5).withinGroupOrderBy(days))
                .from(State.TABLE)
                .where(State.PROJECT_ID.eq(projectId)).and(seen.issues()).and(State.RESOLVED_ON.ge(since))
                .and(State.STARTED_ON.isNotNull())
                .fetchOne(0, BigDecimal.class);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("open", counts.get(0, Integer.class));
        summary.put("inProgress", counts.get(1, Integer.class));
        summary.put("resolved", counts.get(2, Integer.class));
        summary.put("cycleTime", median == null ? null : median.setScale(1, RoundingMode.HALF_UP));
        Optional<Record> sprint = active(projectId);
        summary.put("sprint", sprint.map(r -> r.get(Result.NAME)).orElse(null));
        return summary;
    }

    /**
     * The sprints of the project that have started, the most recent first: for the choice of the burndown. With
     * {@code q}, only those whose name contains it, as the lookup of the screen asks while the user types.
     */
    List<Map<String, Object>> sprints(UUID projectId, String q) {
        var where = Result.PROJECT_ID.eq(projectId);
        if (q != null && !q.isBlank()) {
            where = where.and(Result.NAME.containsIgnoreCase(q.strip()));
        }
        return sql.select(Result.SPRINT_ID, Result.NAME, Result.STARTS_ON, Result.ENDS_ON, Result.COMPLETED_AT)
                .from(Result.TABLE).where(where)
                .orderBy(Result.STARTS_ON.desc(), Result.NAME.desc())
                .fetch(r -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", r.get(Result.SPRINT_ID).toString());
                    row.put("name", r.get(Result.NAME));
                    row.put("startsOn", r.get(Result.STARTS_ON));
                    row.put("endsOn", r.get(Result.ENDS_ON));
                    row.put("state", r.get(Result.COMPLETED_AT) == null ? "active" : "completed");
                    return row;
                });
    }

    /**
     * The remaining points of the sprint day by day, up to today or to its completion, and the ideal line from the
     * points committed at the start to zero on its last day. The active sprint when none is given, else the last one.
     */
    List<Map<String, Object>> burndown(UUID projectId, UUID sprintId, Seen seen) {
        Optional<Record> sprint = sprint(projectId, sprintId);
        if (sprint.isEmpty()) {
            return List.of();
        }
        Record s = sprint.get();
        LocalDate start = s.get(Result.STARTS_ON);
        LocalDate end = s.get(Result.ENDS_ON);
        LocalDate last = s.get(Result.COMPLETED_AT) == null ? today()
                : s.get(Result.COMPLETED_AT).atZoneSameInstant(zone).toLocalDate();
        Map<LocalDate, Integer> remaining = new HashMap<>();
        sql.select(Snapshot.DAY, Snapshot.REMAINING_POINTS).from(Snapshot.TABLE)
                .where(Snapshot.PROJECT_ID.eq(projectId)).and(Snapshot.SPRINT_ID.eq(s.get(Result.SPRINT_ID)))
                .forEach(r -> remaining.put(r.get(Snapshot.DAY), r.get(Snapshot.REMAINING_POINTS)));
        hidden(seen, projectId, s.get(Result.SPRINT_ID), null)
                .forEach((day, part) -> remaining.computeIfPresent(day, (d, total) -> less(total, part[3])));
        int committed = less(s.get(Result.COMMITTED_POINTS), hidden(seen, s.get(Result.SPRINT_ID))[0]);
        long span = Math.max(ChronoUnit.DAYS.between(start, end), 1);
        List<Map<String, Object>> days = new ArrayList<>();
        Integer known = committed;
        for (LocalDate day = start; !day.isAfter(end.isAfter(last) ? end : last); day = day.plusDays(1)) {
            if (remaining.containsKey(day)) {
                known = remaining.get(day);
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("day", day);
            row.put("remaining", day.isAfter(last) ? null : known);
            long passed = ChronoUnit.DAYS.between(start, day);
            row.put("ideal", day.isAfter(end) ? null
                    : BigDecimal.valueOf(committed * (1.0 - (double) passed / span)).setScale(1, RoundingMode.HALF_UP));
            days.add(row);
        }
        return days;
    }

    /** Committed and done points of the last completed sprints, the oldest first. */
    List<Map<String, Object>> velocity(UUID projectId, Seen seen) {
        List<Map<String, Object>> rows = sql.select(Result.SPRINT_ID, Result.NAME, Result.COMMITTED_POINTS, Result.DONE_POINTS)
                .from(Result.TABLE)
                .where(Result.PROJECT_ID.eq(projectId)).and(Result.COMPLETED_AT.isNotNull())
                .orderBy(Result.COMPLETED_AT.desc()).limit(SPRINTS)
                .fetch(r -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("sprint", r.get(Result.NAME));
                    int[] part = hidden(seen, r.get(Result.SPRINT_ID));
                    row.put("committed", less(r.get(Result.COMMITTED_POINTS), part[0]));
                    row.put("done", less(r.get(Result.DONE_POINTS), part[1]));
                    return row;
                });
        List<Map<String, Object>> oldestFirst = new ArrayList<>(rows);
        java.util.Collections.reverse(oldestFirst);
        return oldestFirst;
    }

    /** The issues of the project per status category, day by day, the last 30 days. */
    List<Map<String, Object>> flow(UUID projectId, Seen seen) {
        LocalDate first = today().minusDays(DAYS - 1);
        Map<LocalDate, Record> byDay = new HashMap<>();
        Record before = sql.select(Snapshot.ALL).from(Snapshot.TABLE)
                .where(Snapshot.PROJECT_ID.eq(projectId)).and(Snapshot.SPRINT_ID.isNull()).and(Snapshot.DAY.lt(first))
                .orderBy(Snapshot.DAY.desc()).limit(1).fetchOne();
        sql.select(Snapshot.ALL).from(Snapshot.TABLE)
                .where(Snapshot.PROJECT_ID.eq(projectId)).and(Snapshot.SPRINT_ID.isNull()).and(Snapshot.DAY.ge(first))
                .forEach(r -> byDay.put(r.get(Snapshot.DAY), r));
        Map<LocalDate, int[]> parts = hidden(seen, projectId, null, before == null ? first : before.get(Snapshot.DAY));
        List<Map<String, Object>> days = new ArrayList<>();
        Record known = before;
        for (LocalDate day = first; !day.isAfter(today()); day = day.plusDays(1)) {
            if (byDay.containsKey(day)) {
                known = byDay.get(day);
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("day", day);
            int[] part = known == null ? new int[4] : parts.getOrDefault(known.get(Snapshot.DAY), new int[4]);
            row.put("todo", known == null ? 0 : less(known.get(Snapshot.TODO), part[0]));
            row.put("inProgress", known == null ? 0 : less(known.get(Snapshot.IN_PROGRESS), part[1]));
            row.put("done", known == null ? 0 : less(known.get(Snapshot.DONE), part[2]));
            days.add(row);
        }
        return days;
    }

    /** Issues created and resolved per day, the last 30 days. */
    List<Map<String, Object>> createdResolved(UUID projectId, Seen seen) {
        LocalDate first = today().minusDays(DAYS - 1);
        Map<LocalDate, Integer> created = new HashMap<>();
        Map<LocalDate, Integer> resolved = new HashMap<>();
        sql.select(State.CREATED_ON, count()).from(State.TABLE)
                .where(State.PROJECT_ID.eq(projectId)).and(seen.issues()).and(State.CREATED_ON.ge(first))
                .groupBy(State.CREATED_ON)
                .forEach(r -> created.put(r.value1(), r.value2()));
        sql.select(State.RESOLVED_ON, count()).from(State.TABLE)
                .where(State.PROJECT_ID.eq(projectId)).and(seen.issues()).and(State.RESOLVED_ON.ge(first))
                .groupBy(State.RESOLVED_ON)
                .forEach(r -> resolved.put(r.value1(), r.value2()));
        List<Map<String, Object>> days = new ArrayList<>();
        for (LocalDate day = first; !day.isAfter(today()); day = day.plusDays(1)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("day", day);
            row.put("created", created.getOrDefault(day, 0));
            row.put("resolved", resolved.getOrDefault(day, 0));
            days.add(row);
        }
        return days;
    }

    /** The sprint given, else the active one, else the last completed. */
    private Optional<Record> sprint(UUID projectId, UUID sprintId) {
        return sprintId == null
                ? active(projectId).or(() -> sql.select(Result.ALL).from(Result.TABLE)
                        .where(Result.PROJECT_ID.eq(projectId)).orderBy(Result.COMPLETED_AT.desc().nullsLast())
                        .limit(1).fetchOptional().map(r -> (Record) r))
                : sql.select(Result.ALL).from(Result.TABLE)
                        .where(Result.PROJECT_ID.eq(projectId)).and(Result.SPRINT_ID.eq(sprintId))
                        .fetchOptional().map(r -> (Record) r);
    }

    /**
     * Time tracking of a sprint (ADR-36), the active one when none is given, else the last: each of its issues the user
     * sees, with the original and the remaining estimate and the time logged on it, in all and during the sprint; the
     * largest gap first (spent and remaining beyond the original), {@code over} when they exceed the original estimate.
     * Minutes, and hours for the totals of the table. An issue moved to another project (ADR-27) is not here any more:
     * who reads this project may not see it, and its time is in the reports of the project it is in, as in
     * {@link #loggedTime}.
     */
    List<Map<String, Object>> timeTracking(UUID projectId, UUID sprintId, Seen seen) {
        Optional<Record> sprint = sprint(projectId, sprintId);
        if (sprint.isEmpty()) {
            return List.of();
        }
        Record s = sprint.get();
        LocalDate start = s.get(Result.STARTS_ON);
        LocalDate last = s.get(Result.COMPLETED_AT) == null ? today()
                : s.get(Result.COMPLETED_AT).atZoneSameInstant(zone).toLocalDate();
        Map<UUID, Integer[]> estimates = new LinkedHashMap<>();
        sql.select(State.ISSUE_ID, State.ORIGINAL_ESTIMATE, State.REMAINING_ESTIMATE)
                .from(Member.TABLE).join(State.TABLE).on(State.ISSUE_ID.eq(Member.ISSUE_ID))
                .where(Member.SPRINT_ID.eq(s.get(Result.SPRINT_ID)))
                .and(State.PROJECT_ID.eq(projectId)).and(seen.issues())
                .forEach(r -> estimates.put(r.value1(), new Integer[] {r.value2(), r.value3()}));
        if (estimates.isEmpty()) {
            return List.of();
        }
        Map<UUID, int[]> spent = new HashMap<>();
        sql.select(WorkLog.ISSUE_ID, sum(WorkLog.MINUTES),
                        sum(WorkLog.MINUTES).filterWhere(WorkLog.DAY.between(start, last)))
                .from(WorkLog.TABLE).where(WorkLog.ISSUE_ID.in(estimates.keySet()))
                .groupBy(WorkLog.ISSUE_ID)
                .forEach(r -> spent.put(r.value1(), new int[] {r.get(1, Integer.class),
                        r.get(2, Integer.class) == null ? 0 : r.get(2, Integer.class)}));
        List<Map<String, Object>> rows = new ArrayList<>();
        // The project is asked of the issue too, as the model may not have followed a move yet.
        estimates.forEach((issueId, e) -> {
            IssueDocument issue = issues.document(issueId).orElse(null);
            if (issue == null || !issue.projectId().equals(projectId)) {
                return;
            }
            Integer original = e[0];
            Integer remaining = e[1];
            int[] logged = spent.getOrDefault(issueId, new int[2]);
            int gap = logged[0] + (remaining == null ? 0 : remaining) - (original == null ? 0 : original);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", issue.key());
            row.put("summary", issue.summary());
            row.put("originalEstimate", original);
            row.put("timeSpent", logged[0]);
            row.put("timeSpentInSprint", logged[1]);
            row.put("remainingEstimate", remaining);
            row.put("originalHours", hours(original));
            row.put("spentHours", hours(logged[0]));
            row.put("spentInSprintHours", hours(logged[1]));
            row.put("remainingHours", hours(remaining));
            row.put("gap", gap);
            row.put("over", original != null && gap > 0);
            rows.add(row);
        });
        rows.sort(Comparator.comparing((Map<String, Object> r) -> (Integer) r.get("gap")).reversed());
        return rows;
    }

    /**
     * Logged time (ADR-36): the minutes each person logged on the issues of the project the user sees, week by week
     * (from Monday, in the zone of the reports), the last 8 weeks with this one; a row per person and week with time
     * logged, by person and then by week.
     */
    List<Map<String, Object>> loggedTime(UUID projectId, Seen seen) {
        LocalDate first = today().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(WEEKS - 1);
        Map<String, Map<LocalDate, Integer>> byAuthor = new TreeMap<>();
        sql.select(WorkLog.AUTHOR, WorkLog.DAY, sum(WorkLog.MINUTES))
                .from(WorkLog.TABLE).join(State.TABLE).on(State.ISSUE_ID.eq(WorkLog.ISSUE_ID))
                .where(State.PROJECT_ID.eq(projectId)).and(seen.issues())
                .and(WorkLog.DAY.between(first, today()))
                .groupBy(WorkLog.AUTHOR, WorkLog.DAY)
                .forEach(r -> byAuthor.computeIfAbsent(r.value1(), a -> new TreeMap<>())
                        .merge(r.value2().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)),
                                r.get(2, Integer.class), Integer::sum));
        List<Map<String, Object>> rows = new ArrayList<>();
        byAuthor.forEach((author, weeks) -> weeks.forEach((week, minutes) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("author", author);
            row.put("week", week);
            row.put("minutes", minutes);
            row.put("hours", hours(minutes));
            rows.add(row);
        }));
        return rows;
    }

    private static BigDecimal hours(Integer minutes) {
        return minutes == null ? null
                : BigDecimal.valueOf(minutes).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP);
    }

    /** What the Summary of a project groups the issues by (ADR-37). */
    static final List<String> BREAKDOWNS = List.of("status", "priority", "type", "assignee");

    /** The priorities from the highest, as Jira shows them. */
    private static final List<String> PRIORITIES = List.of("highest", "high", "medium", "low", "lowest");

    /**
     * The issues of the project the user sees, of one assignee when given (blank: nobody's), for the Summary. It tells
     * what there is now, so it leaves the archived ones out (ADR-39). The reports of what happened (velocity, burndown,
     * flow, created and resolved, time) do not use it: they count archived issues, so that the past does not change.
     */
    private Condition issuesOf(UUID projectId, Seen seen, String assignee) {
        Condition where = State.PROJECT_ID.eq(projectId).and(State.ARCHIVED.isFalse()).and(seen.issues());
        if (assignee == null) {
            return where;
        }
        return where.and(assignee.isBlank() ? State.ASSIGNEE.isNull() : State.ASSIGNEE.eq(assignee));
    }

    /**
     * The indicators of the Summary (ADR-37): the issues resolved, updated and created in the last 7 days, those due in
     * the next 7 and not done, and the total.
     */
    Map<String, Object> overview(UUID projectId, Seen seen, String assignee) {
        LocalDate today = today();
        LocalDate since = today.minusDays(6);
        Record counts = sql.select(
                        count().filterWhere(State.RESOLVED_ON.ge(since)),
                        count().filterWhere(State.UPDATED_ON.ge(since)),
                        count().filterWhere(State.CREATED_ON.ge(since)),
                        count().filterWhere(State.DUE_ON.between(today, today.plusDays(7))
                                .and(State.CATEGORY.ne("done"))),
                        count())
                .from(State.TABLE).where(issuesOf(projectId, seen, assignee)).fetchOne();
        Map<String, Object> overview = new LinkedHashMap<>();
        overview.put("completed", counts.get(0, Integer.class));
        overview.put("updated", counts.get(1, Integer.class));
        overview.put("created", counts.get(2, Integer.class));
        overview.put("dueSoon", counts.get(3, Integer.class));
        overview.put("total", counts.get(4, Integer.class));
        return overview;
    }

    /**
     * The issues per status, priority, type or assignee (ADR-37), with their share of the total in percent: the
     * statuses from those to do, the priorities from the highest, the others from the largest. The assignee is blank
     * for the unassigned issues, as in the filter. A status has its text to show too, in the language of the request
     * (ADR-38).
     */
    List<Map<String, Object>> breakdown(UUID projectId, Seen seen, String by, String assignee) {
        Field<String> field = switch (by) {
            case "status" -> State.STATUS;
            case "priority" -> State.PRIORITY;
            case "type" -> State.TYPE;
            default -> State.ASSIGNEE;
        };
        Map<String, int[]> counts = new LinkedHashMap<>();
        Map<String, String> categories = new HashMap<>();
        sql.select(field, State.CATEGORY, count()).from(State.TABLE).where(issuesOf(projectId, seen, assignee))
                .groupBy(field, State.CATEGORY)
                .forEach(r -> {
                    counts.computeIfAbsent(r.value1(), k -> new int[1])[0] += r.value3();
                    categories.putIfAbsent(r.value1(), r.value2());
                });
        int total = counts.values().stream().mapToInt(c -> c[0]).sum();
        if (by.equals("priority")) {
            // Every priority, as Jira shows the empty ones too.
            PRIORITIES.forEach(p -> counts.putIfAbsent(p, new int[1]));
        }
        List<String> order = new ArrayList<>(counts.keySet());
        List<String> categoryOrder = List.of("todo", "in_progress", "done");
        Comparator<String> byCount = Comparator.comparing((String v) -> -counts.get(v)[0])
                .thenComparing(Comparator.nullsLast(Comparator.naturalOrder()));
        order.sort(switch (by) {
            case "status" -> Comparator.comparing((String v) -> categoryOrder.indexOf(categories.get(v))).thenComparing(byCount);
            case "priority" -> Comparator.comparing((String v) -> PRIORITIES.contains(v) ? PRIORITIES.indexOf(v) : PRIORITIES.size())
                    .thenComparing(byCount);
            default -> byCount;
        });
        Labels labels = by.equals("status") ? workflows.labels(List.of(projectId), LocaleContextHolder.getLocale()) : null;
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String value : order) {
            Map<String, Object> row = new LinkedHashMap<>();
            int n = counts.get(value)[0];
            row.put("value", value == null ? "" : value);
            if (labels != null) {
                row.put("label", labels.status(projectId, value));
            }
            row.put("count", n);
            row.put("percent", total == 0 ? 0 : Math.round(n * 100.0 / total));
            if (labels != null) {
                // The category of the status, for the colour of its slice (todo, in_progress, done).
                row.put("category", categories.get(value));
            }
            rows.add(row);
        }
        return rows;
    }

    private Optional<Record> active(UUID projectId) {
        return sql.select(Result.ALL).from(Result.TABLE)
                .where(Result.PROJECT_ID.eq(projectId)).and(Result.COMPLETED_AT.isNull())
                .fetchOptional().map(r -> (Record) r);
    }
}
