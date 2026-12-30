/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.access;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface SecurityLevelMemberRepository
        extends JpaRepository<SecurityLevelMemberEntity, SecurityLevelMemberEntity.Key> {

    List<SecurityLevelMemberEntity> findByLevelIdIn(Collection<UUID> levelIds);

    /** A member of a level, with the project of the level. */
    record InProject(UUID projectId, UUID levelId, SecurityLevelMemberEntity.Kind kind, String value) {
    }

    @Query("""
            select new com.logicwarez.opendevtrack.access.SecurityLevelMemberRepository$InProject(
                l.projectId, m.levelId, m.kind, m.value)
            from SecurityLevelMemberEntity m join SecurityLevelEntity l on l.id = m.levelId
            where l.projectId in :projectIds""")
    List<InProject> findByProjectIdIn(Collection<UUID> projectIds);

    @Modifying
    @Query("delete from SecurityLevelMemberEntity m where m.levelId = :levelId")
    void deleteByLevel(UUID levelId);
}
