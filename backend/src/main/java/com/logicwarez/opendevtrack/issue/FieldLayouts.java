/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.issue;

import com.logicwarez.opendevtrack.issue.IssueEditor.Fields;
import com.logicwarez.opendevtrack.platform.Problems.FieldError;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The layouts of the fields per project and issue type (ADR-32): which optional system fields a type hides or
 * requires, which custom fields it shows and in what order, and the template of its description. A type without a
 * layout shows every field and requires none of the optional ones. A hidden field is only not drawn: its value stays.
 */
@Component
class FieldLayouts {

    /** The optional system fields, in the order of the page; the others are always shown. */
    static final List<String> OPTIONAL = List.of("reviewer", "team", "startOn", "dueOn", "labels", "points",
            "originalEstimate");
    static final String REQUIRED = "fieldRequired";
    static final int MAX_TEMPLATE = 10_000;

    private final FieldLayoutRepository layouts;

    FieldLayouts(FieldLayoutRepository layouts) {
        this.layouts = layouts;
    }

    /** The layout of a type; {@code custom} null for every custom field of the project. */
    record Layout(List<String> hidden, List<String> required, List<String> custom, String template, long version) {

        static final Layout NONE = new Layout(List.of(), List.of(), null, null, 0);

        boolean requires(String field) {
            return required.contains(field);
        }
    }

    Layout of(UUID projectId, IssueType type) {
        return layouts.findByProjectIdAndIssueType(projectId, type).map(FieldLayouts::layout).orElse(Layout.NONE);
    }

    /** The layout of every type of the project, those without a row too. */
    Map<IssueType, Layout> all(UUID projectId) {
        Map<IssueType, Layout> all = new EnumMap<>(IssueType.class);
        for (IssueType type : IssueType.values()) {
            all.put(type, Layout.NONE);
        }
        layouts.findByProjectId(projectId).forEach(l -> all.put(l.issueType(), layout(l)));
        return all;
    }

    /**
     * The system fields that the type of the issue requires and that have no value. The story points are kept by
     * Planning ({@code agile}), which checks them itself when they change.
     */
    List<FieldError> missing(UUID projectId, Fields f) {
        Layout layout = of(projectId, f.type());
        List<FieldError> missing = new ArrayList<>();
        check(missing, layout, "reviewer", f.reviewer());
        check(missing, layout, "team", f.teamId());
        check(missing, layout, "startOn", f.startOn());
        check(missing, layout, "dueOn", f.dueOn());
        check(missing, layout, "labels", f.labels() == null || f.labels().isEmpty() ? null : f.labels());
        check(missing, layout, "originalEstimate", f.originalEstimate());
        return missing;
    }

    /** The template of the description of a type, {@code null} for none. */
    String template(UUID projectId, IssueType type) {
        return of(projectId, type).template();
    }

    /** The custom fields of the type in the order of its layout, or all of them without one. */
    List<CustomFields.FieldRow> order(UUID projectId, IssueType type, List<CustomFields.FieldRow> rows) {
        List<String> custom = of(projectId, type).custom();
        if (custom == null) {
            return rows;
        }
        Map<String, CustomFields.FieldRow> byKey = new java.util.HashMap<>();
        rows.forEach(r -> byKey.put(r.key(), r));
        return custom.stream().filter(byKey::containsKey).map(byKey::get).toList();
    }

    private static void check(List<FieldError> missing, Layout layout, String field, Object value) {
        if (layout.requires(field) && value == null) {
            missing.add(new FieldError("/" + field, REQUIRED));
        }
    }

    private static Layout layout(FieldLayoutEntity l) {
        return new Layout(List.copyOf(l.hidden()), List.copyOf(l.required()),
                l.custom() == null ? null : List.copyOf(l.custom()), l.template(), l.version());
    }
}
