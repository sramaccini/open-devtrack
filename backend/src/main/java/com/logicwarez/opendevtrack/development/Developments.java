/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.development;

import com.logicwarez.opendevtrack.development.HostEvents.Branch;
import com.logicwarez.opendevtrack.development.HostEvents.Commit;
import com.logicwarez.opendevtrack.development.HostEvents.Parsed;
import com.logicwarez.opendevtrack.development.HostEvents.PullRequest;
import com.logicwarez.opendevtrack.issue.IssueRef;
import com.logicwarez.opendevtrack.issue.Issues;
import com.logicwarez.opendevtrack.project.ProjectRef;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The branches, commits and pull requests of the issues (ADR-35), from the webhooks of the connected repositories, and
 * what the search knows of them. A name that names a key of the project of the connection (or an old key of one of
 * its issues, ADR-27) belongs to that issue; a key of another project is ignored.
 */
@Component
public class Developments {

    // Not inside a longer word before it, nor a longer number after it: ODT-1_fix and feature/ODT-1 name ODT-1
    static final Pattern KEY = Pattern.compile("(?<![A-Za-z0-9])([A-Z][A-Z0-9]{1,9}-[1-9][0-9]{0,17})(?![0-9])");
    static final int MAX_COMMITS = 100;
    static final int MAX_KEYS = 20;

    /** The issue gained or changed branches, commits or pull requests. */
    public record DevelopmentChanged(UUID issueId) {
    }

    private final JdbcClient jdbc;
    private final Issues issues;
    private final ApplicationEventPublisher events;

    Developments(JdbcClient jdbc, Issues issues, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.issues = issues;
        this.events = events;
    }

    /**
     * What the search keeps of the issue: {@code branch}, {@code commit}, {@code pr-open} (or draft) and
     * {@code pr-merged}, for ODQL {@code development} and the column of the search.
     */
    @Transactional(readOnly = true)
    public List<String> states(UUID issueId) {
        List<String> states = new ArrayList<>();
        if (count("SELECT count(*) FROM odt_development.branch WHERE issue_id = ? AND NOT deleted", issueId) > 0) {
            states.add("branch");
        }
        if (count("SELECT count(*) FROM odt_development.commit WHERE issue_id = ?", issueId) > 0) {
            states.add("commit");
        }
        if (count("SELECT count(*) FROM odt_development.pull_request WHERE issue_id = ? AND state IN ('open', 'draft')",
                issueId) > 0) {
            states.add("pr-open");
        }
        if (count("SELECT count(*) FROM odt_development.pull_request WHERE issue_id = ? AND state = 'merged'",
                issueId) > 0) {
            states.add("pr-merged");
        }
        return states;
    }

    private long count(String sql, UUID issueId) {
        return jdbc.sql(sql).param(issueId).query(Long.class).single();
    }

    /** The keys named in a text, at most {@link #MAX_KEYS}. */
    static Set<String> keys(String... texts) {
        Set<String> keys = new LinkedHashSet<>();
        for (String text : texts) {
            if (text == null) {
                continue;
            }
            Matcher m = KEY.matcher(text);
            while (m.find() && keys.size() < MAX_KEYS) {
                keys.add(m.group(1));
            }
        }
        return keys;
    }

    /** A branch name as it is matched: in upper case, since branches are often written so ({@code odt-1-fix}). */
    static String branch(String name) {
        return name == null ? null : name.toUpperCase(Locale.ROOT);
    }

    /** Keeps what an event brings for the issues of the project it names; the issues that changed. */
    @Transactional
    Set<UUID> record(UUID connectionId, ProjectRef project, Parsed parsed) {
        Set<UUID> changed = new LinkedHashSet<>();
        Instant now = Instant.now();
        for (Branch b : parsed.branches()) {
            for (UUID issue : issuesNamed(project, branch(b.name()))) {
                jdbc.sql("""
                        INSERT INTO odt_development.branch (issue_id, connection_id, name, url, deleted, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        ON CONFLICT (issue_id, connection_id, name)
                        DO UPDATE SET url = coalesce(EXCLUDED.url, branch.url), deleted = EXCLUDED.deleted,
                                      updated_at = EXCLUDED.updated_at""")
                        .params(issue, connectionId, b.name(), b.url(), b.deleted(), Timestamp.from(now)).update();
                changed.add(issue);
            }
        }
        for (Commit c : parsed.commits()) {
            for (UUID issue : issuesNamed(project, c.body(), branch(c.branch()))) {
                jdbc.sql("""
                        INSERT INTO odt_development.commit (issue_id, connection_id, sha, message, author, url, at)
                        VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING""")
                        .params(issue, connectionId, c.sha(), c.message(), c.author(), c.url(), Timestamp.from(c.at()))
                        .update();
                changed.add(issue);
            }
        }
        // Deliveries are not ordered: an event older than the stored state of a pull request does not change it
        for (PullRequest p : parsed.pullRequests()) {
            List<UUID> named = issuesNamed(project, p.title(), branch(p.sourceBranch()));
            // A pull request that no longer names an issue (its title changed) leaves it
            for (UUID issue : jdbc.sql("""
                    DELETE FROM odt_development.pull_request
                    WHERE connection_id = ? AND number = ? AND updated_at <= ? AND NOT (issue_id = ANY (?))
                    RETURNING issue_id""")
                    .params(connectionId, p.number(), Timestamp.from(p.updatedAt()), named.toArray(UUID[]::new))
                    .query(UUID.class).list()) {
                changed.add(issue);
            }
            for (UUID issue : named) {
                jdbc.sql("""
                        INSERT INTO odt_development.pull_request (issue_id, connection_id, number, title, state, url,
                                                                  updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT (issue_id, connection_id, number)
                        DO UPDATE SET title = EXCLUDED.title, state = EXCLUDED.state,
                                      url = coalesce(EXCLUDED.url, pull_request.url), updated_at = EXCLUDED.updated_at
                        WHERE pull_request.updated_at <= EXCLUDED.updated_at""")
                        .params(issue, connectionId, p.number(), p.title() == null ? "" : p.title(), p.state(), p.url(),
                                Timestamp.from(p.updatedAt())).update();
                changed.add(issue);
            }
        }
        for (UUID issue : changed) {
            // The newest 100 commits of the issue (question C)
            jdbc.sql("""
                    DELETE FROM odt_development.commit WHERE issue_id = ? AND sha NOT IN (
                        SELECT sha FROM odt_development.commit WHERE issue_id = ? ORDER BY at DESC LIMIT ?)""")
                    .params(issue, issue, MAX_COMMITS).update();
            events.publishEvent(new DevelopmentChanged(issue));
        }
        return changed;
    }

    private List<UUID> issuesNamed(ProjectRef project, String... texts) {
        List<UUID> found = new ArrayList<>();
        for (String key : keys(texts)) {
            Optional<IssueRef> issue = issues.inProject(project, key);
            issue.map(IssueRef::id).filter(id -> !found.contains(id)).ifPresent(found::add);
        }
        return found;
    }

    /** The issues that have something of a connection, before it goes. */
    @Transactional(readOnly = true)
    List<UUID> issuesOf(UUID connectionId) {
        return jdbc.sql("""
                SELECT issue_id FROM odt_development.branch WHERE connection_id = ?
                UNION SELECT issue_id FROM odt_development.commit WHERE connection_id = ?
                UNION SELECT issue_id FROM odt_development.pull_request WHERE connection_id = ?""")
                .params(connectionId, connectionId, connectionId).query(UUID.class).list();
    }

    /** After a connection went with its data (question C): the search of its issues follows. */
    void forgotten(List<UUID> issueIds) {
        issueIds.forEach(i -> events.publishEvent(new DevelopmentChanged(i)));
    }
}
