/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.automation;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface RuleRepository extends JpaRepository<RuleEntity, UUID> {

    List<RuleEntity> findByProjectIdOrderByName(UUID projectId);

    List<RuleEntity> findByProjectIdAndTriggerAndEnabledTrueOrderByName(UUID projectId, String trigger);

    long countByProjectId(UUID projectId);

    boolean existsByProjectIdAndNameIgnoreCase(UUID projectId, String name);
}
