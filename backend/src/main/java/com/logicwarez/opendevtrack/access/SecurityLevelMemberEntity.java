/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.access;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.UUID;

/**
 * A member of a security level (ADR-34): a project role (and those above it), a group (by its identifier), a user, or
 * the reporter or the assignee of each issue ({@code value} empty).
 */
@Entity
@Table(schema = "odt_access", name = "security_level_member")
@IdClass(SecurityLevelMemberEntity.Key.class)
class SecurityLevelMemberEntity {

    enum Kind { ROLE, GROUP, USER, REPORTER, ASSIGNEE }

    record Key(UUID levelId, Kind kind, String value) implements Serializable {
    }

    @Id
    private UUID levelId;

    @Id
    @Enumerated(EnumType.STRING)
    private Kind kind;

    @Id
    private String value;

    protected SecurityLevelMemberEntity() {
    }

    SecurityLevelMemberEntity(UUID levelId, Kind kind, String value) {
        this.levelId = levelId;
        this.kind = kind;
        this.value = value;
    }

    UUID levelId() {
        return levelId;
    }

    Kind kind() {
        return kind;
    }

    String value() {
        return value;
    }
}
