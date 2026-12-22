/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.agile;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.DynamicUpdate;

/**
 * The plan of an issue (ADR-15): its place in the order of the project, its sprint (none: the backlog), its points. An
 * update writes only the columns that changed: a move that read the row before a save of the points does not write the
 * old points, and their version, over the new ones.
 */
@Entity
@DynamicUpdate
@Table(schema = "odt_agile", name = "issue_plan")
class PlanEntity {

    @Id
    private UUID issueId;

    private UUID projectId;
    private String rank;
    private UUID sprintId;
    private Integer points;

    @Column(name = "points_version")
    private long pointsVersion;

    protected PlanEntity() {
    }

    PlanEntity(UUID issueId, UUID projectId, String rank) {
        this.issueId = issueId;
        this.projectId = projectId;
        this.rank = rank;
    }

    UUID issueId() {
        return issueId;
    }

    UUID projectId() {
        return projectId;
    }

    String rank() {
        return rank;
    }

    UUID sprintId() {
        return sprintId;
    }

    Integer points() {
        return points;
    }

    /** Raised each time the points change, and by nothing else: not by the order, not by the sprint. */
    long pointsVersion() {
        return pointsVersion;
    }

    void rank(String rank) {
        this.rank = rank;
    }

    /** The plan in another project (ADR-27): its place in the order there. */
    void project(UUID projectId, String rank) {
        this.projectId = projectId;
        this.rank = rank;
    }

    void sprint(UUID sprintId) {
        this.sprintId = sprintId;
    }

    void points(Integer points) {
        if (!Objects.equals(this.points, points)) {
            pointsVersion++;
        }
        this.points = points;
    }
}
