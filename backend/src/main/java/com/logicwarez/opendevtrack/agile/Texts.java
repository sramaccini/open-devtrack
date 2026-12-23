/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.agile;

import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.stereotype.Component;

/**
 * The header that the backlog gives to the kanban of Quadrava, shown as it is: English, or Italian when the request asks
 * for it ({@code agile/texts*.properties}). Those of the statuses are of the module workflow (ADR-38).
 */
@Component
class Texts {

    private final ResourceBundleMessageSource texts = new ResourceBundleMessageSource();

    Texts() {
        texts.setBasename("agile/texts");
        texts.setDefaultEncoding("UTF-8");
        texts.setFallbackToSystemLocale(false);
    }

    String backlog() {
        return texts.getMessage("backlog", null, LocaleContextHolder.getLocale());
    }
}
