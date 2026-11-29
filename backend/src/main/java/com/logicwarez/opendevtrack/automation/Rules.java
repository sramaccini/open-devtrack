/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.automation;

import com.logicwarez.opendevtrack.access.ProjectAccess;
import com.logicwarez.opendevtrack.shared.Conditions;
import com.logicwarez.opendevtrack.workflow.Workflows;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * The rules of a project (ADR-33) as their admins write them, checked before they are saved. The actions are written
 * one per line, as the members of a security level are:
 * <pre>
 * transition done
 * assign reporter            (or actor, nobody, a member of the project)
 * set priority high          (priority, team, dueOn, custom.&lt;key&gt;; "none" clears)
 * add label triage
 * remove label triage
 * comment Thanks, {actor}: {key} is {status}.
 * </pre>
 * and kept as JSON ({@code {"type": "transition", "status": "done"}}).
 */
@Component
class Rules {

    static final Set<String> TRIGGERS = Set.of("issue.created", "issue.changed", "comment.posted");
    static final int MAX_RULES = 50;
    static final int MAX_ACTIONS = 10;
    static final int MAX_NAME = 100;
    static final int MAX_COMMENT = 5000;
    static final String NONE = "none";
    private static final Pattern FIELD = Pattern.compile("^[a-zA-Z][a-zA-Z0-9_.]{0,59}$");
    private static final Set<String> PRIORITIES = Set.of("lowest", "low", "medium", "high", "highest");

    private final Conditions conditions;
    private final Workflows workflows;
    private final ProjectAccess access;

    Rules(Conditions conditions, Workflows workflows, ProjectAccess access) {
        this.conditions = conditions;
        this.workflows = workflows;
        this.access = access;
    }

    /** A rule that cannot be saved, and why. */
    static final class InvalidRule extends Exception {
        InvalidRule(String message) {
            super(message, null, false, false);
        }
    }

    /** What a rule is, checked. */
    record Checked(String name, boolean enabled, String trigger, List<String> fields, String condition,
                   List<Map<String, Object>> actions) {
    }

    Checked check(UUID projectId, String name, Boolean enabled, String trigger, List<String> fields, String condition,
                  String actions) throws InvalidRule {
        String n = name == null ? "" : name.strip();
        if (n.isEmpty() || n.length() > MAX_NAME) {
            throw new InvalidRule("The name is required, at most " + MAX_NAME + " characters");
        }
        if (trigger == null || !TRIGGERS.contains(trigger)) {
            throw new InvalidRule("The trigger is one of " + String.join(", ", TRIGGERS.stream().sorted().toList()));
        }
        List<String> watched = new ArrayList<>();
        for (String f : fields == null ? List.<String>of() : fields) {
            String field = f == null ? "" : f.strip();
            if (!FIELD.matcher(field).matches()) {
                throw new InvalidRule("A field is a name such as status, assignee or custom.customer");
            }
            if (!watched.contains(field)) {
                watched.add(field);
            }
        }
        if (!watched.isEmpty() && !trigger.equals("issue.changed")) {
            throw new InvalidRule("Only issue.changed waits for some fields");
        }
        String cel = condition == null || condition.isBlank() ? null : condition.strip();
        if (cel != null) {
            Optional<String> wrong = conditions.checkRule(cel);
            if (wrong.isPresent()) {
                throw new InvalidRule("The condition is not valid: " + wrong.get());
            }
        }
        return new Checked(n, enabled == null || enabled, trigger, watched, cel, actions(projectId, actions));
    }

    private List<Map<String, Object>> actions(UUID projectId, String text) throws InvalidRule {
        List<Map<String, Object>> actions = new ArrayList<>();
        for (String raw : (text == null ? "" : text).split("\\R")) {
            String line = raw.strip();
            if (line.isEmpty()) {
                continue;
            }
            if (actions.size() == MAX_ACTIONS) {
                throw new InvalidRule("A rule has at most " + MAX_ACTIONS + " actions");
            }
            actions.add(action(projectId, line));
        }
        if (actions.isEmpty()) {
            throw new InvalidRule("A rule has at least one action");
        }
        return actions;
    }

    private Map<String, Object> action(UUID projectId, String line) throws InvalidRule {
        String[] words = line.split("\\s+", 2);
        String verb = words[0].toLowerCase(Locale.ROOT);
        String rest = words.length > 1 ? words[1].strip() : "";
        Map<String, Object> action = new LinkedHashMap<>();
        switch (verb) {
            case "transition" -> {
                if (workflows.statuses(projectId).stream().noneMatch(s -> s.code().equals(rest))) {
                    throw new InvalidRule("transition: no status " + rest + " in the workflows of the project");
                }
                action.put("type", "transition");
                action.put("status", rest);
            }
            case "assign" -> {
                if (rest.isEmpty()) {
                    throw new InvalidRule("assign: reporter, actor, nobody or a member of the project");
                }
                if (!Set.of("reporter", "actor", "nobody").contains(rest)
                        && access.role(projectId, rest).isEmpty()) {
                    throw new InvalidRule("assign: " + rest + " is not a member of the project");
                }
                action.put("type", "assign");
                action.put("to", rest);
            }
            case "set" -> {
                String[] parts = rest.split("\\s+", 2);
                String field = parts[0];
                String value = parts.length > 1 ? parts[1].strip() : "";
                if (value.isEmpty()) {
                    throw new InvalidRule("set: a field and its value, or none");
                }
                switch (field) {
                    case "priority" -> {
                        if (!PRIORITIES.contains(value)) {
                            throw new InvalidRule("set priority: one of lowest, low, medium, high, highest");
                        }
                    }
                    case "dueOn" -> {
                        if (!value.equals(NONE)) {
                            try {
                                LocalDate.parse(value);
                            } catch (DateTimeParseException e) {
                                throw new InvalidRule("set dueOn: a day as 2026-12-31, or none");
                            }
                        }
                    }
                    case "team" -> {
                        // A team of the workspace, checked when it runs
                    }
                    default -> {
                        if (!field.startsWith("custom.") || !FIELD.matcher(field).matches()) {
                            throw new InvalidRule("set: priority, team, dueOn or custom.<key>");
                        }
                    }
                }
                action.put("type", "setField");
                action.put("field", field);
                action.put("value", value.equals(NONE) ? null : value);
            }
            case "add", "remove" -> {
                String[] parts = rest.split("\\s+", 2);
                if (parts.length < 2 || !parts[0].equals("label")) {
                    throw new InvalidRule(verb + ": label and the label");
                }
                action.put("type", "setField");
                action.put("field", "labels." + verb);
                action.put("value", parts[1].strip());
            }
            case "comment" -> {
                if (rest.isEmpty() || rest.length() > MAX_COMMENT) {
                    throw new InvalidRule("comment: a text of at most " + MAX_COMMENT + " characters");
                }
                action.put("type", "comment");
                action.put("text", rest.replace("\\n", "\n"));
            }
            default -> throw new InvalidRule("An action is transition, assign, set, add label, remove label or "
                    + "comment: " + line);
        }
        return action;
    }

    /** The actions as their admins write them, one per line. */
    static String text(List<Map<String, Object>> actions) {
        List<String> lines = new ArrayList<>();
        for (Map<String, Object> a : actions) {
            lines.add(switch (String.valueOf(a.get("type"))) {
                case "transition" -> "transition " + a.get("status");
                case "assign" -> "assign " + a.get("to");
                case "comment" -> "comment " + String.valueOf(a.get("text")).replace("\n", "\\n");
                default -> {
                    String field = String.valueOf(a.get("field"));
                    Object value = a.get("value");
                    yield switch (field) {
                        case "labels.add" -> "add label " + value;
                        case "labels.remove" -> "remove label " + value;
                        default -> "set " + field + " " + (value == null ? NONE : value);
                    };
                }
            });
        }
        return String.join("\n", lines);
    }
}
