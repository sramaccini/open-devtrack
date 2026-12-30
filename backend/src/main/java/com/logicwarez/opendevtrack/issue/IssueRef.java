/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.issue;

import java.util.Set;
import java.util.UUID;

/** What the other modules know of an issue: its identifier, project and key, and whether it is archived. */
public record IssueRef(UUID id, UUID projectId, String key, boolean archived) {

    /**
     * What the user may do on what is beside the issue, for the {@code _perm} of its rows: the permissions they have in
     * the project, or only to read when the issue is archived (ADR-39).
     */
    public Set<String> allowed(Set<String> permissions) {
        return archived ? Set.of("odt.issue.browse") : permissions;
    }
}
