/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

/**
 * The Development panel (ADR-35): repositories of GitHub, GitLab and Gitea connected to a project by an inbound webhook,
 * and the branches, commits and pull requests that name its issues. The search reads what it keeps of each issue.
 */
@ApplicationModule(displayName = "Development")
package com.logicwarez.opendevtrack.development;

import org.springframework.modulith.ApplicationModule;
