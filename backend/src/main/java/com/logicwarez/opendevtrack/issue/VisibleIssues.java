/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.issue;

import com.logicwarez.opendevtrack.access.SecurityLevels;
import com.logicwarez.opendevtrack.shared.IssueKeys;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The issues as the other modules may ask for them (ADR-27, ADR-34): the project of a key the user of the session sees
 * ({@code /authz/check} on an issue), and how many issues have a security level, so that one in use is not deleted.
 */
@Component
class VisibleIssues implements IssueKeys, SecurityLevels.Usage {

    private final Issues issues;
    private final IssueRepository repository;

    VisibleIssues(Issues issues, IssueRepository repository) {
        this.issues = issues;
        this.repository = repository;
    }

    /** The key of the project the issue is in now, also by an old key; empty when the user may not see it. */
    @Override
    public Optional<String> projectKeyOf(String issueKey) {
        return issues.findEntity(issueKey).map(f -> f.project().key());
    }

    @Override
    public long issuesWith(UUID levelId) {
        return repository.countBySecurityLevelId(levelId);
    }
}
