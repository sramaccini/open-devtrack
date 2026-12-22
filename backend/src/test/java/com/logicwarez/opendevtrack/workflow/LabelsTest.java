/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** What a status or a transition shows (ADR-38), and its built-in texts, the same as those of the screens. */
class LabelsTest {

    private static final Path CATALOGUES = Path.of("..", "ui", "i18n");

    private final UUID web = UUID.randomUUID();
    private final UUID mob = UUID.randomUUID();
    private final Labels english = new Labels(Map.of(web, Map.of("in_progress", "Doing", "in_review", "In review")), Locale.UK);
    private final Labels italian = english.in(Locale.ITALY);

    @Test
    void theNameThenTheBuiltInTextThenTheCode() {
        assertThat(english.status(web, "in_progress")).isEqualTo("Doing");
        assertThat(italian.status(web, "in_progress")).isEqualTo("Doing");
        assertThat(english.status(web, "in_review")).isEqualTo("In review");
        assertThat(english.status(web, "todo")).isEqualTo("To do");
        assertThat(italian.status(web, "todo")).isEqualTo("Da fare");
        assertThat(italian.status(web, "qa")).isEqualTo("qa");
        assertThat(english.statusName(web, "in_progress")).isEqualTo("Doing");
        assertThat(english.statusName(web, "todo")).isNull();

        // Another project has not those names; a language without texts reads English.
        assertThat(italian.status(mob, "in_progress")).isEqualTo("In corso");
        assertThat(english.status(mob, "in_review")).isEqualTo("in_review");
        assertThat(english.in(Locale.FRANCE).status(web, "done")).isEqualTo("Done");

        assertThat(italian.transition("start", "Take it")).isEqualTo("Take it");
        assertThat(italian.transition("start", null)).isEqualTo("Inizia");
        assertThat(italian.transition("review", null)).isEqualTo("review");
    }

    @Test
    void theBuiltInTextsAreThoseOfTheScreens() throws IOException {
        for (Locale language : Labels.LANGUAGES) {
            @SuppressWarnings("unchecked")
            Map<String, Object> screens = JsonMapper.builder().build().readValue(Files.readString(
                    CATALOGUES.resolve(language.getLanguage() + ".json"), StandardCharsets.UTF_8), Map.class);
            Labels labels = english.in(language);
            for (String code : List.of("todo", "in_progress", "done")) {
                assertThat(labels.status(mob, code)).as(language + " " + code).isEqualTo(screens.get("values.status." + code));
            }
            for (String code : List.of("start", "finish", "reopen")) {
                assertThat(labels.transition(code, null)).as(language + " " + code)
                        .isEqualTo(screens.get("values.transition." + code));
            }
        }
    }
}
