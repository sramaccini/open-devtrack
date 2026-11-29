/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.automation;

import com.logicwarez.opendevtrack.shared.PersonalData;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** The rules a user made and the runs their changes started (ADR-33). */
@Component
class AutomationPersonalData implements PersonalData {

    private final JdbcTemplate jdbc;

    AutomationPersonalData(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Map<String, List<Map<String, Object>>> export(Subject s) {
        return Map.of(
                "automationRules", jdbc.queryForList("""
                        SELECT id, project_id, name, updated_at FROM odt_automation.rule
                        WHERE tenant_id = ? AND created_by = ? ORDER BY updated_at""", s.tenantId(), s.username()),
                "automationRuns", jdbc.queryForList("""
                        SELECT r.rule_id, r.issue_id, r.at, r.outcome FROM odt_automation.run r
                        JOIN odt_automation.rule u ON u.id = r.rule_id
                        WHERE u.tenant_id = ? AND r.actor = ? ORDER BY r.at""", s.tenantId(), s.username()));
    }

    @Override
    public void forget(Subject s, String pseudonym) {
        jdbc.update("UPDATE odt_automation.rule SET created_by = ? WHERE tenant_id = ? AND created_by = ?",
                pseudonym, s.tenantId(), s.username());
        jdbc.update("""
                UPDATE odt_automation.run r SET actor = ? FROM odt_automation.rule u
                WHERE u.id = r.rule_id AND u.tenant_id = ? AND r.actor = ?""", pseudonym, s.tenantId(), s.username());
    }
}
