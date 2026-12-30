/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.logicwarez.opendevtrack.agile.Planning;
import com.logicwarez.opendevtrack.search.Odql.And;
import com.logicwarez.opendevtrack.search.Odql.Clause;
import com.logicwarez.opendevtrack.search.Odql.Not;
import com.logicwarez.opendevtrack.search.Odql.OdqlException;
import com.logicwarez.opendevtrack.search.Odql.Or;
import com.logicwarez.opendevtrack.search.Odql.Query;
import com.logicwarez.opendevtrack.search.OdqlCompiler.Compiled;
import com.logicwarez.opendevtrack.search.OdqlCompiler.Context;
import com.logicwarez.opendevtrack.search.OdqlCompiler.Statuses;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Test;

/** The ODQL parser and compiler (ADR-16), without a database: the SQL they make, with the values inlined to read it. */
class OdqlTest {

    private static final UUID ACTIVE = UUID.fromString("00000000-0000-7000-8000-000000000001");
    private static final UUID PLANNED = UUID.fromString("00000000-0000-7000-8000-000000000002");
    private static final UUID DONE = UUID.fromString("00000000-0000-7000-8000-000000000003");

    private static final Context CONTEXT = new Context("mario", LocalDate.of(2026, 11, 7), ZoneId.of("UTC"),
            List.of(new Planning.Sprint(ACTIVE, UUID.randomUUID(), "Sprint 2", "active"),
                    new Planning.Sprint(PLANNED, UUID.randomUUID(), "Sprint 3", "planned"),
                    new Planning.Sprint(DONE, UUID.randomUUID(), "Sprint 1", "completed")),
            () -> new Statuses(Set.of("todo", "in_progress", "done", "in_review", "qa", "sign_off"),
                    Map.of("to do", Set.of("todo"), "in progress", Set.of("in_progress"), "in corso", Set.of("in_progress"),
                            // Two projects call two statuses so; another calls done «Shipped» and a status of its own «Done».
                            "in review", new TreeSet<>(Set.of("in_review", "qa")), "shipped", Set.of("done"),
                            "done", Set.of("sign_off"), "ready", Set.of("sign_off"))));

    private static String sql(String query) {
        return sql(query, CONTEXT);
    }

    private static String sql(String query, Context context) {
        Compiled compiled = OdqlCompiler.compile(query, context);
        return DSL.using(SQLDialect.POSTGRES).renderInlined(compiled.where());
    }

    /** The context with these statuses only. */
    private static Context with(Supplier<Statuses> statuses) {
        return new Context("mario", LocalDate.of(2026, 11, 7), ZoneId.of("UTC"), List.of(), statuses);
    }

    private static String order(String query) {
        return DSL.using(SQLDialect.POSTGRES).renderInlined(DSL.select().from(Docs.DOC)
                .orderBy(OdqlCompiler.compile(query, CONTEXT).order()));
    }

    private static OdqlException error(String query) {
        try {
            OdqlCompiler.compile(query, CONTEXT);
        } catch (OdqlException e) {
            return e;
        }
        throw new AssertionError("No error for " + query);
    }

    @Test
    void parsesPrecedenceParenthesesAndOrder() {
        Query query = Odql.parse("type = bug OR NOT (status = todo AND labels IN (a, \"b c\")) ORDER BY priority DESC, key");
        assertThat(query.where()).isInstanceOf(Or.class);
        Or or = (Or) query.where();
        assertThat(((Clause) or.left()).field()).isEqualTo("type");
        And and = (And) ((Not) or.right()).expr();
        assertThat(((Clause) and.right()).values()).extracting(Odql.Value::text).containsExactly("a", "b c");
        assertThat(query.order()).extracting(Odql.Order::field).containsExactly("priority", "key");
        assertThat(query.order().getFirst().descending()).isTrue();
        assertThat(Odql.parse("").where()).isNull();
        assertThat(Odql.parse("order by updated").where()).isNull();
        // Keywords in any case; AND binds tighter than OR.
        Query mixed = Odql.parse("a = 1 or b = 2 And c = 3");
        assertThat(((Or) mixed.where()).right()).isInstanceOf(And.class);
    }

    @Test
    void syntaxErrorsSayWhereAndWhat() {
        assertThat(error("status =").position()).isEqualTo(9);
        assertThat(error("status =").getMessage()).isEqualTo("Expected a value at the end");
        assertThat(error("status todo").getMessage()).isEqualTo("Expected an operator, not 'todo'");
        assertThat(error("status IN todo").getMessage()).isEqualTo("Expected ( and a list of values after IN");
        assertThat(error("(type = bug").getMessage()).isEqualTo("Expected )");
        assertThat(error("summary ~ \"open").position()).isEqualTo(11);
        assertThat(error("type = bug status = todo").getMessage()).isEqualTo("Unexpected 'status'");
        assertThat(error("type = bug ORDER updated").getMessage()).isEqualTo("Expected BY");
        assertThat(error("type ! bug").getMessage()).isEqualTo("Expected != or !~");
        assertThat(error("type = bug; drop").getMessage()).isEqualTo("Unexpected character ';'");
        assertThatThrownBy(() -> Odql.parse("a".repeat(Odql.MAX_LENGTH + 1))).isInstanceOf(OdqlException.class);
    }

    @Test
    void fieldsOperatorsAndValuesAreChecked() {
        assertThat(error("colour = red").getMessage()).isEqualTo("Unknown field 'colour'");
        assertThat(error("priority = urgent").getMessage()).isEqualTo("Unknown priority 'urgent'");
        assertThat(error("type ~ bug").getMessage()).isEqualTo("The operator ~ cannot be used with type");
        assertThat(error("text = word").getMessage()).isEqualTo("The operator = cannot be used with text");
        assertThat(error("points > many").getMessage()).isEqualTo("Expected a whole number, not 'many'");
        assertThat(error("timeSpent > \"2 hours\"").getMessage())
                .isEqualTo("Expected a duration such as 2h or \"1d 4h\", not '2 hours'");
        assertThat(error("timeSpent IN (1h)").getMessage()).isEqualTo("The operator IN cannot be used with timeSpent");
        assertThat(error("created > yesterday").getMessage()).startsWith("Expected a date");
        assertThat(error("sprint = \"Sprint 9\"").getMessage()).isEqualTo("No sprint is called 'Sprint 9'");
        assertThat(error("assignee = me()").getMessage()).isEqualTo("Unknown function me() for assignee");
        assertThat(error("rank = 1").getMessage()).isEqualTo("rank can only be used in ORDER BY");
        assertThat(error("type = bug ORDER BY text").getMessage()).isEqualTo("Cannot order by 'text'");
    }

    @Test
    void estimatesAndTimeSpentAreMinutes() {
        assertThat(sql("timeSpent >= \"1d 4h\"")).contains("\"time_spent\" >= 720");
        assertThat(sql("originalEstimate < 1w")).contains("\"original_estimate\" < 2400");
        assertThat(sql("remainingEstimate IS EMPTY")).contains("\"remaining_estimate\" is null");
        assertThat(order("ORDER BY timeSpent DESC")).contains("\"time_spent\" desc nulls last");
    }

    @Test
    void valuesAreNormalisedAndBound() {
        assertThat(sql("project = web AND key = web-12")).contains("\"project_key\" = 'WEB'", "\"issue_key\" in ('WEB-12')",
                "\"moved_keys\" && cast('{\"WEB-12\"}' as text[])");
        assertThat(sql("type IN (Bug, story)")).contains("\"type\" in ('bug', 'story')");
        assertThat(sql("status = \"In progress\" OR status = \"in corso\" OR status = todo"))
                .contains("\"status\" = 'in_progress'", "\"status\" = 'todo'");
        assertThat(sql("assignee = currentUser()")).contains("\"assignee\" = 'mario'");
        assertThat(sql("assignee IS EMPTY")).contains("\"assignee\" is null");
        assertThat(sql("priority >= high")).contains("\"priority_order\" >= 4");
        // A value never becomes SQL: quotes stay inside a bound text.
        assertThat(sql("summary = \"x' OR 1=1 --\"")).contains("\"summary\" = 'x'' OR 1=1 --'");
    }

    @Test
    void aNameOfAStatusStandsForItsCodes() {
        assertThat(sql("status = \"Ready\"")).isEqualTo(sql("status = sign_off")).contains("\"status\" = 'sign_off'");
        assertThat(sql("status = \" rEADY \"")).isEqualTo(sql("status = sign_off"));
        assertThat(sql("status != ready")).isEqualTo(sql("status != sign_off")).contains("\"status\" <> 'sign_off'");
        assertThat(sql("status = \"In review\"")).contains("\"status\" in ('in_review', 'qa')");
        assertThat(sql("status != \"in REVIEW\"")).contains("\"status\" not in ('in_review', 'qa')");
        assertThat(sql("status IN (\"In review\", shipped, qa)")).contains("\"status\" in ('in_review', 'qa', 'done')");
        assertThat(sql("status NOT IN (\"In review\", shipped, qa)")).contains("\"status\" not in ('in_review', 'qa', 'done')");
        // A code wins over the name of another status; with spaces it is a code too, beside the name.
        assertThat(sql("status = done")).contains("\"status\" = 'done'");
        assertThat(sql("status = \"Sign off\"")).contains("\"status\" = 'sign_off'");
        assertThat(sql("status = \"sign off\"", with(() -> new Statuses(Set.of("sign_off", "legal"),
                Map.of("sign off", Set.of("legal")))))).contains("\"status\" in ('legal', 'sign_off')");
        // What nobody uses is refused, where it is written, also in a list or in what must not be.
        assertThat(error("status = \"Nothing like it\"").getMessage()).isEqualTo("No status is called 'Nothing like it'");
        assertThat(error("status IN (todo, in_reviw)").getMessage()).isEqualTo("No status is called 'in_reviw'");
        assertThat(error("status IN (todo, in_reviw)").position()).isEqualTo(18);
        assertThat(error("status != in_reviw").getMessage()).isEqualTo("No status is called 'in_reviw'");
        assertThat(error("status ~ review").getMessage()).isEqualTo("The operator ~ cannot be used with status");
    }

    @Test
    void theStatusesAreAskedOnceAndOnlyByAClauseThatNamesOne() {
        AtomicInteger asked = new AtomicInteger();
        Context context = with(() -> {
            asked.incrementAndGet();
            return new Statuses(Set.of("todo", "done", "other"), Map.of());
        });
        sql("type = bug AND category = todo AND status IS NOT EMPTY ORDER BY status", context);
        assertThat(asked).hasValue(0);
        sql("status = todo OR status IN (todo, done) OR NOT status = other", context);
        assertThat(asked).hasValue(1);
    }

    @Test
    void textLabelsDatesSprintsAndCustomFields() {
        assertThat(sql("text ~ \"caffè, perché!\"")).contains("to_tsquery('simple', odt_search.fold('caffè:* & perché:*'))");
        assertThat(sql("summary ~ \"50%_off\"")).contains("like odt_search.fold('%50\\%\\_off%') escape '\\'");
        assertThat(sql("labels = backend")).contains("\"labels\" @> cast('{\"backend\"}' as text[])");
        assertThat(sql("labels IS EMPTY")).contains("cardinality(\"labels\") = 0");
        assertThat(sql("created >= -7d")).contains("\"created_at\" >= timestamp with time zone '2026-10-31 00:00:00+00:00'");
        assertThat(sql("updated = 2026-11-01")).contains("'2026-11-01 00:00:00+00:00'", "'2026-11-02 00:00:00+00:00'");
        assertThat(sql("resolved <= today")).contains("\"resolved_at\" < timestamp with time zone '2026-11-08 00:00:00+00:00'");
        assertThat(sql("due < today")).contains("\"due_on\" < date '2026-11-07'");
        assertThat(sql("due <= 7d")).contains("\"due_on\" <= date '2026-11-14'");
        assertThat(sql("due IS EMPTY")).contains("\"due_on\" is null");
        assertThat(sql("reviewer = currentUser()")).contains("\"reviewer\" =");
        assertThat(sql("sprint IN openSprints()")).contains(ACTIVE.toString(), PLANNED.toString()).doesNotContain(DONE.toString());
        assertThat(sql("sprint = \"sprint 1\"")).contains(DONE.toString());
        assertThat(sql("sprint IS EMPTY")).contains("\"sprint_id\" is null");
        assertThat(sql("custom.customer = ACME")).contains("\"custom\" @> jsonb_build_object('customer', 'ACME'::text)",
                "\"custom\" @> jsonb_build_object('customer', jsonb_build_array('ACME'::text))");
        assertThat(sql("custom.severity > 2")).contains("jsonb_typeof", "to_jsonb(2::numeric)");
        assertThat(sql("custom.severity = 2")).contains("::numeric");
    }

    @Test
    void archivedIssuesAreLeftOutUnlessTheQueryNamesTheField() {
        for (String query : List.of("", "ORDER BY key", "type = bug", "type = bug OR NOT (status = todo)")) {
            assertThat(sql(query)).as(query).contains("\"archived\" = false");
        }
        assertThat(sql("archived = true")).contains("\"archived\" = true").doesNotContain("false");
        assertThat(sql("ARCHIVED = TRUE")).isEqualTo(sql("archived = true"));
        assertThat(sql("archived IN (true, False)")).contains("\"archived\" in (", "true", "false");
        assertThat(sql("archived NOT IN (true)")).contains("\"archived\" not in (").doesNotContain("false");
        assertThat(sql("archived != true")).contains("\"archived\" <> true").doesNotContain("false");
        // Named anywhere in the query, also inside NOT and OR: the whole query says which issues it wants.
        assertThat(sql("NOT archived = true")).contains("\"archived\"").doesNotContain("false");
        assertThat(sql("type = bug OR archived = true")).contains("\"archived\" = true").doesNotContain("false");
        assertThat(sql("type = bug AND (summary ~ x OR NOT archived = true)")).doesNotContain("false");

        assertThat(error("archived = yes").getMessage()).isEqualTo("Unknown value 'yes'");
        assertThat(error("archived = yes").position()).isEqualTo(12);
        assertThat(error("archived IN (true, maybe)").getMessage()).isEqualTo("Unknown value 'maybe'");
        assertThat(error("archived IS EMPTY").getMessage()).isEqualTo("The operator IS EMPTY cannot be used with archived");
        assertThat(error("archived IS NOT EMPTY").getMessage())
                .isEqualTo("The operator IS NOT EMPTY cannot be used with archived");
        assertThat(error("archived ~ x").getMessage()).isEqualTo("The operator ~ cannot be used with archived");
        assertThat(error("archived > true").getMessage()).isEqualTo("The operator > cannot be used with archived");
        assertThat(error("type = bug ORDER BY archived").getMessage()).isEqualTo("Cannot order by 'archived'");
        for (String query : List.of("archived = yes", "archived IS EMPTY", "archived ~ x", "archived > true",
                "ORDER BY archived")) {
            assertThat(error(query).position()).as(query).isPositive();
        }
    }

    @Test
    void orderByFieldsWithTheKeyByNumber() {
        assertThat(order("ORDER BY key DESC")).contains("\"project_key\" desc nulls last", "\"number\" desc");
        assertThat(order("type = bug ORDER BY priority, rank")).contains("\"priority_order\" asc nulls last", "\"rank\" asc");
        assertThat(OdqlCompiler.compile("type = bug", CONTEXT).order()).isEmpty();
    }
}
