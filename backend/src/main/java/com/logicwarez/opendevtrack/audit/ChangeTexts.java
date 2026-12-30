/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.audit;

import com.logicwarez.opendevtrack.issue.Issues;
import com.logicwarez.opendevtrack.platform.CurrentUser;
import com.logicwarez.opendevtrack.workflow.Labels;
import com.logicwarez.opendevtrack.workflow.Workflows;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.stereotype.Component;

/**
 * What to show for the values of a change that are codes, in the language of the request: a status by its name in the
 * project the issue is in now (ADR-38), a link by what its relation reads («relates to WEB-2»), and an archive or a
 * restore (ADR-39) by its words («archived with WEB-1»).
 */
@Component
class ChangeTexts {

    private static final String LINKS = "links";

    private final Workflows workflows;
    private final Issues issues;
    private final CurrentUser user;
    private final ResourceBundleMessageSource texts = new ResourceBundleMessageSource();

    ChangeTexts(Workflows workflows, Issues issues, CurrentUser user) {
        this.workflows = workflows;
        this.issues = issues;
        this.user = user;
        texts.setBasename("audit/texts");
        texts.setDefaultEncoding("UTF-8");
        texts.setFallbackToSystemLocale(false);
    }

    /** The texts for the changes of the issues of a project; the names are read once. */
    Texts of(UUID projectId) {
        return new Texts(projectId, workflows.labels(List.of(projectId), LocaleContextHolder.getLocale()));
    }

    final class Texts {

        private final UUID projectId;
        private final Labels labels;
        /** Read at the first link, then kept for the others. */
        private Map<String, String> relations;

        private Texts(UUID projectId, Labels labels) {
            this.projectId = projectId;
            this.labels = labels;
        }

        String status(String code) {
            return labels.status(projectId, code);
        }

        String from(IssueChangeEntity change) {
            return text(change.field(), change.from());
        }

        String to(IssueChangeEntity change) {
            return text(change.field(), change.to());
        }

        /** The text, or null for a field that shows its value, and for a relation that is gone. */
        private String text(String field, String value) {
            if (value == null) {
                return null;
            }
            return switch (field) {
                case "status" -> status(value);
                case LINKS -> link(value);
                case Changelog.ARCHIVED -> mark(value);
                default -> null;
            };
        }

        /** A state of the archive and, for a subtask that followed its parent, the key of the parent. */
        private String mark(String value) {
            int space = value.indexOf(' ');
            String code = "change.archived." + (space < 0 ? value : value.substring(0, space) + ".with");
            Object[] key = space < 0 ? null : new Object[] {value.substring(space + 1)};
            return texts.getMessage(code, key, null, LocaleContextHolder.getLocale());
        }

        /** A relation and the key of the other issue. */
        private String link(String value) {
            int space = value.indexOf(' ');
            if (space < 0) {
                return null;
            }
            if (relations == null) {
                relations = issues.linkLabels(user.tenantId());
            }
            String relation = relations.get(value.substring(0, space));
            return relation == null ? null : relation + value.substring(space);
        }
    }
}
