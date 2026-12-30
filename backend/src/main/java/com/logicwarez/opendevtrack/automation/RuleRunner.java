/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.automation;

import com.logicwarez.authz.session.SessionAuthentication;
import com.logicwarez.authz.session.SessionContext;
import com.logicwarez.opendevtrack.collaboration.CommentEvents.CommentPosted;
import com.logicwarez.opendevtrack.collaboration.IssueComments;
import com.logicwarez.opendevtrack.issue.IssueAutomation;
import com.logicwarez.opendevtrack.issue.IssueAutomation.Failed;
import com.logicwarez.opendevtrack.issue.IssueAutomation.Snapshot;
import com.logicwarez.opendevtrack.issue.IssueEvents.FieldChange;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueChanged;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueCreated;
import com.logicwarez.opendevtrack.shared.Conditions;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs the rules of a project after the commit of a change (ADR-33). Each rule runs in its own transaction, as its own
 * actor ({@code automation: <rule>}), with a session of that actor in the tenant of the issue: a failed action rolls
 * back what that rule did and is logged, and the change of the user is never touched. A change made by a rule starts
 * no rule. A project runs at most {@link #MAX_RUNS_A_MINUTE} rules a minute; the others are logged as skipped, as
 * are those that reach an archived issue (ADR-39).
 */
@Component
class RuleRunner {

    static final String ACTOR = "automation: ";
    static final int MAX_RUNS_A_MINUTE = 100;
    private static final String ARCHIVED = "The issue is archived";
    private static final Logger LOG = LoggerFactory.getLogger(RuleRunner.class);

    private final RuleRepository rules;
    private final RunRepository runs;
    private final IssueAutomation issues;
    private final IssueComments comments;
    private final Conditions conditions;
    private final TransactionTemplate transaction;
    private final Map<UUID, long[]> minutes = new ConcurrentHashMap<>();

    RuleRunner(RuleRepository rules, RunRepository runs, IssueAutomation issues, IssueComments comments,
               Conditions conditions, PlatformTransactionManager transactions) {
        this.rules = rules;
        this.runs = runs;
        this.issues = issues;
        this.comments = comments;
        this.conditions = conditions;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @ApplicationModuleListener
    void on(IssueCreated event) {
        run(event.projectId(), event.issueId(), event.by(), "issue.created", List.of(), Map.of(), Map.of());
    }

    @ApplicationModuleListener
    void on(IssueChanged event) {
        run(event.projectId(), event.issueId(), event.by(), "issue.changed", event.changes(), null, Map.of());
    }

    @ApplicationModuleListener
    void on(CommentPosted event) {
        if (event.edited()) {
            return;
        }
        String text = comments.body(event.commentId()).orElse(event.excerpt());
        run(event.projectId(), event.issueId(), event.by(), "comment.posted", List.of(), Map.of(),
                Map.of("text", text, "author", event.by()));
    }

    /** {@code change} null: the first of {@code changes} that the rule waits for. */
    private void run(UUID projectId, UUID issueId, String by, String trigger, List<FieldChange> changes,
                     Map<String, Object> change, Map<String, Object> comment) {
        if (by != null && by.startsWith(ACTOR)) {
            return;
        }
        List<RuleEntity> found = rules.findByProjectIdAndTriggerAndEnabledTrueOrderByName(projectId, trigger);
        for (RuleEntity rule : found) {
            Map<String, Object> theChange = change;
            if (theChange == null) {
                Optional<FieldChange> first = changes.stream()
                        .filter(c -> rule.fields().isEmpty() || rule.fields().contains(c.field())).findFirst();
                if (first.isEmpty()) {
                    continue;
                }
                theChange = new HashMap<>();
                theChange.put("field", first.get().field());
                theChange.put("from", first.get().from());
                theChange.put("to", first.get().to());
            }
            runOne(rule, issueId, by, theChange, comment);
        }
    }

    private void runOne(RuleEntity rule, UUID issueId, String by, Map<String, Object> change,
                        Map<String, Object> comment) {
        Instant now = Instant.now();
        Optional<Snapshot> issue = issues.snapshot(issueId);
        if (issue.isEmpty()) {
            return;
        }
        // Before the budget of the minute: a rule that reaches an archived issue does nothing (ADR-39).
        if (issue.get().archived()) {
            runs.save(new RunEntity(rule.id(), issueId, by, now, RunEntity.SKIPPED, ARCHIVED));
            return;
        }
        if (!allowed(rule.projectId(), now)) {
            runs.save(new RunEntity(rule.id(), issueId, by, now, RunEntity.SKIPPED,
                    "More than " + MAX_RUNS_A_MINUTE + " runs a minute in the project"));
            return;
        }
        if (!conditions.rule(rule.conditionCel(), issue.get().issue(), change, comment, by)) {
            runs.save(new RunEntity(rule.id(), issueId, by, now, RunEntity.NO_MATCH, null));
            return;
        }
        String actor = ACTOR + rule.name();
        String[] failure = new String[1];
        boolean[] archived = new boolean[1];
        SecurityContext before = SecurityContextHolder.getContext();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new SessionAuthentication(new SessionContext(actor, actor, null,
                rule.tenantId(), List.of(new SessionContext.Tenant(rule.tenantId(), rule.tenantId())), List.of(),
                List.of(), now, now.plus(10, ChronoUnit.MINUTES))));
        SecurityContextHolder.setContext(context);
        try {
            transaction.executeWithoutResult(status -> {
                // Archived since the conditions were read: the row is taken before the first action.
                if (!issues.active(issue.get().projectId(), issueId)) {
                    archived[0] = true;
                    return;
                }
                try {
                    for (Map<String, Object> action : rule.actions()) {
                        act(action, issue.get(), by, actor);
                    }
                } catch (Failed e) {
                    failure[0] = e.getMessage();
                    status.setRollbackOnly();
                }
            });
        } catch (RuntimeException e) {
            LOG.warn("Rule {} failed on issue {}", rule.id(), issueId, e);
            failure[0] = "The rule could not run: " + e.getClass().getSimpleName();
        } finally {
            SecurityContextHolder.setContext(before);
        }
        if (archived[0]) {
            runs.save(new RunEntity(rule.id(), issueId, by, now, RunEntity.SKIPPED, ARCHIVED));
            return;
        }
        runs.save(new RunEntity(rule.id(), issueId, by, now, failure[0] == null ? RunEntity.SUCCESS : RunEntity.FAILED,
                failure[0]));
    }

    private void act(Map<String, Object> action, Snapshot issue, String by, String actor) throws Failed {
        switch (String.valueOf(action.get("type"))) {
            case "transition" -> issues.transition(issue.issueId(), String.valueOf(action.get("status")), actor);
            case "assign" -> {
                String to = String.valueOf(action.get("to"));
                String who = switch (to) {
                    case "reporter" -> issue.reporter();
                    case "actor" -> by;
                    case "nobody" -> null;
                    default -> to;
                };
                issues.assign(issue.issueId(), who, actor);
            }
            case "setField" -> issues.setField(issue.issueId(), String.valueOf(action.get("field")), action.get("value"),
                    actor);
            case "comment" -> {
                Snapshot now = issues.snapshot(issue.issueId()).orElseThrow(() -> new Failed("The issue is gone"));
                comments.post(now.issueId(), now.projectId(), now.key(), actor,
                        text(String.valueOf(action.get("text")), now, by));
            }
            default -> throw new Failed("Unknown action " + action.get("type"));
        }
    }

    /** {@code {key}}, {@code {summary}}, {@code {actor}} and {@code {status}}, nothing else. */
    static String text(String template, Snapshot issue, String by) {
        return template.replace("{key}", issue.key())
                .replace("{summary}", String.valueOf(issue.issue().getOrDefault("summary", "")))
                .replace("{actor}", by == null ? "" : by)
                .replace("{status}", String.valueOf(issue.issue().getOrDefault("status", "")));
    }

    /** One more run in the minute of the project, if it has not had {@link #MAX_RUNS_A_MINUTE}. */
    private boolean allowed(UUID projectId, Instant now) {
        long minute = now.getEpochSecond() / 60;
        long[] counted = minutes.compute(projectId, (id, c) -> c == null || c[0] != minute
                ? new long[] {minute, 0} : c);
        synchronized (counted) {
            if (counted[1] >= MAX_RUNS_A_MINUTE) {
                return false;
            }
            counted[1]++;
            return true;
        }
    }
}
