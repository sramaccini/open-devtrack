/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.audit;

import com.logicwarez.opendevtrack.issue.IssueEvents.FieldChange;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueArchived;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueChanged;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueCreated;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueMoved;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueRestored;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * Writes the changelog of the issues from the events of the module issue, after their commit and in a transaction of
 * its own; an event whose listener fails stays in the Event Publication Registry and is republished.
 */
@Component
class Changelog {

    /** The field of the row that marks the creation of an issue, before the values it was created with. */
    static final String CREATED = "created";
    /**
     * The field of the row of an archive and of a restore (ADR-39): from {@code active} to {@code archived}, then from
     * {@code archived} to {@code restored}; the new value has the key of the parent an issue followed, after a space.
     */
    static final String ARCHIVED = "archived";

    private final IssueChangeRepository changes;

    Changelog(IssueChangeRepository changes) {
        this.changes = changes;
    }

    @ApplicationModuleListener
    void on(IssueCreated event) {
        changes.save(new IssueChangeEntity(event.issueId(), event.by(), event.at(), CREATED, null, event.key()));
        save(event.issueId(), event.by(), event.at(), event.fields());
    }

    @ApplicationModuleListener
    void on(IssueChanged event) {
        save(event.issueId(), event.by(), event.at(), event.changes());
    }

    /** The move to another project (ADR-27): the project, the key and every value it changed or lost. */
    @ApplicationModuleListener
    void on(IssueMoved event) {
        save(event.issueId(), event.by(), event.at(), event.changes());
    }

    @ApplicationModuleListener
    void on(IssueArchived event) {
        mark(event.issueId(), event.by(), event.at(), "active", "archived", event.with());
    }

    @ApplicationModuleListener
    void on(IssueRestored event) {
        mark(event.issueId(), event.by(), event.at(), "archived", "restored", event.with());
    }

    private void mark(UUID issueId, String by, Instant at, String from, String to, String with) {
        save(issueId, by, at, List.of(new FieldChange(ARCHIVED, from, with == null ? to : to + " " + with)));
    }

    private void save(UUID issueId, String by, Instant at, List<FieldChange> fields) {
        changes.saveAll(fields.stream().map(f -> new IssueChangeEntity(issueId, by, at, f.field(), f.from(), f.to())).toList());
    }
}
