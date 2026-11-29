/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.automation;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface RunRepository extends JpaRepository<RunEntity, UUID> {

    List<RunEntity> findByRuleIdOrderByAtDesc(UUID ruleId, Limit limit);

    List<RunEntity> findByIssueIdOrderByAtDesc(UUID issueId, Limit limit);

    @Modifying
    @Query("DELETE FROM RunEntity r WHERE r.at < :before")
    int deleteOlderThan(@Param("before") Instant before);
}
