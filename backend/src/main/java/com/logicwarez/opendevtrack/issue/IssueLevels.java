/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.issue;

import com.logicwarez.opendevtrack.access.SecurityLevels;
import com.logicwarez.opendevtrack.issue.IssueEditor.InvalidField;
import com.logicwarez.opendevtrack.platform.CurrentUser;
import com.logicwarez.opendevtrack.project.ProjectRef;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The security level of the issues (ADR-34): chosen by name with {@code odt.issue.secure}, only among the levels the
 * user belongs to, so that they cannot lock themselves out; a subtask has the level of its parent and follows it.
 */
@Component
class IssueLevels {

    static final String SECURE = "odt.issue.secure";

    private final SecurityLevels levels;
    private final IssueRepository issues;
    private final CurrentUser user;
    private final ArchivedIssues archived;

    IssueLevels(SecurityLevels levels, IssueRepository issues, CurrentUser user, ArchivedIssues archived) {
        this.archived = archived;
        this.levels = levels;
        this.issues = issues;
        this.user = user;
    }

    /** The user may not set the level. */
    static final class NotAllowed extends Exception {
        NotAllowed() {
            super("Only who has odt.issue.secure sets the security level", null, false, false);
        }
    }

    /**
     * The level asked by its name, {@code null} for an empty name (no level). The user needs {@code odt.issue.secure}
     * and must belong to the level, for the issue as it will be ({@code reporter}, {@code assignee}).
     */
    UUID chosen(ProjectRef project, String name, Set<String> permissions, String reporter, String assignee)
            throws InvalidField, NotAllowed {
        if (!permissions.contains(SECURE)) {
            throw new NotAllowed();
        }
        if (name == null || name.isBlank()) {
            return null;
        }
        SecurityLevels.Level level = levels.named(project.id(), name)
                .orElseThrow(() -> new InvalidField("No security level with this name in the project"));
        if (!levels.sees(project.id(), level.id(), reporter, assignee, user.username())) {
            throw new InvalidField("Choose a security level you belong to");
        }
        return level.id();
    }

    /** The level of the parent of a subtask. */
    UUID ofParent(UUID parentId) {
        return parentId == null ? null : issues.findById(parentId).map(IssueEntity::securityLevelId).orElse(null);
    }

    /** The name of a level, {@code null} for none. */
    String name(UUID levelId) {
        return levelId == null ? null : levels.names(List.of(levelId)).get(levelId);
    }

    /**
     * The subtasks of an issue take its level (ADR-28: they follow their parent), also the archived ones (ADR-39); those
     * that changed.
     */
    List<IssueEntity> follow(IssueEntity parent, Instant now) {
        // The children of an epic have levels of their own.
        if (parent.type() == IssueType.EPIC) {
            return List.of();
        }
        // In the order of the archive, before they are read.
        archived.withChildren(parent.id());
        List<IssueEntity> changed = new java.util.ArrayList<>();
        for (IssueEntity child : issues.findByParentIdOrderByNumber(parent.id())) {
            if (child.type() == IssueType.SUBTASK && !java.util.Objects.equals(child.securityLevelId(),
                    parent.securityLevelId())) {
                child.secureWith(parent.securityLevelId(), now);
                changed.add(issues.save(child));
            }
        }
        return changed;
    }
}
