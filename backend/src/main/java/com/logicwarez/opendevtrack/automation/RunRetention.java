/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.automation;

import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** The runs of the rules are kept 30 days (ADR-33). */
@Component
class RunRetention {

    static final Duration KEPT = Duration.ofDays(30);
    private static final Logger LOG = LoggerFactory.getLogger(RunRetention.class);

    private final RunRepository runs;

    RunRetention(RunRepository runs) {
        this.runs = runs;
    }

    @Scheduled(cron = "${odt.automation.retention-cron:0 45 3 * * *}")
    @Transactional
    void deleteOld() {
        int deleted = runs.deleteOlderThan(Instant.now().minus(KEPT));
        if (deleted > 0) {
            LOG.info("Deleted {} rule runs older than {} days", deleted, KEPT.toDays());
        }
    }
}
