/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.automation;

import static com.logicwarez.opendevtrack.shared.ConfigurationChanged.values;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.logicwarez.opendevtrack.access.ProjectAccess;
import com.logicwarez.opendevtrack.automation.Rules.Checked;
import com.logicwarez.opendevtrack.automation.Rules.InvalidRule;
import com.logicwarez.opendevtrack.issue.IssueRef;
import com.logicwarez.opendevtrack.issue.Issues;
import com.logicwarez.opendevtrack.platform.AdminLog;
import com.logicwarez.opendevtrack.platform.ApiDoc;
import com.logicwarez.opendevtrack.platform.CurrentUser;
import com.logicwarez.opendevtrack.platform.Problems;
import com.logicwarez.opendevtrack.project.ProjectRef;
import com.logicwarez.opendevtrack.project.Projects;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The automation rules of a project (ADR-33), managed by its admins ({@code odt.project.edit}), with their runs; the
 * recent runs on an issue, for them.
 */
@RestController
@Transactional(readOnly = true)
@PreAuthorize("hasAuthority('odt.project.browse')")
class RuleController {

    private static final String NOT_FOUND = "Project not found";
    private static final String NOT_AN_ADMIN = "Only an admin of the project manages its automation rules";
    private static final String RULE_NOT_FOUND = "Rule not found";
    private static final String EDIT = "odt.project.edit";
    private static final int MAX_RUNS = 50;
    private static final int MAX_ISSUE_RUNS = 20;

    private final Projects projects;
    private final RuleRepository rules;
    private final RunRepository runs;
    private final Rules checker;
    private final Issues issues;
    private final ProjectAccess access;
    private final CurrentUser user;
    private final AdminLog log;

    RuleController(Projects projects, RuleRepository rules, RunRepository runs, Rules checker, Issues issues,
                   ProjectAccess access, CurrentUser user, AdminLog log) {
        this.projects = projects;
        this.rules = rules;
        this.runs = runs;
        this.checker = checker;
        this.issues = issues;
        this.access = access;
        this.user = user;
        this.log = log;
    }

    /** A rule: its actions one per line ({@code transition done}, {@code comment Thanks}…). */
    record RuleView(UUID id, String name, boolean enabled, String trigger, List<String> fields, String condition,
                    String actions, Instant updatedAt, long version, @JsonProperty("_perm") Map<String, Boolean> perm) {
    }

    record RuleRequest(String name, Boolean enabled, String trigger, List<String> fields, String condition,
                       String actions, Long version) {
    }

    /** A run: on which issue, started by whom, and how it ended. */
    record RunView(UUID id, String rule, String issue, String actor, Instant at, String outcome, String message) {
    }

    @ApiDoc(value = "The automation rules of a project", answer = RuleView.class, list = true, project = EDIT)
    @GetMapping("/api/projects/{key}/rules")
    ResponseEntity<?> list(@PathVariable String key) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!can(project.get())) {
            return Problems.forbidden(NOT_AN_ADMIN);
        }
        return ResponseEntity.ok(rules.findByProjectIdOrderByName(project.get().id()).stream().map(RuleController::view)
                .toList());
    }

    @ApiDoc(value = "An automation rule", answer = RuleView.class, project = EDIT)
    @GetMapping("/api/projects/{key}/rules/{id}")
    ResponseEntity<?> get(@PathVariable String key, @PathVariable UUID id) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!can(project.get())) {
            return Problems.forbidden(NOT_AN_ADMIN);
        }
        return rule(project.get(), id).<ResponseEntity<?>>map(r -> ResponseEntity.ok(view(r)))
                .orElseGet(() -> Problems.notFound(RULE_NOT_FOUND));
    }

    @ApiDoc(value = "Adds an automation rule", answer = RuleView.class, status = 201, project = EDIT)
    @PostMapping("/api/projects/{key}/rules")
    @Transactional
    ResponseEntity<?> create(@PathVariable String key, @RequestBody RuleRequest request) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!can(project.get())) {
            return Problems.forbidden(NOT_AN_ADMIN);
        }
        if (rules.countByProjectId(project.get().id()) >= Rules.MAX_RULES) {
            return Problems.badRequest("A project has at most " + Rules.MAX_RULES + " rules");
        }
        Checked checked;
        try {
            checked = check(project.get(), request);
        } catch (InvalidRule e) {
            return Problems.badRequest(e.getMessage());
        }
        if (rules.existsByProjectIdAndNameIgnoreCase(project.get().id(), checked.name())) {
            return Problems.conflict("The project already has a rule with this name");
        }
        Instant now = Instant.now();
        RuleEntity rule = new RuleEntity(user.tenantId(), project.get().id(), user.username(), now);
        apply(rule, checked, now);
        rule = rules.saveAndFlush(rule);
        log.project(project.get().id(), "automation.rule_created", rule.name(), null, logged(rule));
        return ResponseEntity.status(HttpStatus.CREATED).body(view(rule));
    }

    @ApiDoc(value = "Changes an automation rule", answer = RuleView.class, project = EDIT)
    @PutMapping("/api/projects/{key}/rules/{id}")
    @Transactional
    ResponseEntity<?> edit(@PathVariable String key, @PathVariable UUID id, @RequestBody RuleRequest request) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!can(project.get())) {
            return Problems.forbidden(NOT_AN_ADMIN);
        }
        Optional<RuleEntity> found = rule(project.get(), id);
        if (found.isEmpty()) {
            return Problems.notFound(RULE_NOT_FOUND);
        }
        RuleEntity rule = found.get();
        if (request.version() == null || request.version() != rule.version()) {
            return Problems.changedMeanwhile();
        }
        Checked checked;
        try {
            checked = check(project.get(), request);
        } catch (InvalidRule e) {
            return Problems.badRequest(e.getMessage());
        }
        if (!checked.name().equalsIgnoreCase(rule.name())
                && rules.existsByProjectIdAndNameIgnoreCase(project.get().id(), checked.name())) {
            return Problems.conflict("The project already has a rule with this name");
        }
        Map<String, Object> before = logged(rule);
        apply(rule, checked, Instant.now());
        rule = rules.saveAndFlush(rule);
        log.project(project.get().id(), "automation.rule_changed", rule.name(), before, logged(rule));
        return ResponseEntity.ok(view(rule));
    }

    @ApiDoc(value = "Deletes an automation rule and its runs", status = 204, project = EDIT)
    @DeleteMapping("/api/projects/{key}/rules/{id}")
    @Transactional
    ResponseEntity<?> delete(@PathVariable String key, @PathVariable UUID id) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!can(project.get())) {
            return Problems.forbidden(NOT_AN_ADMIN);
        }
        Optional<RuleEntity> found = rule(project.get(), id);
        if (found.isEmpty()) {
            return Problems.notFound(RULE_NOT_FOUND);
        }
        rules.delete(found.get());
        log.project(project.get().id(), "automation.rule_deleted", found.get().name(), logged(found.get()), null);
        return ResponseEntity.noContent().build();
    }

    @ApiDoc(value = "The last 50 runs of a rule, the most recent first", answer = RunView.class, list = true,
            project = EDIT)
    @GetMapping("/api/projects/{key}/rules/{id}/runs")
    ResponseEntity<?> runs(@PathVariable String key, @PathVariable UUID id) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!can(project.get())) {
            return Problems.forbidden(NOT_AN_ADMIN);
        }
        Optional<RuleEntity> rule = rule(project.get(), id);
        if (rule.isEmpty()) {
            return Problems.notFound(RULE_NOT_FOUND);
        }
        Map<UUID, String> keys = new HashMap<>();
        return ResponseEntity.ok(runs.findByRuleIdOrderByAtDesc(id, Limit.of(MAX_RUNS)).stream()
                .map(r -> new RunView(r.id(), rule.get().name(), keys.computeIfAbsent(r.issueId(),
                        i -> issues.document(i).map(d -> d.key()).orElse(null)), r.actor(), r.at(), r.outcome(),
                        r.message()))
                .toList());
    }

    @ApiDoc(value = "The recent rule runs on an issue, for the admins of its project; none for the others",
            answer = RunView.class, list = true, project = "odt.issue.browse")
    @GetMapping("/api/issues/{issueKey}/rule-runs")
    ResponseEntity<?> issueRuns(@PathVariable String issueKey) {
        Optional<IssueRef> issue = issues.find(issueKey);
        if (issue.isEmpty()) {
            return Problems.notFound("Issue not found");
        }
        if (!access.permissions(issue.get().projectId(), user.username()).contains(EDIT)) {
            return ResponseEntity.ok(List.of());
        }
        Map<UUID, String> names = new HashMap<>();
        return ResponseEntity.ok(runs.findByIssueIdOrderByAtDesc(issue.get().id(), Limit.of(MAX_ISSUE_RUNS)).stream()
                .map(r -> new RunView(r.id(), names.computeIfAbsent(r.ruleId(),
                        i -> rules.findById(i).map(RuleEntity::name).orElse(null)), issue.get().key(), r.actor(),
                        r.at(), r.outcome(), r.message()))
                .toList());
    }

    private Checked check(ProjectRef project, RuleRequest r) throws InvalidRule {
        return checker.check(project.id(), r.name(), r.enabled(), r.trigger(), r.fields(), r.condition(), r.actions());
    }

    private static void apply(RuleEntity rule, Checked c, Instant now) {
        rule.edit(c.name(), c.enabled(), c.trigger(), c.fields(), c.condition(), c.actions(), now);
    }

    private Optional<RuleEntity> rule(ProjectRef project, UUID id) {
        return rules.findById(id).filter(r -> r.projectId().equals(project.id()));
    }

    private boolean can(ProjectRef project) {
        return access.permissions(project.id(), user.username()).contains(EDIT);
    }

    private static Map<String, Object> logged(RuleEntity r) {
        return values("name", r.name(), "enabled", r.enabled(), "trigger", r.trigger(),
                "fields", String.join(", ", r.fields()), "condition", r.conditionCel(),
                "actions", Rules.text(r.actions()));
    }

    private static RuleView view(RuleEntity r) {
        return new RuleView(r.id(), r.name(), r.enabled(), r.trigger(), r.fields(), r.conditionCel(),
                Rules.text(r.actions()), r.updatedAt(), r.version(), Map.of("edit", true));
    }
}
