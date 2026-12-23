/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.workflow;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface StatusRepository extends JpaRepository<StatusEntity, UUID> {

    /** A status of a workflow of the project. */
    record InProject(UUID projectId, String code, String category) {
    }

    List<StatusEntity> findByWorkflowIdOrderByPosition(UUID workflowId);

    /** The statuses of every workflow of these projects, those of the default one first, then in the order they were added. */
    @Query("""
            SELECT new com.logicwarez.opendevtrack.workflow.StatusRepository$InProject(w.projectId, s.code, s.category)
            FROM StatusEntity s JOIN WorkflowEntity w ON w.id = s.workflowId
            WHERE w.projectId IN :projectIds
            ORDER BY w.projectId, w.isDefault DESC, w.id, s.position""")
    List<InProject> findByProjectIdIn(Collection<UUID> projectIds);
}
