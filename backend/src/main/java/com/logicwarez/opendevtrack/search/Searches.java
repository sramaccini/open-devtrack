/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.search;

import static com.logicwarez.opendevtrack.search.Docs.ARCHIVED;
import static com.logicwarez.opendevtrack.search.Docs.ASSIGNEE;
import static com.logicwarez.opendevtrack.search.Docs.CATEGORY;
import static com.logicwarez.opendevtrack.search.Docs.CREATED_AT;
import static com.logicwarez.opendevtrack.search.Docs.DUE_ON;
import static com.logicwarez.opendevtrack.search.Docs.START_ON;
import static com.logicwarez.opendevtrack.search.Docs.DOC;
import static com.logicwarez.opendevtrack.search.Docs.DEVELOPMENT;
import static com.logicwarez.opendevtrack.search.Docs.FLAGGED;
import static com.logicwarez.opendevtrack.search.Docs.PARENT_KEY;
import static com.logicwarez.opendevtrack.search.Docs.ISSUE_ID;
import static com.logicwarez.opendevtrack.search.Docs.ISSUE_KEY;
import static com.logicwarez.opendevtrack.search.Docs.NUMBER;
import static com.logicwarez.opendevtrack.search.Docs.ORIGINAL_ESTIMATE;
import static com.logicwarez.opendevtrack.search.Docs.POINTS;
import static com.logicwarez.opendevtrack.search.Docs.REMAINING_ESTIMATE;
import static com.logicwarez.opendevtrack.search.Docs.SECURITY_LEVEL_ID;
import static com.logicwarez.opendevtrack.search.Docs.TEAM_ID;
import static com.logicwarez.opendevtrack.search.Docs.TIME_SPENT;
import static com.logicwarez.opendevtrack.search.Docs.PRIORITY;
import static com.logicwarez.opendevtrack.search.Docs.PRIORITY_ORDER;
import static com.logicwarez.opendevtrack.search.Docs.PROJECT_ID;
import static com.logicwarez.opendevtrack.search.Docs.PROJECT_KEY;
import static com.logicwarez.opendevtrack.search.Docs.REPORTER;
import static com.logicwarez.opendevtrack.search.Docs.REVIEWER;
import static com.logicwarez.opendevtrack.search.Docs.SPRINT_ID;
import static com.logicwarez.opendevtrack.search.Docs.STATUS;
import static com.logicwarez.opendevtrack.search.Docs.SUMMARY;
import static com.logicwarez.opendevtrack.search.Docs.TENANT_ID;
import static com.logicwarez.opendevtrack.search.Docs.TYPE;
import static com.logicwarez.opendevtrack.search.Docs.UPDATED_AT;
import static com.logicwarez.opendevtrack.search.Docs.fold;
import static org.jooq.impl.DSL.count;
import static org.jooq.impl.DSL.inline;
import static org.jooq.impl.DSL.min;
import static org.jooq.impl.DSL.val;

import com.logicwarez.opendevtrack.access.ProjectAccess;
import com.logicwarez.opendevtrack.access.ProjectRole;
import com.logicwarez.opendevtrack.access.SecurityLevels;
import com.logicwarez.opendevtrack.agile.Planning;
import com.logicwarez.opendevtrack.access.Teams;
import com.logicwarez.opendevtrack.issue.Issues;
import com.logicwarez.opendevtrack.issue.TimeTracking;
import com.logicwarez.opendevtrack.shared.Durations;
import com.logicwarez.opendevtrack.platform.CurrentUser;
import com.logicwarez.opendevtrack.project.ProjectRef;
import com.logicwarez.opendevtrack.project.Projects;
import com.logicwarez.opendevtrack.search.OdqlCompiler.Compiled;
import com.logicwarez.opendevtrack.search.OdqlCompiler.Context;
import com.logicwarez.opendevtrack.search.OdqlCompiler.Statuses;
import com.logicwarez.opendevtrack.workflow.Labels;
import com.logicwarez.opendevtrack.workflow.Workflows;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Collectors;
import java.util.Objects;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.SortField;
import org.jooq.impl.DSL;
import org.jooq.impl.SQLDataType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.NoSuchMessageException;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Runs ODQL for the user of the session (ADR-16): over the projects of the tenant that the user may browse only, with
 * the header filters, the sorting and the groups of a {@code serverDataTable} on top of the query.
 */
@Service
// A wrong query is an answer, not a failure: it must not mark the transaction of the caller for rollback.
@Transactional(readOnly = true, noRollbackFor = {Odql.OdqlException.class, Searches.BadRequest.class})
class Searches {

    static final int MAX_SIZE = 100;
    static final int MAX_DISTINCT = 200;

    /**
     * The columns of the results: what the table shows, filters, sorts and groups by. Besides these, {@code sprint}: the
     * name of the sprint of the issue, or «Backlog» (ADR-26), which depends on the sprints the user sees, and
     * {@code team}: the name of its team (ADR-31), which depends on the teams of the workspace.
     */
    static final Map<String, Field<?>> COLUMNS = Map.ofEntries(
            Map.entry("key", ISSUE_KEY), Map.entry("project", PROJECT_KEY), Map.entry("type", TYPE),
            Map.entry("status", STATUS), Map.entry("category", CATEGORY), Map.entry("priority", PRIORITY),
            Map.entry("assignee", ASSIGNEE), Map.entry("reporter", REPORTER), Map.entry("summary", SUMMARY),
            Map.entry("reviewer", REVIEWER), Map.entry("due", DUE_ON), Map.entry("start", START_ON),
            Map.entry("updated", UPDATED_AT),
            Map.entry("created", CREATED_AT), Map.entry("points", POINTS), Map.entry("originalEstimate", ORIGINAL_ESTIMATE),
            Map.entry("remainingEstimate", REMAINING_ESTIMATE), Map.entry("timeSpent", TIME_SPENT));

    static final Set<String> GROUPS = Set.of("project", "type", "status", "category", "priority", "assignee", "sprint", "team");

    static final String SPRINT = "sprint";
    static final String TEAM = "team";
    static final String PLAN = "odt.sprint.manage";
    static final String RANK = "odt.issue.edit";

    private final DSLContext sql;
    private final Projects projects;
    private final ProjectAccess access;
    private final CurrentUser user;
    private final Planning planning;
    private final Issues issues;
    private final ZoneId zone;
    private final Durations durations;
    private final Teams teams;
    private final SecurityLevels levels;
    private final Workflows workflows;
    private final ResourceBundleMessageSource texts = new ResourceBundleMessageSource();

    Searches(DSLContext sql, Projects projects, ProjectAccess access, CurrentUser user, Planning planning, Issues issues,
             TimeTracking time, Teams teams, SecurityLevels levels, Workflows workflows,
             @Value("${odt.reporting.zone:UTC}") String zone) {
        this.workflows = workflows;
        this.levels = levels;
        this.teams = teams;
        this.durations = time.durations();
        this.sql = sql;
        this.projects = projects;
        this.access = access;
        this.user = user;
        this.planning = planning;
        this.issues = issues;
        this.zone = ZoneId.of(zone);
        texts.setBasename("search/texts");
        texts.setDefaultEncoding("UTF-8");
        texts.setFallbackToSystemLocale(false);
    }

    /**
     * The request of a {@code serverDataTable} (catalogue § 2.19 of Quadrava) with the query. With {@code activeOnly}
     * the answer has no archived issue, whatever the query says (ADR-39): the lists people work in send it.
     */
    record SearchRequest(String query, Integer page, Integer size, Sort sort, List<Filter> filters, List<String> groupBy,
                   List<GroupStep> groupPath, String distinct, Boolean activeOnly) {
    }

    record Sort(String field, String direction) {
    }

    record Filter(String field, String kind, String text, List<String> values, String from, String to) {
    }

    record GroupStep(String field, String value) {
    }

    /** A wrong request of the table (not the query): an unknown column, a group that cannot be. */
    static final class BadRequest extends RuntimeException {
        BadRequest(String message) {
            super(message);
        }
    }

    /** The projects of the tenant the user may browse: all for the admin of the tenant, else those they are members of. */
    List<ProjectRef> visible() {
        List<ProjectRef> all = projects.all();
        if (user.can(ProjectAccess.TENANT_ADMIN)) {
            return all;
        }
        Set<UUID> member = access.roles(all.stream().map(ProjectRef::id).toList(), user.username()).keySet();
        return all.stream().filter(p -> member.contains(p.id())).toList();
    }

    /**
     * The projects the user sees, as a condition on the documents: those of the tenant, of these projects, and without
     * a security level or of a level of the user (ADR-34), the reporter and the assignee included where a level names
     * them.
     */
    Condition scope(List<ProjectRef> visible) {
        return scope(visible, levels.reach(visible.stream().map(ProjectRef::id).toList(), user.username()));
    }

    private Condition scope(List<ProjectRef> visible, SecurityLevels.Reach reach) {
        List<UUID> ids = visible.stream().map(ProjectRef::id).toList();
        Condition level = SECURITY_LEVEL_ID.isNull();
        if (!reach.always().isEmpty()) {
            level = level.or(SECURITY_LEVEL_ID.in(reach.always()));
        }
        if (!reach.asReporter().isEmpty()) {
            level = level.or(SECURITY_LEVEL_ID.in(reach.asReporter()).and(REPORTER.eq(user.username())));
        }
        if (!reach.asAssignee().isEmpty()) {
            level = level.or(SECURITY_LEVEL_ID.in(reach.asAssignee()).and(ASSIGNEE.eq(user.username())));
        }
        return TENANT_ID.eq(user.tenantId()).and(PROJECT_ID.in(ids)).and(level);
    }

    Context context(List<ProjectRef> visible) {
        List<UUID> ids = visible.stream().map(ProjectRef::id).toList();
        return new Context(user.username(), LocalDate.now(zone), zone, planning.sprints(ids), () -> statuses(ids), ids,
                issues.linkRelations(user.tenantId()), teamIds(), levelIds(ids), durations,
                levels.reach(ids, user.username()));
    }

    /**
     * The statuses that a query may name (ADR-38): the built-in ones, with their texts in every language, and those of
     * these projects, with the names they gave.
     */
    private Statuses statuses(List<UUID> visible) {
        Set<String> codes = new HashSet<>();
        Map<String, Set<String>> names = new HashMap<>();
        Workflows.builtInNames().forEach((code, texts) -> {
            codes.add(code);
            texts.forEach(t -> called(names, t, code));
        });
        Labels labels = labels(visible);
        workflows.statuses(visible).forEach((project, all) -> all.forEach(s -> {
            codes.add(s.code());
            String name = labels.statusName(project, s.code());
            if (name != null) {
                called(names, name, s.code());
            }
        }));
        return new Statuses(codes, names);
    }

    private static void called(Map<String, Set<String>> names, String name, String code) {
        names.computeIfAbsent(name.toLowerCase(Locale.ROOT), n -> new TreeSet<>()).add(code);
    }

    /** What to show for the statuses of these projects, in the language of the request. */
    private Labels labels(Collection<UUID> projects) {
        return workflows.labels(projects, LocaleContextHolder.getLocale());
    }

    /** The names of the teams of the workspace, for the suggestions. */
    List<String> teamNames() {
        return teams.of(user.tenantId()).stream().map(Teams.Team::name).toList();
    }

    /** The security levels of the projects the user sees, by their name in lower case (ADR-34). */
    private Map<String, List<UUID>> levelIds(List<UUID> visible) {
        Map<String, List<UUID>> ids = new HashMap<>();
        levels.namesIn(visible).forEach((id, name) -> ids.computeIfAbsent(name.toLowerCase(Locale.ROOT),
                k -> new ArrayList<>()).add(id));
        return ids;
    }

    /** The names of the security levels of the projects the user sees, for the suggestions. */
    List<String> levelNames(List<ProjectRef> visible) {
        return levels.namesIn(visible.stream().map(ProjectRef::id).toList()).values().stream().distinct().toList();
    }

    /** The teams of the workspace by their name in lower case (ADR-31). */
    private Map<String, UUID> teamIds() {
        Map<String, UUID> ids = new HashMap<>();
        teams.of(user.tenantId()).forEach(t -> ids.put(t.name().toLowerCase(Locale.ROOT), t.id()));
        return ids;
    }

    /** The query compiled for the user, with the projects they see; throws {@link Odql.OdqlException}. */
    Compiled compile(String query, List<ProjectRef> visible) {
        return OdqlCompiler.compile(query, context(visible));
    }

    /** How many issues the query finds in the projects the user sees; throws {@link Odql.OdqlException}. */
    int found(String query, List<ProjectRef> visible) {
        Compiled compiled = compile(query, visible);
        return sql.fetchCount(DOC, scope(visible).and(compiled.where()));
    }

    /** An issue found by the search box of the top bar. */
    record QuickHit(String key, String projectKey, String summary, String type) {
    }

    static final int QUICK_SIZE = 8;

    /**
     * The search box of the top bar, as in Jira: the issues of the projects the user sees whose key starts with the
     * text, or whose summary, description or labels have words starting with each word of it; the key typed in full
     * first, then the issues changed last. Never an archived one (ADR-39).
     */
    List<QuickHit> quick(String text) {
        String typed = text == null ? "" : text.strip();
        if (typed.isEmpty() || typed.length() > 200) {
            return List.of();
        }
        List<String> words = new ArrayList<>();
        for (String w : typed.split("[^\\p{L}\\p{N}]+")) {
            if (!w.isEmpty()) {
                words.add(w + ":*");
            }
        }
        String key = typed.toUpperCase(Locale.ROOT);
        Condition matches = ISSUE_KEY.startsWith(key);
        if (!words.isEmpty()) {
            matches = matches.or(DSL.condition("{0} @@ to_tsquery('simple', odt_search.fold({1}))", Docs.TSV,
                    val(String.join(" & ", words))));
        }
        List<ProjectRef> visible = visible();
        return sql.select(ISSUE_KEY, PROJECT_KEY, SUMMARY, TYPE).from(DOC)
                .where(scope(visible).and(ARCHIVED.eq(false)).and(matches))
                .orderBy(DSL.when(ISSUE_KEY.eq(key), inline(0)).otherwise(inline(1)), UPDATED_AT.desc())
                .limit(QUICK_SIZE)
                .fetch(r -> new QuickHit(r.get(ISSUE_KEY), r.get(PROJECT_KEY), r.get(SUMMARY), r.get(TYPE)));
    }

    /** Today in the zone of the instance. */
    LocalDate today() {
        return LocalDate.now(zone);
    }

    /** What the table asked for: groups of the next level, rows of a page, or the values of a column. */
    Map<String, Object> run(SearchRequest request) {
        List<ProjectRef> visible = visible();
        Context context = context(visible);
        Compiled compiled = OdqlCompiler.compile(request.query(), context);
        Columns columns = new Columns(context.sprints(), backlog(), teams.of(user.tenantId()));
        Condition where = scope(visible, context.reach())
                .and(compiled.where()).and(filters(request.filters(), columns));
        if (Boolean.TRUE.equals(request.activeOnly())) {
            where = where.and(ARCHIVED.eq(false));
        }
        List<String> groupBy = request.groupBy() == null ? List.of() : request.groupBy();
        List<GroupStep> path = request.groupPath() == null ? List.of() : request.groupPath();
        for (String g : groupBy) {
            if (!GROUPS.contains(g)) {
                throw new BadRequest("Cannot group by " + g);
            }
        }
        for (GroupStep step : path) {
            where = where.and(step.value() == null ? columns.get(step.field()).isNull()
                    : columns.get(step.field()).cast(String.class).eq(step.value()));
        }
        if (request.distinct() != null) {
            Field<?> column = columns.get(request.distinct());
            return Map.of("values", sql.selectDistinct(column).from(DOC).where(where).orderBy(column)
                    .limit(MAX_DISTINCT).fetch(0).stream().filter(v -> v != null).map(String::valueOf).toList());
        }
        int size = Math.clamp(request.size() == null ? 25 : request.size(), 1, MAX_SIZE);
        int page = Math.max(request.page() == null ? 0 : request.page(), 0);
        if (path.size() < groupBy.size()) {
            Field<?> group = columns.get(groupBy.get(path.size()));
            // The sprints in their order (active, planned, completed, then the backlog), the other groups by value.
            SortField<?> groupOrder = group == columns.sprint ? min(columns.sprintOrder).asc() : group.asc().nullsLast();
            int total = sql.fetchCount(sql.selectDistinct(group).from(DOC).where(where));
            List<Map<String, Object>> groups = new ArrayList<>();
            for (Record r : sql.select(group, count()).from(DOC).where(where).groupBy(group)
                    .orderBy(groupOrder).limit(size).offset(page * size).fetch()) {
                Object value = r.get(0);
                Map<String, Object> g = new LinkedHashMap<>();
                g.put("value", value == null ? null : String.valueOf(value));
                g.put("count", r.get(1, Integer.class));
                groups.add(g);
            }
            return Map.of("groups", groups, "total", total);
        }
        int total = sql.fetchCount(DOC, where);
        List<SortField<?>> order = new ArrayList<>(sort(request.sort(), compiled.order(), columns));
        order.add(ISSUE_ID.asc());
        LocalDate today = today();
        List<Record> records = new ArrayList<>(sql.select(ISSUE_KEY, PROJECT_ID, PROJECT_KEY, TYPE, STATUS, CATEGORY, PRIORITY,
                        ASSIGNEE, REVIEWER, REPORTER, SUMMARY, DUE_ON, START_ON, UPDATED_AT, CREATED_AT, POINTS, SPRINT_ID,
                        FLAGGED, PARENT_KEY, ORIGINAL_ESTIMATE, REMAINING_ESTIMATE, TIME_SPENT, TEAM_ID, DEVELOPMENT,
                        ARCHIVED)
                .from(DOC).where(where).orderBy(order).limit(size).offset(page * size).fetch());
        Map<String, Map<String, Boolean>> perm = perm(records, visible);
        Map<UUID, String> teamNames = teams.names(records.stream().map(r -> r.get(TEAM_ID)).filter(Objects::nonNull)
                .collect(Collectors.toSet()));
        Labels labels = labels(records.stream().map(r -> r.get(PROJECT_ID)).collect(Collectors.toSet()));
        Set<String> archivedParents = archivedParents(records, scope(visible, context.reach()));
        List<Map<String, Object>> items = records.stream()
                .map(r -> row(r, today, columns, durations, perm, teamNames, labels, archivedParents))
                .toList();
        return Map.of("items", items, "total", total);
    }

    /** The table's sort when it has one, otherwise the ORDER BY of the query, otherwise the most recently updated. */
    private static List<SortField<?>> sort(Sort sort, List<SortField<?>> fromQuery, Columns columns) {
        if (sort != null && sort.field() != null) {
            Field<?> column = columns.get(sort.field());
            if (column == PRIORITY) {
                column = PRIORITY_ORDER;
            } else if (column == columns.sprint) {
                column = columns.sprintOrder;
            }
            if (column == ISSUE_KEY) {
                return "desc".equalsIgnoreCase(sort.direction()) ? List.of(PROJECT_KEY.desc(), NUMBER.desc())
                        : List.of(PROJECT_KEY.asc(), NUMBER.asc());
            }
            return List.of("desc".equalsIgnoreCase(sort.direction()) ? column.desc().nullsLast() : column.asc().nullsLast());
        }
        return fromQuery.isEmpty() ? List.of(UPDATED_AT.desc()) : fromQuery;
    }

    private Condition filters(List<Filter> filters, Columns columns) {
        Condition all = org.jooq.impl.DSL.trueCondition();
        if (filters == null) {
            return all;
        }
        for (Filter f : filters) {
            Field<?> column = columns.get(f.field());
            all = all.and(switch (f.kind() == null ? "" : f.kind()) {
                case "text" -> f.text() == null || f.text().isBlank() ? org.jooq.impl.DSL.trueCondition()
                        : fold(column.cast(String.class)).like(fold(val("%" + f.text().replace("\\", "\\\\")
                                .replace("%", "\\%").replace("_", "\\_") + "%")), '\\');
                case "select" -> f.values() == null || f.values().isEmpty() ? org.jooq.impl.DSL.trueCondition()
                        : column.cast(String.class).in(f.values());
                case "number" -> range(column, f.from(), f.to(), false);
                case "date" -> range(column, f.from(), f.to(), true);
                default -> throw new BadRequest("Unknown filter kind " + f.kind());
            });
        }
        return all;
    }

    @SuppressWarnings("unchecked")
    private Condition range(Field<?> column, String from, String to, boolean date) {
        Condition c = org.jooq.impl.DSL.trueCondition();
        try {
            if (date) {
                Field<OffsetDateTime> d = (Field<OffsetDateTime>) column;
                if (from != null && !from.isBlank()) {
                    c = c.and(d.ge(LocalDate.parse(from).atStartOfDay(zone).toOffsetDateTime()));
                }
                if (to != null && !to.isBlank()) {
                    c = c.and(d.lt(LocalDate.parse(to).plusDays(1).atStartOfDay(zone).toOffsetDateTime()));
                }
            } else {
                Field<Integer> n = (Field<Integer>) column;
                if (from != null && !from.isBlank()) {
                    c = c.and(n.ge(Integer.valueOf(from)));
                }
                if (to != null && !to.isBlank()) {
                    c = c.and(n.le(Integer.valueOf(to)));
                }
            }
        } catch (RuntimeException e) {
            throw new BadRequest("Wrong range " + from + " – " + to);
        }
        return c;
    }

    /**
     * The columns of one request: those of {@link #COLUMNS} and {@code sprint}, the name of the sprint of each issue
     * among the sprints the user sees, «Backlog» for none, with {@code sprintOrder} to sort it: the active sprints, the
     * planned ones from the oldest, the completed ones from the most recent, then the backlog; and {@code team}, the name
     * of the team of each issue among the teams of the workspace, empty for none. The values are written in the SQL
     * (not bound), so that a group by the sprint or the team is the same expression in SELECT and GROUP BY.
     */
    static final class Columns {

        final Field<String> sprint;
        final Field<Integer> sprintOrder;
        final Map<UUID, Planning.Sprint> sprints = new HashMap<>();
        final String backlog;
        final Field<String> team;

        Columns(List<Planning.Sprint> visible, String backlog, List<Teams.Team> teams) {
            this.backlog = backlog;
            this.team = team(teams);
            List<Planning.Sprint> ordered = new ArrayList<>();
            visible.stream().filter(s -> "active".equals(s.state())).forEach(ordered::add);
            visible.reversed().stream().filter(s -> "planned".equals(s.state())).forEach(ordered::add);
            visible.stream().filter(s -> "completed".equals(s.state())).forEach(ordered::add);
            ordered.forEach(s -> sprints.put(s.id(), s));
            if (ordered.isEmpty()) {
                // Cast, not bare literals: PostgreSQL refuses a constant in GROUP BY and reads one in ORDER BY as a
                // position in the SELECT list.
                sprint = DSL.cast(inline(backlog), SQLDataType.VARCHAR);
                sprintOrder = DSL.cast(inline(0), SQLDataType.INTEGER);
                return;
            }
            var name = DSL.case_(SPRINT_ID).when(inline(ordered.getFirst().id()), inline(ordered.getFirst().name()));
            var position = DSL.case_(SPRINT_ID).when(inline(ordered.getFirst().id()), inline(0));
            for (int i = 1; i < ordered.size(); i++) {
                name = name.when(inline(ordered.get(i).id()), inline(ordered.get(i).name()));
                position = position.when(inline(ordered.get(i).id()), inline(i));
            }
            sprint = name.otherwise(inline(backlog));
            sprintOrder = position.otherwise(inline(ordered.size()));
        }

        private static Field<String> team(List<Teams.Team> teams) {
            if (teams.isEmpty()) {
                return inline((String) null, SQLDataType.VARCHAR);
            }
            var name = DSL.case_(TEAM_ID).when(inline(teams.getFirst().id()), inline(teams.getFirst().name()));
            for (int i = 1; i < teams.size(); i++) {
                name = name.when(inline(teams.get(i).id()), inline(teams.get(i).name()));
            }
            return name.otherwise(inline((String) null, SQLDataType.VARCHAR));
        }

        Field<?> get(String name) {
            Field<?> column = SPRINT.equals(name) ? sprint : TEAM.equals(name) ? team
                    : name == null ? null : COLUMNS.get(name);
            if (column == null) {
                throw new BadRequest("Unknown column " + name);
            }
            return column;
        }
    }

    /** «Backlog» in the language of the request. */
    private String backlog() {
        try {
            return texts.getMessage("backlog", null, LocaleContextHolder.getLocale());
        } catch (NoSuchMessageException e) {
            return "Backlog";
        }
    }

    /**
     * What the user may do on the rows, by project (ADR-26): {@code plan} moves an issue to a sprint or the backlog,
     * {@code rank} changes its place in the order of the project, {@code edit} changes its fields (its epic, ADR-28).
     * An archived issue is read-only (ADR-39): its row has all three false.
     */
    private Map<String, Map<String, Boolean>> perm(List<Record> records, List<ProjectRef> visible) {
        Set<String> keys = new HashSet<>();
        records.forEach(r -> keys.add(r.get(PROJECT_KEY)));
        Map<String, Map<String, Boolean>> perm = new HashMap<>();
        // The roles in the projects of the page with one query, not one for each: a page can have as many as its rows.
        List<ProjectRef> shown = visible.stream().filter(p -> keys.contains(p.key())).toList();
        Map<UUID, ProjectRole> roles = access.roles(shown.stream().map(ProjectRef::id).toList(), user.username());
        for (ProjectRef p : shown) {
            Set<String> given = access.permissions(p.id(), Optional.ofNullable(roles.get(p.id())));
            perm.put(p.key(), Map.of("plan", given.contains(PLAN), "rank", given.contains(RANK),
                    "edit", given.contains("odt.issue.edit")));
        }
        return perm;
    }

    /**
     * The archived ones among the parents of the rows of a page (ADR-39), by their key, with one query for all of them
     * and none when no row has a parent. Only those the user sees: of another a row tells its key, as before, and no
     * more.
     */
    private Set<String> archivedParents(List<Record> records, Condition scope) {
        Set<String> parents = records.stream().map(r -> r.get(PARENT_KEY)).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        return parents.isEmpty() ? Set.of() : sql.select(ISSUE_KEY).from(DOC)
                .where(scope.and(ISSUE_KEY.in(parents)).and(ARCHIVED)).fetchSet(ISSUE_KEY);
    }

    /** The parent as a list shows it: its key, with «Archived» in the language of the request when it is. */
    private String parentLabel(String key, Set<String> archivedParents) {
        return key == null || !archivedParents.contains(key) ? key
                : texts.getMessage("parent.archived", new Object[] {key}, LocaleContextHolder.getLocale());
    }

    private Map<String, Object> row(Record r, LocalDate today, Columns columns, Durations durations,
                                    Map<String, Map<String, Boolean>> perm, Map<UUID, String> teamNames,
                                    Labels labels, Set<String> archivedParents) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("key", r.get(ISSUE_KEY));
        row.put("project", r.get(PROJECT_KEY));
        row.put("type", r.get(TYPE));
        row.put("status", r.get(STATUS));
        row.put("statusLabel", labels.status(r.get(PROJECT_ID), r.get(STATUS)));
        row.put("category", r.get(CATEGORY));
        row.put("priority", r.get(PRIORITY));
        row.put("assignee", r.get(ASSIGNEE));
        row.put("reviewer", r.get(REVIEWER));
        row.put("reporter", r.get(REPORTER));
        row.put("summary", r.get(SUMMARY));
        // The key of its parent (ADR-28): the epic of a story, task or bug, the issue of a subtask.
        row.put("parent", r.get(PARENT_KEY));
        row.put("parentLabel", parentLabel(r.get(PARENT_KEY), archivedParents));
        // «impediment» while flagged, else null, as in the cards of the boards: the highlight of the tables. The index
        // holds Jira's «Impediment» for ODQL.
        row.put("flag", r.get(FLAGGED) == null ? null : "impediment");
        row.put("start", r.get(START_ON));
        LocalDate due = r.get(DUE_ON);
        row.put("due", due);
        // Past its due date and not done (ADR-19): a value for the badges of the column, which colour by value.
        row.put("overdue", due != null && due.isBefore(today) && !"done".equals(r.get(CATEGORY)) ? "overdue" : null);
        row.put("updated", r.get(UPDATED_AT));
        row.put("created", r.get(CREATED_AT));
        row.put("points", r.get(POINTS));
        // Estimates and time spent as Jira writes them (ADR-30).
        row.put("originalEstimate", durations.textOrNull(r.get(ORIGINAL_ESTIMATE)));
        row.put("remainingEstimate", durations.textOrNull(r.get(REMAINING_ESTIMATE)));
        row.put("timeSpent", durations.textOrNull(r.get(TIME_SPENT)));
        row.put("team", r.get(TEAM_ID) == null ? null : teamNames.get(r.get(TEAM_ID)));
        // The most advanced of what the repositories say of the issue (ADR-35), for the badge of the column
        List<String> development = r.get(DEVELOPMENT) == null ? List.of() : List.of(r.get(DEVELOPMENT));
        row.put("development", OdqlCompiler.DEVELOPMENT_STATES.reversed().stream().filter(development::contains)
                .findFirst().orElse(null));
        Planning.Sprint sprint = columns.sprints.get(r.get(SPRINT_ID));
        row.put("sprint", sprint == null ? columns.backlog : sprint.name());
        row.put("sprintState", sprint == null ? null : sprint.state());
        boolean archived = r.get(ARCHIVED);
        row.put("archived", archived);
        row.put("_perm", archived ? Map.of("plan", false, "rank", false, "edit", false)
                : perm.getOrDefault(r.get(PROJECT_KEY), Map.of("plan", false, "rank", false)));
        return row;
    }
}
