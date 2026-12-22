/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.workflow;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.support.ResourceBundleMessageSource;

/**
 * What to show for the statuses of some projects and for transitions, in one language (ADR-38): the name that the
 * project gave, else the text of the built-in ones ({@code workflow/texts*.properties}), else the code. From
 * {@link Workflows#labels}, with the names already read: a list asks for it once, not at each row.
 */
public final class Labels {

    /** The languages of the texts, those of the screens. */
    static final List<Locale> LANGUAGES = List.of(Locale.ENGLISH, Locale.ITALIAN);

    private static final ResourceBundleMessageSource TEXTS = texts();

    private final Map<UUID, Map<String, String>> names;
    private final Locale locale;

    /** The names of the statuses by project and code. */
    Labels(Map<UUID, Map<String, String>> names, Locale locale) {
        this.names = names;
        this.locale = locale;
    }

    /** The text to show for a status of the project. */
    public String status(UUID projectId, String code) {
        return status(code, statusName(projectId, code));
    }

    /** The name that the project gave to the status, or null. */
    public String statusName(UUID projectId, String code) {
        return names.getOrDefault(projectId, Map.of()).get(code);
    }

    /** The text to show for a transition, with its name or null. */
    public String transition(String code, String name) {
        return name != null ? name : text("transition." + code, code);
    }

    /** The text to show for a status that had this name, or none when null. */
    String status(String code, String name) {
        return name != null ? name : text("status." + code, code);
    }

    /** The same names in another language. */
    Labels in(Locale other) {
        return new Labels(names, other);
    }

    private String text(String key, String code) {
        return TEXTS.getMessage(key, null, code, locale);
    }

    private static ResourceBundleMessageSource texts() {
        ResourceBundleMessageSource texts = new ResourceBundleMessageSource();
        texts.setBasename("workflow/texts");
        texts.setDefaultEncoding("UTF-8");
        texts.setFallbackToSystemLocale(false);
        return texts;
    }
}
