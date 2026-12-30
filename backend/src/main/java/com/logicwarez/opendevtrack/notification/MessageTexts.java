/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.notification;

import com.logicwarez.opendevtrack.workflow.Labels;
import java.util.Locale;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.stereotype.Component;

/**
 * The title and text of a message in the language of the reader (ADR-13): English, or Italian when the request asks
 * for it ({@code notification/messages*.properties}). A message keeps the codes of its statuses: their texts are those
 * of its project when it is read (ADR-38).
 */
@Component
class MessageTexts {

    private final ResourceBundleMessageSource texts = new ResourceBundleMessageSource();

    MessageTexts() {
        texts.setBasename("notification/messages");
        texts.setDefaultEncoding("UTF-8");
        texts.setFallbackToSystemLocale(false);
    }

    record Text(String title, String text) {
    }

    /** The message in the language; {@code labels} has the names of its project, in the same language. */
    Text of(MessageEntity m, Labels labels, Locale locale) {
        if (m.kind() == MessageKind.WEBHOOK_OFF) {
            Object[] args = {m.params().get("name"), m.params().get("project")};
            return new Text(texts.getMessage("message.webhook_off.title", args, locale),
                    texts.getMessage("message.webhook_off.text", args, locale));
        }
        String to = status(m, "to", labels);
        // One kind tells both an archive and a restore (ADR-39): the title says which.
        String kind = m.kind() == MessageKind.ARCHIVED && m.params().containsKey("restored") ? "restored" : m.kind().value();
        String title = texts.getMessage("message." + kind + ".title", new Object[] {m.actor(), m.issueKey(), to}, locale);
        String text = switch (m.kind()) {
            case MENTIONED, COMMENTED -> m.params().get("excerpt");
            case SHARED -> m.params().get("message");
            case TRANSITIONED -> texts.getMessage("message.transitioned.text",
                    new Object[] {status(m, "from", labels), to}, locale);
            case MOVED -> texts.getMessage("message.moved.text", new Object[] {m.params().get("from")}, locale);
            case ASSIGNED, REVIEW_REQUESTED, ARCHIVED, WEBHOOK_OFF -> null;
        };
        return new Text(title, text);
    }

    /**
     * A text of the mails ({@code mail.*}): {0} the issue key, {1} its summary, {2} a link, {3} a number. Without
     * arguments the text is taken as written (no MessageFormat, so an apostrophe stays).
     */
    String mail(String key, Locale locale, Object... args) {
        return texts.getMessage("mail." + key, args.length == 0 ? null : args, locale);
    }

    /** A label of the notification settings ({@code preference.*}). */
    String preference(String key, Locale locale, Object... args) {
        return texts.getMessage("preference." + key, args.length == 0 ? null : args, locale);
    }

    /** What to show for the status in the parameter, empty without one. */
    private static String status(MessageEntity m, String param, Labels labels) {
        String code = m.params().get(param);
        return code == null ? "" : labels.status(m.projectId(), code);
    }
}
