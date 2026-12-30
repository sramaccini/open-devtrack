/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.search;

import static com.logicwarez.opendevtrack.search.Docs.ARCHIVED;
import static com.logicwarez.opendevtrack.search.Docs.ASSIGNEE;
import static com.logicwarez.opendevtrack.search.Docs.DUE_ON;
import static com.logicwarez.opendevtrack.search.Docs.START_ON;
import static com.logicwarez.opendevtrack.search.Docs.DEVELOPMENT;
import static com.logicwarez.opendevtrack.search.Docs.FLAGGED;
import static com.logicwarez.opendevtrack.search.Docs.CATEGORY;
import static com.logicwarez.opendevtrack.search.Docs.CREATED_AT;
import static com.logicwarez.opendevtrack.search.Docs.CUSTOM;
import static com.logicwarez.opendevtrack.search.Docs.ISSUE_KEY;
import static com.logicwarez.opendevtrack.search.Docs.LABELS;
import static com.logicwarez.opendevtrack.search.Docs.LINKS;
import static com.logicwarez.opendevtrack.search.Docs.MOVED_KEYS;
import static com.logicwarez.opendevtrack.search.Docs.PARENT_KEY;
import static com.logicwarez.opendevtrack.search.Docs.DOC;
import static com.logicwarez.opendevtrack.search.Docs.TENANT_ID;
import static com.logicwarez.opendevtrack.search.Docs.NUMBER;
import static com.logicwarez.opendevtrack.search.Docs.ORIGINAL_ESTIMATE;
import static com.logicwarez.opendevtrack.search.Docs.POINTS;
import static com.logicwarez.opendevtrack.search.Docs.REMAINING_ESTIMATE;
import static com.logicwarez.opendevtrack.search.Docs.SECURITY_LEVEL_ID;
import static com.logicwarez.opendevtrack.search.Docs.TEAM_ID;
import static com.logicwarez.opendevtrack.search.Docs.TIME_SPENT;
import static com.logicwarez.opendevtrack.search.Docs.PRIORITY_ORDER;
import static com.logicwarez.opendevtrack.search.Docs.PROJECT_KEY;
import static com.logicwarez.opendevtrack.search.Docs.RANK;
import static com.logicwarez.opendevtrack.search.Docs.REPORTER;
import static com.logicwarez.opendevtrack.search.Docs.REVIEWER;
import static com.logicwarez.opendevtrack.search.Docs.RESOLVED_AT;
import static com.logicwarez.opendevtrack.search.Docs.SPRINT_ID;
import static com.logicwarez.opendevtrack.search.Docs.STATUS;
import static com.logicwarez.opendevtrack.search.Docs.SUMMARY;
import static com.logicwarez.opendevtrack.search.Docs.TSV;
import static com.logicwarez.opendevtrack.search.Docs.TYPE;
import static com.logicwarez.opendevtrack.search.Docs.UPDATED_AT;
import static com.logicwarez.opendevtrack.search.Docs.fold;
import static org.jooq.impl.DSL.condition;
import static org.jooq.impl.DSL.falseCondition;
import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.inline;
import static org.jooq.impl.DSL.name;
import static org.jooq.impl.DSL.not;
import static org.jooq.impl.DSL.select;
import static org.jooq.impl.DSL.trueCondition;
import static org.jooq.impl.DSL.val;

import com.logicwarez.opendevtrack.access.SecurityLevels;
import com.logicwarez.opendevtrack.agile.Planning;
import com.logicwarez.opendevtrack.issue.Issues;
import com.logicwarez.opendevtrack.shared.Durations;
import com.logicwarez.opendevtrack.search.Odql.And;
import com.logicwarez.opendevtrack.search.Odql.Clause;
import com.logicwarez.opendevtrack.search.Odql.Expr;
import com.logicwarez.opendevtrack.search.Odql.Not;
import com.logicwarez.opendevtrack.search.Odql.OdqlException;
import com.logicwarez.opendevtrack.search.Odql.Or;
import com.logicwarez.opendevtrack.search.Odql.Order;
import com.logicwarez.opendevtrack.search.Odql.Query;
import com.logicwarez.opendevtrack.search.Odql.Value;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jooq.Condition;
import org.jooq.Field;
import org.jooq.SortField;
import org.jooq.Table;
import org.jooq.impl.SQLDataType;

/**
 * Turns an ODQL query into a jOOQ condition and order over {@link Docs} (ADR-16). Every value is bound, never written
 * into the SQL; the fields and the operators are a closed list, so a query cannot reach anything else.
 */
final class OdqlCompiler {

    /** The fields of the language, in the order the suggestions show them. */
    static final List<String> FIELDS = List.of("project", "key", "parent", "linked", "linkType", "type", "status",
            "category", "priority", "assignee", "reviewer", "reporter", "team", "level", "labels", "flagged",
            "archived", "development", "summary", "text", "created",
            "updated", "resolved", "start", "due", "sprint", "points", "originalEstimate", "remainingEstimate", "timeSpent",
            "rank");

    static final List<String> TYPES = List.of("task", "bug", "story", "epic", "subtask");
    static final List<String> PRIORITIES = List.of("lowest", "low", "medium", "high", "highest");
    static final List<String> CATEGORIES = List.of("todo", "in_progress", "done");
    /** What the repositories say of an issue (ADR-35), from the least to the most advanced. */
    static final List<String> DEVELOPMENT_STATES = List.of("branch", "commit", "pr-open", "pr-merged");

    /** The one value of {@code flagged}, as Jira names it. */
    static final String IMPEDIMENT = "Impediment";
    static final List<String> FUNCTIONS = List.of("currentUser()", "openSprints()", "standardIssueTypes()",
            "subTaskIssueTypes()", "linkedIssues()");
    /** The types of {@code standardIssueTypes()} and {@code subTaskIssueTypes()}, as in Jira (ADR-28). */
    static final List<String> STANDARD_TYPES = List.of("task", "bug", "story", "epic");
    static final List<String> SUBTASK_TYPES = List.of("subtask");

    private static final Pattern RELATIVE = Pattern.compile("^([+-]?)(\\d{1,4})([dwmy])$");
    private static final Pattern CUSTOM_KEY = Pattern.compile("^custom\\.([A-Za-z][A-Za-z0-9_]{0,49})$");
    private static final Pattern NUMBER_VALUE = Pattern.compile("^-?\\d{1,15}(\\.\\d{1,6})?$");

    /**
     * What a query needs beyond its text: the user of {@code currentUser()}, the day of relative dates, the sprints of
     * the projects the user sees, and the statuses, asked for only by a clause that names one.
     */
    record Context(String username, LocalDate today, ZoneId zone, List<Planning.Sprint> sprints,
                   Supplier<Statuses> statuses, List<UUID> visible, List<Issues.LinkRelation> relations,
                   Map<String, UUID> teams, Map<String, List<UUID>> levels, Durations durations,
                   SecurityLevels.Reach reach) {

        /**
         * Without the projects the user sees and the link types of the tenant: the links find nothing, and a link
         * type or relation is unknown; no team is known nor any security level, and only the issues without one are
         * reached by a link; a day is 8 hours and a week 5 days.
         */
        Context(String username, LocalDate today, ZoneId zone, List<Planning.Sprint> sprints,
                Supplier<Statuses> statuses) {
            this(username, today, zone, sprints, statuses, List.of(), List.of(), Map.of(), Map.of(), new Durations(8, 5),
                    SecurityLevels.Reach.NONE);
        }
    }

    /**
     * The statuses that a query may name: the codes, and the codes that each name stands for, the name in lower case
     * ({@code "to do"} → {@code todo}). Only the built-in ones and those of the projects the user sees: a code or a name
     * of another project would change what the query finds.
     */
    record Statuses(Set<String> codes, Map<String, Set<String>> names) {
    }

    /**
     * The condition and the order (empty for the default one). A query that does not name {@code archived} has the
     * condition that leaves the archived issues out (ADR-39).
     */
    record Compiled(Condition where, List<SortField<?>> order) {
    }

    private final Context context;
    /** From the context at the first clause that names a status, then kept for the others. */
    private Statuses statuses;

    private OdqlCompiler(Context context) {
        this.context = context;
    }

    static Compiled compile(Query query, Context context) {
        OdqlCompiler compiler = new OdqlCompiler(context);
        Condition where = query.where() == null ? trueCondition() : compiler.expr(query.where());
        if (query.where() == null || !names(query.where(), "archived")) {
            where = where.and(ARCHIVED.eq(false));
        }
        List<SortField<?>> order = new ArrayList<>();
        for (Order o : query.order()) {
            Field<?> field = compiler.orderField(o);
            order.add(o.descending() ? field.desc().nullsLast() : field.asc().nullsLast());
            if (field == PROJECT_KEY) {
                order.add(o.descending() ? NUMBER.desc() : NUMBER.asc());
            }
        }
        return new Compiled(where, List.copyOf(order));
    }

    static Compiled compile(String text, Context context) {
        return compile(Odql.parse(text), context);
    }

    /** Whether a clause of the expression names the field, however it is joined or negated. */
    private static boolean names(Expr expr, String field) {
        return switch (expr) {
            case And a -> names(a.left(), field) || names(a.right(), field);
            case Or o -> names(o.left(), field) || names(o.right(), field);
            case Not n -> names(n.expr(), field);
            case Clause c -> c.field().equalsIgnoreCase(field);
        };
    }

    private Condition expr(Expr expr) {
        return switch (expr) {
            case And a -> expr(a.left()).and(expr(a.right()));
            case Or o -> expr(o.left()).or(expr(o.right()));
            case Not n -> not(expr(n.expr()));
            case Clause c -> clause(c);
        };
    }

    private Condition clause(Clause c) {
        String name = c.field().toLowerCase(Locale.ROOT);
        Matcher custom = CUSTOM_KEY.matcher(c.field());
        if (custom.matches()) {
            return custom(c, custom.group(1));
        }
        return switch (name) {
            case "project" -> text(c, PROJECT_KEY, v -> v.toUpperCase(Locale.ROOT));
            case "key" -> key(c);
            case "parent" -> parent(c);
            case "linked" -> linked(c);
            case "linktype" -> linkType(c);
            case "type" -> type(c);
            case "category" -> text(c, CATEGORY, v -> oneOf(c, v, CATEGORIES, "category"));
            case "status" -> status(c);
            case "priority" -> priority(c);
            case "assignee" -> text(c, ASSIGNEE, v -> v);
            case "reviewer" -> text(c, REVIEWER, v -> v);
            case "reporter" -> text(c, REPORTER, v -> v);
            case "team" -> team(c);
            case "level" -> level(c);
            case "labels" -> labels(c);
            case "development" -> development(c);
            case "flagged" -> text(c, FLAGGED, v -> {
                oneOf(c, v, List.of("impediment"), "flag");
                return IMPEDIMENT;
            });
            case "archived" -> archived(c);
            case "summary" -> summary(c);
            case "text" -> fullText(c);
            case "created" -> date(c, CREATED_AT);
            case "updated" -> date(c, UPDATED_AT);
            case "resolved" -> date(c, RESOLVED_AT);
            case "start" -> day(c, START_ON);
            case "due" -> day(c, DUE_ON);
            case "sprint" -> sprint(c);
            case "points" -> number(c, POINTS);
            case "originalestimate" -> duration(c, ORIGINAL_ESTIMATE);
            case "remainingestimate" -> duration(c, REMAINING_ESTIMATE);
            case "timespent" -> duration(c, TIME_SPENT);
            case "rank" -> throw error(c.at(), "rank can only be used in ORDER BY", null);
            default -> throw error(c.at(), "Unknown field '" + c.field() + "'", String.join(" ", FIELDS));
        };
    }

    // Fields

    /** A text field: = != IN NOT IN IS EMPTY, values normalised by {@code value}; functions only currentUser(). */
    private Condition text(Clause c, Field<String> field, Function<String, String> value) {
        return switch (c.op()) {
            case "=" -> field.eq(value.apply(word(c, c.values().getFirst())));
            case "!=" -> field.ne(value.apply(word(c, c.values().getFirst())));
            case "in" -> field.in(words(c).stream().map(value).toList());
            case "notin" -> field.notIn(words(c).stream().map(value).toList());
            case "empty" -> field.isNull();
            case "notempty" -> field.isNotNull();
            default -> throw notAllowed(c, "= != IN NOT IN IS EMPTY");
        };
    }

    /**
     * {@code type}: a type, or in IN and NOT IN also {@code standardIssueTypes()} (task, bug, story, epic) and
     * {@code subTaskIssueTypes()} (subtask), as in Jira; the types are fixed until they can be configured.
     */
    private Condition type(Clause c) {
        if (!c.op().equals("in") && !c.op().equals("notin")) {
            return text(c, TYPE, v -> oneOf(c, v, TYPES, "type"));
        }
        List<String> types = new ArrayList<>();
        for (Value v : c.values()) {
            if (!v.function()) {
                types.add(oneOf(c, v.text(), TYPES, "type"));
            } else if (v.text().equalsIgnoreCase("standardIssueTypes")) {
                types.addAll(STANDARD_TYPES);
            } else if (v.text().equalsIgnoreCase("subTaskIssueTypes")) {
                types.addAll(SUBTASK_TYPES);
            } else {
                throw error(v.at(), "Unknown function " + v.text() + "() for type",
                        "standardIssueTypes() subTaskIssueTypes()");
            }
        }
        return c.op().equals("in") ? TYPE.in(types) : TYPE.notIn(types);
    }

    /**
     * {@code parent} (ADR-28): the children of the issues with these keys, also by a key a parent had before it moved
     * (ADR-27); IS EMPTY for the issues without a parent.
     */
    private Condition parent(Clause c) {
        Function<String, String> upper = v -> v.toUpperCase(Locale.ROOT);
        return switch (c.op()) {
            case "=", "in" -> PARENT_KEY.in(parentKeys(words(c).stream().map(upper).toArray(String[]::new)));
            case "!=", "notin" -> PARENT_KEY.isNull()
                    .or(PARENT_KEY.notIn(parentKeys(words(c).stream().map(upper).toArray(String[]::new))));
            case "empty" -> PARENT_KEY.isNull();
            case "notempty" -> PARENT_KEY.isNotNull();
            default -> throw notAllowed(c, "= != IN NOT IN IS EMPTY");
        };
    }

    /** The keys now of the issues these keys name, in the tenant of the row: the keys themselves and moved ones. */
    private static org.jooq.Select<org.jooq.Record1<String>> parentKeys(String[] keys) {
        // The fields of a plain table are not known to jOOQ: they are named on the alias.
        Table<?> parent = DOC.as("parent_doc");
        Field<String> key = field(name("parent_doc", ISSUE_KEY.getName()), SQLDataType.VARCHAR);
        Field<String[]> moved = field(name("parent_doc", MOVED_KEYS.getName()), SQLDataType.CLOB.array());
        Field<String> tenant = field(name("parent_doc", TENANT_ID.getName()), SQLDataType.VARCHAR);
        Field<String> outerTenant = field(name("issue_doc", TENANT_ID.getName()), SQLDataType.VARCHAR);
        return select(key).from(parent).where(tenant.eq(outerTenant))
                .and(key.in(keys).or(condition("{0} && {1}", moved, val(keys, MOVED_KEYS))));
    }

    /**
     * {@code key}: the key now, or one the issue had before it moved to another project (ADR-27); in IN and NOT IN also
     * {@code linkedIssues(WEB-4)} and {@code linkedIssues(WEB-4, blocks)}, as in Jira (ADR-29).
     */
    private Condition key(Clause c) {
        Function<String, String> upper = v -> v.toUpperCase(Locale.ROOT);
        boolean list = c.op().equals("in") || c.op().equals("notin");
        if (list && c.values().stream().anyMatch(v -> v.function() && v.text().equalsIgnoreCase("linkedIssues"))) {
            Condition any = falseCondition();
            List<String> keys = new ArrayList<>();
            for (Value v : c.values()) {
                if (v.function() && v.text().equalsIgnoreCase("linkedIssues")) {
                    any = any.or(linkedIssues(v));
                } else {
                    keys.add(upper.apply(word(c, v)));
                }
            }
            if (!keys.isEmpty()) {
                String[] named = keys.toArray(String[]::new);
                any = any.or(ISSUE_KEY.in(named)).or(condition("{0} && {1}", MOVED_KEYS, val(named, MOVED_KEYS)));
            }
            return c.op().equals("in") ? any : not(any);
        }
        return switch (c.op()) {
            case "=", "in" -> {
                String[] keys = words(c).stream().map(upper).toArray(String[]::new);
                yield ISSUE_KEY.in(keys).or(condition("{0} && {1}", MOVED_KEYS, val(keys, MOVED_KEYS)));
            }
            case "!=", "notin" -> {
                String[] keys = words(c).stream().map(upper).toArray(String[]::new);
                yield ISSUE_KEY.notIn(keys).and(not(condition("{0} && {1}", MOVED_KEYS, val(keys, MOVED_KEYS))));
            }
            default -> text(c, ISSUE_KEY, upper);
        };
    }

    /** {@code linked} (ADR-29): linked in any way to the issues with these keys; IS EMPTY for the issues without links. */
    private Condition linked(Clause c) {
        return switch (c.op()) {
            case "=", "in" -> linkedTo(keys(c), List.of("i:"));
            case "!=", "notin" -> not(linkedTo(keys(c), List.of("i:")));
            case "empty" -> field("cardinality({0})", Integer.class, LINKS).eq(0);
            case "notempty" -> field("cardinality({0})", Integer.class, LINKS).gt(0);
            default -> throw notAllowed(c, "= != IN NOT IN IS EMPTY");
        };
    }

    /** {@code linkType} (ADR-29): with a link of these types, by their codes, from either end. */
    private Condition linkType(Clause c) {
        List<String> codes = context.relations().stream().map(Issues.LinkRelation::type).distinct().toList();
        Function<List<String>, Condition> any = types -> condition("{0} && {1}", LINKS,
                val(types.stream().map(t -> "t:" + oneOf(c, t, codes, "link type")).toArray(String[]::new), LINKS));
        return switch (c.op()) {
            case "=" -> any.apply(List.of(word(c, c.values().getFirst())));
            case "!=" -> not(any.apply(List.of(word(c, c.values().getFirst()))));
            case "in" -> any.apply(words(c));
            case "notin" -> not(any.apply(words(c)));
            case "empty" -> field("cardinality({0})", Integer.class, LINKS).eq(0);
            case "notempty" -> field("cardinality({0})", Integer.class, LINKS).gt(0);
            default -> throw notAllowed(c, "= != IN NOT IN IS EMPTY");
        };
    }

    /**
     * {@code linkedIssues(WEB-4)}: the issues linked to WEB-4; {@code linkedIssues(WEB-4, blocks)}: those WEB-4 reads
     * so, by the relation of the API ({@code blocks}, {@code blocked_by}, {@code causes:inward}).
     */
    private Condition linkedIssues(Value f) {
        if (f.args().isEmpty() || f.args().size() > 2 || f.args().stream().anyMatch(Value::function)) {
            throw error(f.at(), "linkedIssues() takes an issue key and, if wanted, a relation",
                    "linkedIssues(WEB-4) linkedIssues(WEB-4, blocks)");
        }
        String[] key = {f.args().getFirst().text().toUpperCase(Locale.ROOT)};
        if (f.args().size() == 1) {
            return linkedTo(key, List.of("i:"));
        }
        Value named = f.args().get(1);
        String relation = named.text().toLowerCase(Locale.ROOT);
        Issues.LinkRelation end = context.relations().stream().filter(r -> r.relation().equals(relation)).findFirst()
                .orElseThrow(() -> error(named.at(), "Unknown relation '" + named.text() + "'",
                        String.join(" ", context.relations().stream().map(Issues.LinkRelation::relation).toList())));
        // The other issue holds the word of the link with its own end: the opposite of the one WEB-4 reads.
        List<String> prefixes = end.symmetric()
                ? List.of(Docs.relationWord(end.type(), true, ""), Docs.relationWord(end.type(), false, ""))
                : List.of(Docs.relationWord(end.type(), !end.outward(), ""));
        return linkedTo(key, prefixes);
    }

    /**
     * The issues with a word in {@link Docs#LINKS} made of one of the prefixes and an issue these keys name (also by
     * a key it had before it moved), of the tenant of the row and of a project the user sees, and which the user sees by
     * its security level (ADR-34): a restricted key is not told apart from one that does not exist.
     */
    private Condition linkedTo(String[] keys, List<String> prefixes) {
        SecurityLevels.Reach reach = context.reach();
        return condition("{0} && array(select p || l.issue_id::text from odt_search.issue_doc l, unnest({1}) p "
                        + "where l.tenant_id = issue_doc.tenant_id and l.project_id = any({2}) "
                        + "and (l.issue_key = any({3}) or l.moved_keys && {3}) "
                        + "and (l.security_level_id is null or l.security_level_id = any({4}) "
                        + "or l.security_level_id = any({5}) and l.reporter = {7} "
                        + "or l.security_level_id = any({6}) and l.assignee = {7}))", LINKS,
                val(prefixes.toArray(String[]::new), LINKS),
                val(context.visible().toArray(UUID[]::new), SQLDataType.UUID.array()),
                val(keys, MOVED_KEYS),
                val(reach.always().toArray(UUID[]::new), SQLDataType.UUID.array()),
                val(reach.asReporter().toArray(UUID[]::new), SQLDataType.UUID.array()),
                val(reach.asAssignee().toArray(UUID[]::new), SQLDataType.UUID.array()),
                val(context.username(), SQLDataType.VARCHAR));
    }

    private String[] keys(Clause c) {
        return words(c).stream().map(v -> v.toUpperCase(Locale.ROOT)).toArray(String[]::new);
    }

    private Condition priority(Clause c) {
        Function<Value, Integer> order = v -> PRIORITIES.indexOf(oneOf(c, word(c, v), PRIORITIES, "priority")) + 1;
        return switch (c.op()) {
            case "<" -> PRIORITY_ORDER.lt(order.apply(c.values().getFirst()).shortValue());
            case "<=" -> PRIORITY_ORDER.le(order.apply(c.values().getFirst()).shortValue());
            case ">" -> PRIORITY_ORDER.gt(order.apply(c.values().getFirst()).shortValue());
            case ">=" -> PRIORITY_ORDER.ge(order.apply(c.values().getFirst()).shortValue());
            case "empty", "notempty" -> throw notAllowed(c, "= != < <= > >= IN NOT IN");
            default -> text(c, Docs.PRIORITY, v -> oneOf(c, v, PRIORITIES, "priority"));
        };
    }

    private Condition labels(Clause c) {
        return switch (c.op()) {
            case "=" -> LABELS.contains(new String[] {word(c, c.values().getFirst())});
            case "!=" -> not(LABELS.contains(new String[] {word(c, c.values().getFirst())}));
            case "in" -> condition("{0} && {1}", LABELS, val(words(c).toArray(String[]::new), LABELS));
            case "notin" -> not(condition("{0} && {1}", LABELS, val(words(c).toArray(String[]::new), LABELS)));
            case "empty" -> field("cardinality({0})", Integer.class, LABELS).eq(0);
            case "notempty" -> field("cardinality({0})", Integer.class, LABELS).gt(0);
            default -> throw notAllowed(c, "= != IN NOT IN IS EMPTY");
        };
    }

    /** {@code development = pr-open}: the issues with an open pull request (ADR-35); IS EMPTY, without anything. */
    private Condition development(Clause c) {
        return switch (c.op()) {
            case "=" -> DEVELOPMENT.contains(new String[] {state(c, c.values().getFirst())});
            case "!=" -> not(DEVELOPMENT.contains(new String[] {state(c, c.values().getFirst())}));
            case "in" -> condition("{0} && {1}", DEVELOPMENT, val(states(c), DEVELOPMENT));
            case "notin" -> not(condition("{0} && {1}", DEVELOPMENT, val(states(c), DEVELOPMENT)));
            case "empty" -> field("cardinality({0})", Integer.class, DEVELOPMENT).eq(0);
            case "notempty" -> field("cardinality({0})", Integer.class, DEVELOPMENT).gt(0);
            default -> throw notAllowed(c, "= != IN NOT IN IS EMPTY");
        };
    }

    private String state(Clause c, Value v) {
        return oneOf(c, word(c, v), DEVELOPMENT_STATES, "development state");
    }

    private String[] states(Clause c) {
        return c.values().stream().map(v -> state(c, v)).toArray(String[]::new);
    }

    /** {@code archived} (ADR-39): {@code true} or {@code false}. */
    private Condition archived(Clause c) {
        Function<String, Boolean> value = v -> Boolean.parseBoolean(oneOf(c, v, List.of("true", "false"), "value"));
        return switch (c.op()) {
            case "=" -> ARCHIVED.eq(value.apply(word(c, c.values().getFirst())));
            case "!=" -> ARCHIVED.ne(value.apply(word(c, c.values().getFirst())));
            case "in" -> ARCHIVED.in(words(c).stream().map(value).toList());
            case "notin" -> ARCHIVED.notIn(words(c).stream().map(value).toList());
            default -> throw notAllowed(c, "= != IN NOT IN");
        };
    }

    private Condition summary(Clause c) {
        return switch (c.op()) {
            case "~" -> contains(SUMMARY, word(c, c.values().getFirst()));
            case "!~" -> not(contains(SUMMARY, word(c, c.values().getFirst())));
            case "=" -> SUMMARY.eq(word(c, c.values().getFirst()));
            case "!=" -> SUMMARY.ne(word(c, c.values().getFirst()));
            default -> throw notAllowed(c, "~ !~ = !=");
        };
    }

    private static Condition contains(Field<String> field, String text) {
        String pattern = "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return fold(field).like(fold(val(pattern)), '\\');
    }

    /** {@code text ~ "two words"}: every word, as the start of a word of the summary, description or labels. */
    private Condition fullText(Clause c) {
        if (!c.op().equals("~") && !c.op().equals("!~")) {
            throw notAllowed(c, "~ !~");
        }
        List<String> words = new ArrayList<>();
        for (String w : word(c, c.values().getFirst()).split("[^\\p{L}\\p{N}]+")) {
            if (!w.isEmpty()) {
                words.add(w + ":*");
            }
        }
        if (words.isEmpty()) {
            throw error(c.values().getFirst().at(), "Expected some words to search", "a text");
        }
        Condition matches = condition("{0} @@ to_tsquery('simple', odt_search.fold({1}))", TSV,
                val(String.join(" & ", words)));
        return c.op().equals("~") ? matches : not(matches);
    }

    private Condition date(Clause c, Field<OffsetDateTime> field) {
        if (c.op().equals("empty")) {
            return field.isNull();
        }
        if (c.op().equals("notempty")) {
            return field.isNotNull();
        }
        if (c.op().equals("in") || c.op().equals("notin") || c.op().contains("~")) {
            throw notAllowed(c, "= != < <= > >= IS EMPTY");
        }
        LocalDate day = day(c.values().getFirst());
        OffsetDateTime start = day.atStartOfDay(context.zone()).toOffsetDateTime();
        OffsetDateTime end = day.plusDays(1).atStartOfDay(context.zone()).toOffsetDateTime();
        return switch (c.op()) {
            case "=" -> field.ge(start).and(field.lt(end));
            case "!=" -> field.lt(start).or(field.ge(end));
            case "<" -> field.lt(start);
            case "<=" -> field.lt(end);
            case ">" -> field.ge(end);
            case ">=" -> field.ge(start);
            default -> throw notAllowed(c, "= != < <= > >= IS EMPTY");
        };
    }

    /** A day without a time ({@code due}, ADR-19): the same values and operators as the other dates. */
    private Condition day(Clause c, Field<LocalDate> field) {
        if (c.op().equals("empty")) {
            return field.isNull();
        }
        if (c.op().equals("notempty")) {
            return field.isNotNull();
        }
        if (c.op().equals("in") || c.op().equals("notin") || c.op().contains("~")) {
            throw notAllowed(c, "= != < <= > >= IS EMPTY");
        }
        LocalDate day = day(c.values().getFirst());
        return switch (c.op()) {
            case "=" -> field.eq(day);
            case "!=" -> field.ne(day);
            case "<" -> field.lt(day);
            case "<=" -> field.le(day);
            case ">" -> field.gt(day);
            case ">=" -> field.ge(day);
            default -> throw notAllowed(c, "= != < <= > >= IS EMPTY");
        };
    }

    private Condition number(Clause c, Field<Integer> field) {
        return switch (c.op()) {
            case "=" -> field.eq(integer(c.values().getFirst()));
            case "!=" -> field.ne(integer(c.values().getFirst()));
            case "<" -> field.lt(integer(c.values().getFirst()));
            case "<=" -> field.le(integer(c.values().getFirst()));
            case ">" -> field.gt(integer(c.values().getFirst()));
            case ">=" -> field.ge(integer(c.values().getFirst()));
            case "in" -> field.in(c.values().stream().map(this::integer).toList());
            case "notin" -> field.notIn(c.values().stream().map(this::integer).toList());
            case "empty" -> field.isNull();
            case "notempty" -> field.isNotNull();
            default -> throw notAllowed(c, "= != < <= > >= IN NOT IN IS EMPTY");
        };
    }

    /**
     * An estimate or the time spent (ADR-30), in minutes: compared with durations as Jira writes them, {@code 2h} or
     * {@code "1d 4h"}, a bare number being minutes.
     */
    private Condition duration(Clause c, Field<Integer> field) {
        return switch (c.op()) {
            case "=" -> field.eq(minutes(c.values().getFirst()));
            case "!=" -> field.ne(minutes(c.values().getFirst()));
            case "<" -> field.lt(minutes(c.values().getFirst()));
            case "<=" -> field.le(minutes(c.values().getFirst()));
            case ">" -> field.gt(minutes(c.values().getFirst()));
            case ">=" -> field.ge(minutes(c.values().getFirst()));
            case "empty" -> field.isNull();
            case "notempty" -> field.isNotNull();
            default -> throw notAllowed(c, "= != < <= > >= IS EMPTY");
        };
    }

    /** {@code team} (ADR-31): a team of the workspace by its name, in any case; the index keeps its identifier. */
    private Condition team(Clause c) {
        return switch (c.op()) {
            case "=" -> TEAM_ID.eq(teamId(c, c.values().getFirst()));
            case "!=" -> TEAM_ID.ne(teamId(c, c.values().getFirst()));
            case "in" -> TEAM_ID.in(c.values().stream().map(v -> teamId(c, v)).toList());
            case "notin" -> TEAM_ID.notIn(c.values().stream().map(v -> teamId(c, v)).toList());
            case "empty" -> TEAM_ID.isNull();
            case "notempty" -> TEAM_ID.isNotNull();
            default -> throw notAllowed(c, "= != IN NOT IN IS EMPTY");
        };
    }

    private UUID teamId(Clause c, Value v) {
        UUID id = context.teams().get(word(c, v).toLowerCase(Locale.ROOT));
        if (id == null) {
            throw error(v.at(), "No team is called '" + v.text() + "'", null);
        }
        return id;
    }

    /**
     * {@code level} (ADR-34): a security level by its name, in any case, among those of the projects the user sees;
     * a name that more projects use matches the levels of all of them.
     */
    private Condition level(Clause c) {
        return switch (c.op()) {
            case "=" -> SECURITY_LEVEL_ID.in(levelIds(c, c.values().getFirst()));
            case "!=" -> SECURITY_LEVEL_ID.notIn(levelIds(c, c.values().getFirst()));
            case "in" -> SECURITY_LEVEL_ID.in(c.values().stream().flatMap(v -> levelIds(c, v).stream()).toList());
            case "notin" -> SECURITY_LEVEL_ID.notIn(c.values().stream().flatMap(v -> levelIds(c, v).stream()).toList());
            case "empty" -> SECURITY_LEVEL_ID.isNull();
            case "notempty" -> SECURITY_LEVEL_ID.isNotNull();
            default -> throw notAllowed(c, "= != IN NOT IN IS EMPTY");
        };
    }

    private List<UUID> levelIds(Clause c, Value v) {
        List<UUID> ids = context.levels().get(word(c, v).toLowerCase(Locale.ROOT));
        if (ids == null) {
            throw error(v.at(), "No security level is called '" + v.text() + "'", null);
        }
        return ids;
    }

    /** A sprint by name (or identifier) among those of the projects the user sees; {@code openSprints()}. */
    private Condition sprint(Clause c) {
        return switch (c.op()) {
            case "=" -> SPRINT_ID.in(sprints(c, List.of(c.values().getFirst())));
            case "!=" -> SPRINT_ID.notIn(sprints(c, List.of(c.values().getFirst())));
            case "in" -> SPRINT_ID.in(sprints(c, c.values()));
            case "notin" -> SPRINT_ID.notIn(sprints(c, c.values()));
            case "empty" -> SPRINT_ID.isNull();
            case "notempty" -> SPRINT_ID.isNotNull();
            default -> throw notAllowed(c, "= != IN NOT IN IS EMPTY");
        };
    }

    private Set<UUID> sprints(Clause c, List<Value> values) {
        Set<UUID> ids = new LinkedHashSet<>();
        for (Value v : values) {
            if (v.function()) {
                if (!v.text().equalsIgnoreCase("openSprints")) {
                    throw error(v.at(), "Unknown function " + v.text() + "() for sprint", "openSprints()");
                }
                context.sprints().stream().filter(s -> !s.state().equals("completed")).forEach(s -> ids.add(s.id()));
                continue;
            }
            List<UUID> found = context.sprints().stream()
                    .filter(s -> s.name().equalsIgnoreCase(v.text()) || s.id().toString().equals(v.text()))
                    .map(Planning.Sprint::id).toList();
            if (found.isEmpty()) {
                throw error(v.at(), "No sprint is called '" + v.text() + "'", "a sprint");
            }
            ids.addAll(found);
        }
        // An empty IN would be invalid SQL: a list that finds nothing.
        if (ids.isEmpty()) {
            ids.add(new UUID(0, 0));
        }
        return ids;
    }

    /** {@code custom.<key>}: the value of a custom field (ADR-11), as text or as a number. */
    private Condition custom(Clause c, String key) {
        Field<String> text = field("({0} ->> {1})", SQLDataType.VARCHAR, CUSTOM, inline(key));
        return switch (c.op()) {
            case "=" -> customEquals(key, word(c, c.values().getFirst()));
            case "!=" -> not(customEquals(key, word(c, c.values().getFirst())));
            case "in" -> words(c).stream().map(v -> customEquals(key, v)).reduce(falseCondition(), Condition::or);
            case "notin" -> not(words(c).stream().map(v -> customEquals(key, v)).reduce(falseCondition(), Condition::or));
            case "~" -> contains(text, word(c, c.values().getFirst()));
            case "!~" -> not(contains(text, word(c, c.values().getFirst())));
            case "empty" -> field("coalesce({0}, '')", SQLDataType.VARCHAR, text).eq("");
            case "notempty" -> field("coalesce({0}, '')", SQLDataType.VARCHAR, text).ne("");
            default -> customCompare(c, key, text);
        };
    }

    /**
     * The value of the field is {@code value}, or one of its choices is (a field with several choices keeps an array:
     * containment matches an element of an array only when the value is written as an array too).
     */
    private static Condition customEquals(String key, String value) {
        Condition asText = condition("{0} @> jsonb_build_object({1}, {2}::text)", CUSTOM, val(key), val(value))
                .or(condition("{0} @> jsonb_build_object({1}, jsonb_build_array({2}::text))", CUSTOM, val(key),
                        val(value)));
        if (NUMBER_VALUE.matcher(value).matches()) {
            return asText.or(condition("{0} @> jsonb_build_object({1}, {2}::numeric)", CUSTOM, val(key),
                    val(new BigDecimal(value))));
        }
        return asText;
    }

    /** {@code < <= > >=}: numbers as numbers, anything else (dates) as text. */
    private Condition customCompare(Clause c, String key, Field<String> text) {
        String value = word(c, c.values().getFirst());
        String op = c.op();
        if (NUMBER_VALUE.matcher(value).matches()) {
            Field<Object> json = field("({0} -> {1})", Object.class, CUSTOM, inline(key));
            return condition("jsonb_typeof({0}) = 'number'", json)
                    .and(condition("{0} " + op + " to_jsonb({1}::numeric)", json, val(new BigDecimal(value))));
        }
        return switch (op) {
            case "<" -> text.lt(value);
            case "<=" -> text.le(value);
            case ">" -> text.gt(value);
            case ">=" -> text.ge(value);
            default -> throw notAllowed(c, "= != < <= > >= ~ !~ IN NOT IN IS EMPTY");
        };
    }

    // Order

    private Field<?> orderField(Order o) {
        Matcher custom = CUSTOM_KEY.matcher(o.field());
        if (custom.matches()) {
            return field("({0} ->> {1})", SQLDataType.VARCHAR, CUSTOM, inline(custom.group(1)));
        }
        return switch (o.field().toLowerCase(Locale.ROOT)) {
            case "project", "key" -> PROJECT_KEY;
            case "type" -> TYPE;
            case "status" -> STATUS;
            case "category" -> CATEGORY;
            case "priority" -> PRIORITY_ORDER;
            case "assignee" -> ASSIGNEE;
            case "reviewer" -> REVIEWER;
            case "reporter" -> REPORTER;
            case "summary" -> SUMMARY;
            case "created" -> CREATED_AT;
            case "updated" -> UPDATED_AT;
            case "resolved" -> RESOLVED_AT;
            case "start" -> START_ON;
            case "due" -> DUE_ON;
            case "points" -> POINTS;
            case "originalestimate" -> ORIGINAL_ESTIMATE;
            case "remainingestimate" -> REMAINING_ESTIMATE;
            case "timespent" -> TIME_SPENT;
            case "rank" -> RANK;
            default -> throw error(o.at(), "Cannot order by '" + o.field() + "'",
                    "project key type status category priority assignee reviewer reporter summary created updated "
                            + "resolved start due points originalEstimate remainingEstimate timeSpent rank");
        };
    }

    // Values

    /** The text of a value; {@code currentUser()} is the user of the session, other functions are errors here. */
    private String word(Clause c, Value v) {
        if (v.function()) {
            if (v.text().equalsIgnoreCase("currentUser")) {
                return context.username();
            }
            throw error(v.at(), "Unknown function " + v.text() + "() for " + c.field(), "currentUser()");
        }
        return v.text();
    }

    private List<String> words(Clause c) {
        return c.values().stream().map(v -> word(c, v)).toList();
    }

    private static String oneOf(Clause c, String value, Collection<String> allowed, String what) {
        String lower = value.toLowerCase(Locale.ROOT);
        if (!allowed.contains(lower)) {
            throw error(c.values().isEmpty() ? c.at() : c.values().getFirst().at(),
                    "Unknown " + what + " '" + value + "'", String.join(" ", allowed));
        }
        return lower;
    }

    /** A status by its code or by its name, which may stand for several codes (ADR-38). */
    private Condition status(Clause c) {
        if (!List.of("=", "!=", "in", "notin").contains(c.op())) {
            return text(c, STATUS, v -> v);
        }
        Set<String> codes = new LinkedHashSet<>();
        c.values().forEach(v -> codes.addAll(codes(c, v)));
        boolean without = c.op().equals("!=") || c.op().equals("notin");
        if (codes.size() == 1) {
            String code = codes.iterator().next();
            return without ? STATUS.ne(code) : STATUS.eq(code);
        }
        return without ? STATUS.notIn(codes) : STATUS.in(codes);
    }

    /**
     * The codes that a word of the query stands for: a code first, then the names. A word that is neither is refused, as
     * the name of a team or of a sprint is: the statuses of a project the user does not see are refused the same way.
     */
    private Set<String> codes(Clause c, Value v) {
        if (statuses == null) {
            statuses = context.statuses().get();
        }
        String said = word(c, v).trim().toLowerCase(Locale.ROOT);
        if (statuses.codes().contains(said)) {
            return Set.of(said);
        }
        String written = said.replace(' ', '_');
        Set<String> codes = new LinkedHashSet<>(statuses.names().getOrDefault(said, Set.of()));
        if (statuses.codes().contains(written)) {
            codes.add(written);
        }
        if (codes.isEmpty()) {
            throw error(v.at(), "No status is called '" + v.text() + "'", null);
        }
        return codes;
    }

    private Integer integer(Value v) {
        try {
            return Integer.valueOf(v.text());
        } catch (NumberFormatException e) {
            throw error(v.at(), "Expected a whole number, not '" + v.text() + "'", "a number");
        }
    }

    private Integer minutes(Value v) {
        try {
            return context.durations().minutesOrZero(v.text());
        } catch (Durations.WrongDuration e) {
            throw error(v.at(), "Expected a duration such as 2h or \"1d 4h\", not '" + v.text() + "'", "2h 1d 1w");
        }
    }

    /** {@code 2026-11-07}, {@code today}, or relative to today: {@code -14d}, {@code -2w}, {@code -1m}, {@code -1y}. */
    private LocalDate day(Value v) {
        String text = v.text().toLowerCase(Locale.ROOT);
        if (text.equals("today")) {
            return context.today();
        }
        Matcher relative = RELATIVE.matcher(text);
        if (relative.matches()) {
            long amount = Long.parseLong(relative.group(2)) * (relative.group(1).equals("-") ? -1 : 1);
            return switch (relative.group(3)) {
                case "d" -> context.today().plusDays(amount);
                case "w" -> context.today().plusWeeks(amount);
                case "m" -> context.today().plusMonths(amount);
                default -> context.today().plusYears(amount);
            };
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw error(v.at(), "Expected a date (2026-11-07, today, -14d), not '" + v.text() + "'", "a date");
        }
    }

    private static OdqlException notAllowed(Clause c, String allowed) {
        return error(c.at(), "The operator " + switch (c.op()) {
            case "in" -> "IN";
            case "notin" -> "NOT IN";
            case "empty" -> "IS EMPTY";
            case "notempty" -> "IS NOT EMPTY";
            default -> c.op();
        } + " cannot be used with " + c.field(), allowed);
    }

    private static OdqlException error(int at, String message, String expected) {
        return new OdqlException(at, message, expected);
    }
}
