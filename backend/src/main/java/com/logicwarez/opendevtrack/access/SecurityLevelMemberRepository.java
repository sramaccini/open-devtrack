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

    @Modifying
    @Query("delete from SecurityLevelMemberEntity m where m.levelId = :levelId")
    void deleteByLevel(UUID levelId);
}
