/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.access;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.UUID;
import org.hibernate.annotations.UuidGenerator;

/** A security level of a project (ADR-34): its members alone see the issues that have it. */
@Entity
@Table(schema = "odt_access", name = "security_level")
class SecurityLevelEntity {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    private UUID projectId;
    private String name;
    private String description;
    private int position;

    @Version
    private long version;

    protected SecurityLevelEntity() {
    }

    SecurityLevelEntity(UUID projectId, int position) {
        this.projectId = projectId;
        this.position = position;
    }

    void edit(String name, String description) {
        this.name = name;
        this.description = description;
    }

    UUID id() {
        return id;
    }

    UUID projectId() {
        return projectId;
    }

    String name() {
        return name;
    }

    String description() {
        return description;
    }

    int position() {
        return position;
    }

    long version() {
        return version;
    }
}
