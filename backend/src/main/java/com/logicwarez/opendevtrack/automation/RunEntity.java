/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.automation;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.UuidGenerator;

/** A run of a rule on an issue (ADR-33), kept 30 days. */
@Entity
@Table(schema = "odt_automation", name = "run")
class RunEntity {

    static final String SUCCESS = "success";
    static final String NO_MATCH = "no-match";
    static final String FAILED = "failed";
    static final String SKIPPED = "skipped";

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    private UUID ruleId;
    private UUID issueId;
    private String actor;
    private Instant at;
    private String outcome;
    private String message;

    protected RunEntity() {
    }

    RunEntity(UUID ruleId, UUID issueId, String actor, Instant at, String outcome, String message) {
        this.ruleId = ruleId;
        this.issueId = issueId;
        this.actor = actor;
        this.at = at;
        this.outcome = outcome;
        this.message = message == null || message.length() <= 1000 ? message : message.substring(0, 1000);
    }

    UUID id() {
        return id;
    }

    UUID ruleId() {
        return ruleId;
    }

    UUID issueId() {
        return issueId;
    }

    String actor() {
        return actor;
    }

    Instant at() {
        return at;
    }

    String outcome() {
        return outcome;
    }

    String message() {
        return message;
    }
}
