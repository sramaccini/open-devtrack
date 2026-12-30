/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.issue;

import com.logicwarez.opendevtrack.shared.PersonalData;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The user in the issues (ADR-24, O13): reporter, assignee, reviewer, who archived (ADR-39) and the custom fields of type
 * user become the pseudonym, with a new version so that a form opened before is refused; the links they made keep the
 * pseudonym; their watches and votes are deleted.
 *
 * <p>The first of the modules: a removal takes the rows of the issues before those of the comments, the work logs and
 * the files, as every write on these does (ADR-39), so that the two never end each waiting for the other.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class IssuePersonalData implements PersonalData {

    private final JdbcTemplate jdbc;

    private final ArchivedIssues archived;

    IssuePersonalData(JdbcTemplate jdbc, ArchivedIssues archived) {
        this.jdbc = jdbc;
        this.archived = archived;
    }

    @Override
    public Map<String, List<Map<String, Object>>> export(Subject s) {
        Map<String, List<Map<String, Object>>> parts = new LinkedHashMap<>();
        parts.put("issues", jdbc.queryForList("""
                SELECT id, project_id, number, type, summary, status, priority, reporter, assignee, reviewer, created_at,
                       updated_at, archived_at, archived_by
                FROM odt_issue.issue
                WHERE tenant_id = ? AND (reporter = ? OR assignee = ? OR reviewer = ? OR archived_by = ?)
                ORDER BY project_id, number""", s.tenantId(), s.username(), s.username(), s.username(), s.username()));
        parts.put("watches", jdbc.queryForList("""
                SELECT w.issue_id, w.created_at
                FROM odt_issue.watcher w JOIN odt_issue.issue i ON i.id = w.issue_id
                WHERE i.tenant_id = ? AND w.username = ?
                ORDER BY w.created_at""", s.tenantId(), s.username()));
        parts.put("votes", jdbc.queryForList("""
                SELECT v.issue_id, v.created_at
                FROM odt_issue.vote v JOIN odt_issue.issue i ON i.id = v.issue_id
                WHERE i.tenant_id = ? AND v.username = ?
                ORDER BY v.created_at""", s.tenantId(), s.username()));
        parts.put("links", jdbc.queryForList("""
                SELECT l.from_id, l.to_id, l.link_type, l.created_at
                FROM odt_issue.issue_link l JOIN odt_issue.issue i ON i.id = l.from_id
                WHERE i.tenant_id = ? AND l.created_by = ?
                ORDER BY l.created_at""", s.tenantId(), s.username()));
        return parts;
    }

    @Override
    public void forget(Subject s, String pseudonym) {
        // The rows of every issue the updates below write, in one call and before the first (ADR-39)
        archived.among(ArchivedIssues.Lock.CHANGE, jdbc.queryForList("""
                SELECT i.id FROM odt_issue.issue i
                WHERE i.tenant_id = ? AND (? IN (i.reporter, i.assignee, i.reviewer, i.archived_by) OR EXISTS (
                    SELECT 1 FROM odt_issue.field_definition f
                    WHERE f.project_id = i.project_id AND f.type = 'USER' AND i.custom ->> f.key = ?))""",
                UUID.class, s.tenantId(), s.username(), s.username()));
        for (String column : List.of("reporter", "assignee", "reviewer", "archived_by")) {
            jdbc.update("UPDATE odt_issue.issue SET " + column + " = ?, version = version + 1 WHERE tenant_id = ? AND "
                    + column + " = ?", pseudonym, s.tenantId(), s.username());
        }
        // One field of type user per issue at each pass: an issue with the user in two fields takes two passes
        int changed;
        do {
            changed = jdbc.update("""
                    UPDATE odt_issue.issue i
                    SET custom = jsonb_set(i.custom, ARRAY[f.key], to_jsonb(?::text)), version = i.version + 1
                    FROM odt_issue.field_definition f
                    WHERE f.project_id = i.project_id AND f.type = 'USER' AND i.tenant_id = ?
                      AND i.custom ->> f.key = ?""", pseudonym, s.tenantId(), s.username());
        } while (changed > 0);
        jdbc.update("""
                UPDATE odt_issue.issue_link l SET created_by = ?
                FROM odt_issue.issue i
                WHERE i.id = l.from_id AND i.tenant_id = ? AND l.created_by = ?""", pseudonym, s.tenantId(), s.username());
        jdbc.update("""
                DELETE FROM odt_issue.watcher w USING odt_issue.issue i
                WHERE i.id = w.issue_id AND i.tenant_id = ? AND w.username = ?""", s.tenantId(), s.username());
        jdbc.update("""
                DELETE FROM odt_issue.vote v USING odt_issue.issue i
                WHERE i.id = v.issue_id AND i.tenant_id = ? AND v.username = ?""", s.tenantId(), s.username());
    }
}
