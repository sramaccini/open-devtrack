/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

/**
 * Automation rules of the projects (ADR-33): it listens to the events of the issues and the comments after their
 * commit and acts through the public services of the other modules. No module depends on it.
 */
@ApplicationModule(displayName = "Automation")
package com.logicwarez.opendevtrack.automation;

import org.springframework.modulith.ApplicationModule;
