/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.issue;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.io.Serializable;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * The layout of the fields of one issue type in a project (ADR-32): the optional system fields hidden or required,
 * the custom fields of the type in their order ({@code null}: all of the project) and the template of the description.
 */
@Entity
@Table(schema = "odt_issue", name = "field_layout")
@IdClass(FieldLayoutEntity.Key.class)
class FieldLayoutEntity {

    record Key(UUID projectId, IssueType issueType) implements Serializable {
    }

    @Id
    private UUID projectId;

    @Id
    @Enumerated(EnumType.STRING)
    private IssueType issueType;

    @JdbcTypeCode(SqlTypes.ARRAY)
    private List<String> hidden;

    @JdbcTypeCode(SqlTypes.ARRAY)
    private List<String> required;

    @JdbcTypeCode(SqlTypes.ARRAY)
    private List<String> custom;

    private String template;

    @Version
    @Column(name = "version")
    private Long version;

    protected FieldLayoutEntity() {
    }

    FieldLayoutEntity(UUID projectId, IssueType issueType) {
        this.projectId = projectId;
        this.issueType = issueType;
        this.hidden = List.of();
        this.required = List.of();
    }

    void edit(List<String> hidden, List<String> required, List<String> custom, String template) {
        this.hidden = hidden;
        this.required = required;
        this.custom = custom;
        this.template = template;
    }

    IssueType issueType() {
        return issueType;
    }

    List<String> hidden() {
        return hidden == null ? List.of() : hidden;
    }

    List<String> required() {
        return required == null ? List.of() : required;
    }

    List<String> custom() {
        return custom;
    }

    String template() {
        return template;
    }

    /** The version as the API shows it: 0 for a layout not saved yet, then one more at each change. */
    long version() {
        return version == null ? 0 : version + 1;
    }
}
