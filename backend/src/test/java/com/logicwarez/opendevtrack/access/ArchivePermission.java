/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.access;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * {@code odt.issue.archive} (ADR-39) for the role admin of the default schemes, in the tests only: no role and no
 * scheme of the application can hold it yet. To be taken back after the test, since the schemes stay in the database.
 */
public final class ArchivePermission {

    private static final String PERMISSION = "odt.issue.archive";

    private ArchivePermission() {
    }

    public static void give(PermissionSchemes schemes, JdbcTemplate jdbc, String... tenants) {
        for (String tenant : tenants) {
            jdbc.update("UPDATE odt_access.permission_scheme SET admin = array_append(admin, ?) "
                    + "WHERE id = ? AND NOT ? = ANY(admin)", PERMISSION, schemes.defaultOf(tenant).id(), PERMISSION);
        }
        schemes.changed();
    }

    public static void take(PermissionSchemes schemes, JdbcTemplate jdbc) {
        jdbc.update("UPDATE odt_access.permission_scheme SET admin = array_remove(admin, ?)", PERMISSION);
        schemes.changed();
    }
}
