/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.automation;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

/** A rule of a project (ADR-33): its trigger, the fields it waits for, its condition and its actions. */
@Entity
@Table(schema = "odt_automation", name = "rule")
class RuleEntity {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    private String tenantId;
    private UUID projectId;
    private String name;
    private boolean enabled;
    private String trigger;

    @JdbcTypeCode(SqlTypes.ARRAY)
    private List<String> fields;

    private String conditionCel;

    @JdbcTypeCode(SqlTypes.JSON)
    private List<Map<String, Object>> actions;

    private String createdBy;
    private Instant updatedAt;

    @Version
    private long version;

    protected RuleEntity() {
    }

    RuleEntity(String tenantId, UUID projectId, String createdBy, Instant now) {
        this.tenantId = tenantId;
        this.projectId = projectId;
        this.createdBy = createdBy;
        this.updatedAt = now;
    }

    void edit(String name, boolean enabled, String trigger, List<String> fields, String conditionCel,
              List<Map<String, Object>> actions, Instant now) {
        this.name = name;
        this.enabled = enabled;
        this.trigger = trigger;
        this.fields = new ArrayList<>(fields);
        this.conditionCel = conditionCel;
        this.actions = new ArrayList<>(actions);
        this.updatedAt = now;
    }

    UUID id() {
        return id;
    }

    String tenantId() {
        return tenantId;
    }

    UUID projectId() {
        return projectId;
    }

    String name() {
        return name;
    }

    boolean enabled() {
        return enabled;
    }

    String trigger() {
        return trigger;
    }

    List<String> fields() {
        return fields;
    }

    String conditionCel() {
        return conditionCel;
    }

    List<Map<String, Object>> actions() {
        return actions;
    }

    String createdBy() {
        return createdBy;
    }

    Instant updatedAt() {
        return updatedAt;
    }

    long version() {
        return version;
    }
}
