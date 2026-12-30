/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.issue;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface IssueRepository extends JpaRepository<IssueEntity, UUID> {

    Optional<IssueEntity> findByProjectIdAndNumber(UUID projectId, long number);

    List<IssueEntity> findByTenantIdAndTeamId(String tenantId, UUID teamId);

    /** The ids alone, to lock the rows before the issues are read (ADR-39). */
    @Query("select i.id from IssueEntity i where i.tenantId = :tenantId and i.teamId = :teamId")
    List<UUID> findIdsByTeam(String tenantId, UUID teamId);

    /** The ids alone of the issues of a project in a status, for the same. */
    @Query("select i.id from IssueEntity i where i.projectId = :projectId and i.type in :types and i.status = :status")
    List<UUID> findIds(UUID projectId, Collection<IssueType> types, String status);

    /**
     * Issues of a project, newest first: the archived ones (ADR-39) or the others; each other filter is ignored when
     * null ({@code text}: lower case, with the %).
     */
    @Query("""
            SELECT i FROM IssueEntity i
            WHERE i.projectId = :projectId
              AND (:status IS NULL OR i.status = :status)
              AND (:assignee IS NULL OR i.assignee = :assignee)
              AND (:text IS NULL OR lower(i.summary) LIKE :text)
              AND ((:archived = true AND i.archivedAt IS NOT NULL) OR (:archived = false AND i.archivedAt IS NULL))
            ORDER BY i.number DESC""")
    List<IssueEntity> search(UUID projectId, String status, String assignee, String text, boolean archived, Limit limit);

    /**
     * Issues of a project to link to, by number or by text of the summary ({@code text}: lower case, with the %);
     * archived ones take no new link (ADR-39).
     */
    @Query("""
            SELECT i FROM IssueEntity i
            WHERE i.projectId = :projectId AND i.id <> :except AND i.archivedAt IS NULL
              AND (:number IS NULL OR i.number = :number)
              AND (:text IS NULL OR lower(i.summary) LIKE :text)
            ORDER BY i.number DESC""")
    List<IssueEntity> candidates(UUID projectId, UUID except, Long number, String text, Limit limit);

    List<IssueEntity> findByIdIn(List<UUID> ids);

    /** What counting needs of an issue. */
    interface StateRow {

        UUID getId();

        String getStatus();

        boolean getArchived();
    }

    /** The state of these issues, the ids as one array: there is no limit to them. */
    @Query(value = """
            SELECT i.id AS "id", i.status AS "status", i.archived_at IS NOT NULL AS "archived"
            FROM odt_issue.issue i WHERE i.id = ANY (:ids)""", nativeQuery = true)
    List<StateRow> states(UUID[] ids);

    /** The children of an issue (ADR-28), in the order of their numbers. */
    List<IssueEntity> findByParentIdOrderByNumber(UUID parentId);

    boolean existsByParentId(UUID parentId);

    long countBySecurityLevelId(UUID securityLevelId);

    List<IssueEntity> findByProjectIdOrderByNumber(UUID projectId, Limit limit);

    /** The same without the archived ones (ADR-39), which the choices do not offer: the limit counts what is left. */
    List<IssueEntity> findByProjectIdAndArchivedAtIsNullOrderByNumber(UUID projectId, Limit limit);

    List<IssueEntity> findByProjectIdAndTypeInAndStatus(UUID projectId, Collection<IssueType> types, String status);

    long countByProjectIdAndTypeInAndStatus(UUID projectId, Collection<IssueType> types, String status);

    @Query("select i.id from IssueEntity i where i.projectId = :projectId order by i.number")
    List<UUID> findIdsByProjectId(UUID projectId);

    /**
     * The labels used in a project that start with {@code prefix} (lower case, empty for all), in order; not those that
     * only archived issues have.
     */
    @Query(value = """
            SELECT DISTINCT l FROM odt_issue.issue i, unnest(i.labels) AS l
            WHERE i.project_id = :projectId AND i.archived_at IS NULL AND starts_with(l, :prefix)
            ORDER BY l LIMIT :max""", nativeQuery = true)
    List<String> labels(UUID projectId, String prefix, int max);
}
