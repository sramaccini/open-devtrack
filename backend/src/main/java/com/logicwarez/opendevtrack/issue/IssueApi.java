/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.issue;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Requests and answers of {@link IssueController}. A status or a transition is its code, the value to send back in a
 * request; {@code statusLabel}, {@code label} and {@code toLabel} are only to be shown, in the language of the request
 * (ADR-38).
 */
final class IssueApi {

    private IssueApi() {
    }

    /** A row of the issue list; {@code overdue} when past its due date and not done (ADR-19). */
    record IssueRow(String key, long number, String type, String summary, String status, String statusLabel,
                    String priority, String assignee, LocalDate dueOn, String overdue, List<String> labels,
                    Instant updatedAt, boolean flagged) {
    }

    /** A label already used in a project, for the suggestions of the tags field of Quadrava (request Q5). */
    record LabelRow(String name) {
    }

    /**
     * An issue; {@code restoreParentFirst} on an archived subtask whose parent is archived too, also a parent that the
     * user does not see: it is restored after it (ADR-39).
     */
    record IssueView(String key, String project, long number, String type, String summary, String description,
                     String status, String statusLabel, String priority, String assignee, String reporter, LocalDate dueOn,
                     LocalDate startOn, String reviewer, List<String> labels, Map<String, Object> custom, Instant createdAt, Instant updatedAt, long version, boolean watching,
                     boolean flagged, boolean archived, Instant archivedAt, String archivedBy,
                     boolean restoreParentFirst, long votes, boolean voted, ParentView parent, String parentKey,
                     String originalEstimate, Integer originalEstimateMinutes, String remainingEstimate,
                     Integer remainingEstimateMinutes, String timeSpent, int timeSpentMinutes, String team,
                     String securityLevel, LayoutView layout, @JsonProperty("_perm") Map<String, Boolean> perm) {
    }

    /**
     * The layout of the type of an issue (ADR-32): the optional system fields it hides and requires, and the template of
     * its description, {@code null} for none.
     */
    record LayoutView(List<String> hidden, List<String> required, String template) {
    }

    /**
     * The parent of an issue (ADR-28): an epic, or the issue of a subtask; {@code parentKey} in the issue is its key alone,
     * as a field of a form. {@code archived} as in the issue (ADR-39).
     */
    record ParentView(String key, String summary, String type, String status, String statusLabel, boolean archived) {
    }

    /**
     * The children of an issue (ADR-28): its subtasks, or the issues of an epic, in the order of their numbers, with how
     * many are in each category of status ({@code todo}, {@code in_progress}, {@code done}) and the type a new child
     * takes ({@code subtask}, or {@code task} under an epic; null when the issue cannot have children); {@code keys}
     * lists the keys in a text, for the confirm of a delete. The archived children of an issue that is not archived are
     * left out of {@code items} and of the counts, and {@code archivedKeys} names them in the same way, since a delete or
     * a move takes them too (ADR-39); an archived issue lists all its children.
     */
    record Children(List<ChildRow> items, Map<String, Integer> progress, int done, int total, String childType,
                    String keys, String archivedKeys) {
    }

    /**
     * An epic not done, for the panel of the backlog (ADR-28): {@code done} and {@code total} of its issues, and
     * {@code progress} as «3/5». {@code label} is the key with the summary, {@code statusLabel} the text of the status.
     */
    record EpicRow(String key, String summary, String label, String status, String statusLabel, String category,
                   int done, int total, String progress) {
    }

    /** Issues of a project to put in {@code epic}, or out of their epic without it. */
    record EpicRequest(List<String> issues, String epic) {
    }

    /** How many issues changed epic. */
    record EpicAnswer(int changed) {
    }

    /** An issue that can be the parent of one of a type (ADR-28), for the lookup of the field: its key and a label. */
    record ParentCandidate(String key, String label) {
    }

    record ChildRow(String key, String type, String summary, String status, String statusLabel, String category,
                    String priority, String assignee, boolean archived) {
    }

    /**
     * A transition that can run now: its code, the name that the project gave it, or null, and the text to show for it
     * ({@code label}); the status it leads to, the text to show for that ({@code toLabel}) and its category (todo,
     * in_progress, done); the version of the issue to send back.
     */
    record TransitionView(String code, String name, String label, String to, String toLabel, String category,
                          long version) {
    }

    record TransitionRequest(String transition, Long version) {
    }

    /**
     * The workflow an issue follows, to draw it: its name, the status of the issue, the text to show for it
     * ({@code statusLabel}, ADR-38) and its category, the statuses in order with their category, and every transition
     * ({@code from} null when it starts from any status), without their guards. Statuses and transitions have the
     * {@code name} that the project gave them, or null, and the text to show ({@code label}).
     */
    record IssueWorkflow(String name, String status, String statusLabel, String category,
                         List<IssueWorkflowStatus> statuses, List<IssueWorkflowTransition> transitions) {
    }

    record IssueWorkflowStatus(String code, String name, String label, String category) {
    }

    record IssueWorkflowTransition(String code, String name, String label, String from, String to) {
    }

    /**
     * Fields of a change of some of them, with the version read: an absent field keeps its value, null clears it (not
     * the type, the priority or the summary), and the custom fields given leave the others as they are. A class, not a
     * record, to know which fields were sent: Jackson calls the setter of each field present, null included.
     */
    static final class IssuePatch {
        private final Set<String> given = new HashSet<>();
        private String type;
        private String summary;
        private String description;
        private String priority;
        private String assignee;
        private String dueOn;
        private String startOn;
        private String originalEstimate;
        private String remainingEstimate;
        private String reviewer;
        private String team;
        private String reporter;
        private List<String> labels;
        private Map<String, Object> custom;
        private String parent;
        private String securityLevel;
        private Long version;

        public String getType() {
            return type;
        }

        public void setType(String type) {
            this.type = type;
            given.add("type");
        }

        public String getSummary() {
            return summary;
        }

        public void setSummary(String summary) {
            this.summary = summary;
            given.add("summary");
        }

        public String getDescription() {
            return description;
        }

        public void setDescription(String description) {
            this.description = description;
            given.add("description");
        }

        public String getPriority() {
            return priority;
        }

        public void setPriority(String priority) {
            this.priority = priority;
            given.add("priority");
        }

        public String getAssignee() {
            return assignee;
        }

        public void setAssignee(String assignee) {
            this.assignee = assignee;
            given.add("assignee");
        }

        public String getDueOn() {
            return dueOn;
        }

        public void setDueOn(String dueOn) {
            this.dueOn = dueOn;
            given.add("dueOn");
        }

        public String getStartOn() {
            return startOn;
        }

        public void setStartOn(String startOn) {
            this.startOn = startOn;
            given.add("startOn");
        }

        public String getOriginalEstimate() {
            return originalEstimate;
        }

        public void setOriginalEstimate(String originalEstimate) {
            this.originalEstimate = originalEstimate;
            given.add("originalEstimate");
        }

        public String getTeam() {
            return team;
        }

        public void setTeam(String team) {
            this.team = team;
            given.add("team");
        }

        public String getRemainingEstimate() {
            return remainingEstimate;
        }

        public void setRemainingEstimate(String remainingEstimate) {
            this.remainingEstimate = remainingEstimate;
            given.add("remainingEstimate");
        }

        public String getReviewer() {
            return reviewer;
        }

        public void setReviewer(String reviewer) {
            this.reviewer = reviewer;
            given.add("reviewer");
        }

        public String getReporter() {
            return reporter;
        }

        public void setReporter(String reporter) {
            this.reporter = reporter;
            given.add("reporter");
        }

        public List<String> getLabels() {
            return labels;
        }

        public void setLabels(List<String> labels) {
            this.labels = labels;
            given.add("labels");
        }

        public Map<String, Object> getCustom() {
            return custom;
        }

        public void setCustom(Map<String, Object> custom) {
            this.custom = custom;
            given.add("custom");
        }

        public String getParent() {
            return parent;
        }

        public void setParent(String parent) {
            this.parent = parent;
            given.add("parent");
        }

        public String getSecurityLevel() {
            return securityLevel;
        }

        public void setSecurityLevel(String securityLevel) {
            this.securityLevel = securityLevel;
            given.add("securityLevel");
        }

        public Long getVersion() {
            return version;
        }

        public void setVersion(Long version) {
            this.version = version;
            given.add("version");
        }

        /** Whether the body named the field, even as null. */
        boolean has(String field) {
            return given.contains(field);
        }
    }

    /** Who to share an issue with (members of its project) and an optional message for them. */
    record ShareRequest(List<String> users, String message) {
    }

    /**
     * A move to another project (ADR-27): the key of the target, the type there (the same without it), the status in
     * the workflow of the target (the same code, else the same category, else the first status, without it), the version
     * read, the values the target cannot keep that may be dropped ({@code fields.drop}, custom fields by key), and
     * {@code dryRun} to learn what would be dropped or cleared without moving.
     */
    record ProjectMoveRequest(String project, String type, String status, Long version, ProjectMoveFields fields, Boolean dryRun) {
    }

    record ProjectMoveFields(List<String> drop) {
    }

    /**
     * What a move did, or would do with {@code dryRun}: the key now (or the one it would get), the one before, the
     * custom fields dropped, what is cleared ({@code assignee}, {@code reviewer}, {@code parent}), all of them in
     * {@code lostText} in the language of the user, and the issue after the move (null for a dry run). With ADR-28 also
     * the subtasks that move with it (their keys before the move) and the children of an epic that stay and lose their
     * parent.
     */
    record ProjectMoveAnswer(String key, String movedFrom, List<String> dropped, List<String> cleared, String lostText,
                      List<String> subtasks, List<String> detached, IssueView issue) {
    }

    /** The version read of the issue to archive or to restore (ADR-39). */
    record ArchiveRequest(Long version) {
    }

    /** The summary of a clone; without it «CLONE - » and the summary of the original. */
    record CloneRequest(String summary) {
    }

    /**
     * Fields of a new issue or of a change; {@code version} only for a change. {@code parent} (ADR-28): the key of the
     * parent, in the same project; without it the issue keeps its parent (a new one has none), and an empty one
     * removes it. {@code team} (ADR-31): the name of a team of the workspace, empty for none.
     */
    record IssueRequest(String type, String summary, String description, String priority, String assignee,
                        String dueOn, String startOn, String reviewer, List<String> labels, Map<String, Object> custom,
                        String originalEstimate, String remainingEstimate, String team, String parent, Long version,
                        String securityLevel) {

        /** A request that leaves the security level as it is. */
        IssueRequest(String type, String summary, String description, String priority, String assignee,
                     String dueOn, String startOn, String reviewer, List<String> labels, Map<String, Object> custom,
                     String originalEstimate, String remainingEstimate, String team, String parent, Long version) {
            this(type, summary, description, priority, assignee, dueOn, startOn, reviewer, labels, custom,
                    originalEstimate, remainingEstimate, team, parent, version, null);
        }
    }
}
