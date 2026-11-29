/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.development;

import com.logicwarez.opendevtrack.shared.PersonalData;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The repositories a user connected (ADR-35), without their secrets. The authors of the commits are the names the hosts
 * send, not users of OpenDevTrack: they go with the connection.
 */
@Component
class DevelopmentPersonalData implements PersonalData {

    private final JdbcTemplate jdbc;

    DevelopmentPersonalData(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Map<String, List<Map<String, Object>>> export(Subject s) {
        return Map.of("repositoryConnections", jdbc.queryForList("""
                SELECT id, project_id, provider, repository_url, created_at FROM odt_development.connection
                WHERE tenant_id = ? AND created_by = ? ORDER BY created_at""", s.tenantId(), s.username()));
    }

    @Override
    public void forget(Subject s, String pseudonym) {
        jdbc.update("UPDATE odt_development.connection SET created_by = ? WHERE tenant_id = ? AND created_by = ?",
                pseudonym, s.tenantId(), s.username());
    }
}
