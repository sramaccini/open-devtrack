/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.workflow;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface WorkflowRepository extends JpaRepository<WorkflowEntity, UUID> {

    /** The workflows of the project, the default first, then in the order they were added. */
    List<WorkflowEntity> findByProjectIdOrderByIsDefaultDescIdAsc(UUID projectId);

    Optional<WorkflowEntity> findByProjectIdAndIsDefaultTrue(UUID projectId);

    Optional<WorkflowEntity> findByIdAndProjectId(UUID id, UUID projectId);

    /**
     * One change at a time to the workflows of a project, until the end of the transaction. Taken before the workflow
     * and the names are read: two admins may edit two different workflows, with no row in common, and the rules look at
     * all of them (one category and one name per code).
     */
    @Query(value = "SELECT CAST(pg_advisory_xact_lock(hashtextextended('workflow:' || CAST(:projectId AS text), 0)) AS text)",
            nativeQuery = true)
    String lock(UUID projectId);

    /** The same lock, shared: those who hold it wait for a change of the workflows and not for each other. */
    @Query(value = "SELECT CAST(pg_advisory_xact_lock_shared(hashtextextended('workflow:' || CAST(:projectId AS text), 0)) AS text)",
            nativeQuery = true)
    String lockShared(UUID projectId);
}
