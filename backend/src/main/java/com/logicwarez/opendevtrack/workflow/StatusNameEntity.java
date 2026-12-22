/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.workflow;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.UUID;

/** The name that a project gives to a status code (ADR-38), in all its workflows; it stays when the status is removed. */
@Entity
@Table(schema = "odt_workflow", name = "status_name")
@IdClass(StatusNameEntity.Key.class)
class StatusNameEntity {

    record Key(UUID projectId, String code) implements Serializable {
    }

    @Id
    private UUID projectId;

    @Id
    private String code;

    private String name;

    protected StatusNameEntity() {
    }

    StatusNameEntity(UUID projectId, String code, String name) {
        this.projectId = projectId;
        this.code = code;
        this.name = name;
    }

    UUID projectId() {
        return projectId;
    }

    String code() {
        return code;
    }

    String name() {
        return name;
    }
}
