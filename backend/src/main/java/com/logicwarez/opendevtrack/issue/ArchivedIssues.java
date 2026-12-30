/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.issue;

import com.logicwarez.opendevtrack.platform.Problems;
import jakarta.persistence.EntityManager;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The one check of the writes on an archived issue (ADR-39), for every module that writes on issues. It locks the rows
 * of the issues until the commit and says which of them are archived, so that an archive and a write at the same moment
 * do not both succeed on what each has read.
 *
 * <p>It reads with SQL: what it says is of now, whatever the persistence context holds. It runs only inside a
 * transaction that writes, and before the first change: a refusal is an answer, not an exception, and what was changed
 * before it would be committed. Every request takes its rows in one order (epics, then stories, tasks and bugs, then
 * subtasks; then by id), so two of them never end each waiting for a row of the other: take all the issues of a request
 * in one call, or a parent with what is under it with {@link #withChildren}. Who puts an issue in a status holds the
 * workflows before ({@link com.logicwarez.opendevtrack.workflow.Workflows#hold}).
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class ArchivedIssues {

    /** How the row is taken. */
    public enum Lock {
        /** For a request that writes the row of the issue. */
        CHANGE("FOR NO KEY UPDATE"),
        /** For one that writes next to it, such as a comment or a plan: two of them do not wait for each other. */
        BESIDE("FOR SHARE");

        private final String sql;

        Lock(String sql) {
            this.sql = sql;
        }
    }

    private final JdbcClient jdbc;
    private final IssueRepository issues;
    private final EntityManager entities;

    ArchivedIssues(JdbcClient jdbc, IssueRepository issues, EntityManager entities) {
        this.jdbc = jdbc;
        this.issues = issues;
        this.entities = entities;
    }

    /** Locks the rows of these issues and gives the archived ones. */
    public Set<UUID> among(Lock lock, Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Set.of();
        }
        record Row(UUID id, boolean archived) {
        }
        Set<UUID> archived = new HashSet<>();
        // One array, not a parameter for each id: a request may take all the issues of a status or of a team.
        jdbc.sql("SELECT id, archived_at IS NOT NULL AS archived FROM odt_issue.issue WHERE id = ANY (?) "
                        + "ORDER BY CASE type WHEN 'EPIC' THEN 0 WHEN 'SUBTASK' THEN 2 ELSE 1 END, id " + lock.sql)
                .param(ids.toArray(UUID[]::new)).query(Row.class).list().stream()
                .filter(Row::archived).forEach(r -> archived.add(r.id()));
        return archived;
    }

    /**
     * Locks the issue, then its children of every type, both to change them, and gives the archived ones among all: the
     * one way to take an issue together with what is under it, so that the row of the parent always comes first.
     */
    public Set<UUID> withChildren(UUID issueId) {
        Set<UUID> archived = new HashSet<>(among(Lock.CHANGE, List.of(issueId)));
        // Read after the lock of the parent: the children are those of now.
        archived.addAll(among(Lock.CHANGE, jdbc.sql("SELECT id FROM odt_issue.issue WHERE parent_id = ?")
                .param(issueId).query(UUID.class).list()));
        return archived;
    }

    /** Locks the issue and, when it is archived, gives the 409 that refuses the write. */
    public Optional<ResponseEntity<?>> refuse(Lock lock, UUID issueId) {
        return among(lock, List.of(issueId)).isEmpty() ? Optional.empty() : Optional.<ResponseEntity<?>>of(refusal());
    }

    /**
     * Locks the issue that a request of another module has found, and gives what refuses its write: the 409 when it is
     * archived, the 412 when it is no longer in the project, since what the user may do was asked for that project.
     */
    public Optional<ResponseEntity<?>> refuse(Lock lock, IssueRef issue) {
        Optional<ResponseEntity<?>> refused = refuse(lock, issue.id());
        return refused.isPresent() || stillIn(issue.projectId(), List.of(issue.id())) ? refused
                : Optional.<ResponseEntity<?>>of(Problems.changedMeanwhile());
    }

    /** Whether the issues, their rows locked by the request, are all still in the project: none moved or gone. */
    public boolean stillIn(UUID projectId, Collection<UUID> ids) {
        return jdbc.sql("SELECT count(*) FROM odt_issue.issue WHERE project_id = ? AND id = ANY (?)")
                .params(projectId, ids.toArray(UUID[]::new)).query(Integer.class).single() == new HashSet<>(ids).size();
    }

    /** The answer to a write on an archived issue. */
    public static ResponseEntity<?> refusal() {
        return Problems.conflict("The issue is archived: restore it first");
    }

    /**
     * Reads the issue again once its row is locked, since it was loaded before: what is checked next, its version
     * included, is that of the row locked. False when the issue is gone in the meantime.
     */
    boolean reread(IssueEntity issue) {
        if (!issues.existsById(issue.id())) {
            return false;
        }
        entities.refresh(issue);
        return true;
    }

    /**
     * The same for an issue that the request found in the project: false also when it has left it in the meantime. What
     * the user may do was asked for that project.
     */
    boolean reread(IssueEntity issue, UUID projectId) {
        return reread(issue) && issue.projectId().equals(projectId);
    }
}
