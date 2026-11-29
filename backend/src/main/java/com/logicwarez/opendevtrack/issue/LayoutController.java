/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.issue;

import static com.logicwarez.opendevtrack.shared.ConfigurationChanged.values;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.logicwarez.opendevtrack.access.ProjectAccess;
import com.logicwarez.opendevtrack.issue.FieldLayouts.Layout;
import com.logicwarez.opendevtrack.platform.AdminLog;
import com.logicwarez.opendevtrack.platform.ApiDoc;
import com.logicwarez.opendevtrack.platform.CurrentUser;
import com.logicwarez.opendevtrack.platform.Problems;
import com.logicwarez.opendevtrack.project.ProjectRef;
import com.logicwarez.opendevtrack.project.Projects;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The layouts of the fields per issue type of a project (ADR-32). The members read them, for the issue page and the
 * new issue; the admins of the project ({@code odt.project.edit}) change them, as they change the custom fields.
 */
@RestController
@Transactional(readOnly = true)
@PreAuthorize("hasAuthority('odt.project.browse')")
class LayoutController {

    private static final String NOT_FOUND = "Project not found";
    private static final String NOT_A_MEMBER = "Only the members of the project see its layouts";

    private final Projects projects;
    private final FieldLayoutRepository repository;
    private final FieldLayouts layouts;
    private final FieldDefinitionRepository definitions;
    private final ProjectAccess access;
    private final CurrentUser user;
    private final AdminLog log;

    LayoutController(Projects projects, FieldLayoutRepository repository, FieldLayouts layouts,
                     FieldDefinitionRepository definitions, ProjectAccess access, CurrentUser user, AdminLog log) {
        this.projects = projects;
        this.repository = repository;
        this.layouts = layouts;
        this.definitions = definitions;
        this.access = access;
        this.user = user;
        this.log = log;
    }

    /**
     * The layout of a type: {@code custom} the custom fields of the type in their order, or {@code null} with
     * {@code allCustom} for every field of the project; {@code version} 0 for a type without a layout.
     */
    record LayoutRow(String type, List<String> hidden, List<String> required, boolean allCustom, List<String> custom,
                     String template, long version, @JsonProperty("_perm") Map<String, Boolean> perm) {
    }

    /** {@code allCustom} true, or absent with {@code custom} absent, keeps every custom field of the project. */
    record LayoutRequest(List<String> hidden, List<String> required, Boolean allCustom, List<String> custom,
                         String template, Long version) {
    }

    @ApiDoc(value = "The field layouts of a project, one per issue type", answer = LayoutRow.class, list = true,
            project = "odt.issue.browse")
    @GetMapping("/api/projects/{key}/layouts")
    ResponseEntity<?> list(@PathVariable String key) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        Set<String> permissions = permissions(project.get());
        if (!permissions.contains("odt.issue.browse")) {
            return Problems.forbidden(NOT_A_MEMBER);
        }
        boolean edit = permissions.contains("odt.project.edit");
        return ResponseEntity.ok(layouts.all(project.get().id()).entrySet().stream()
                .map(e -> row(e.getKey(), e.getValue(), edit)).toList());
    }

    @ApiDoc(value = "The field layout of an issue type", answer = LayoutRow.class, project = "odt.issue.browse")
    @GetMapping("/api/projects/{key}/layouts/{type}")
    ResponseEntity<?> get(@PathVariable String key, @PathVariable String type) {
        Optional<ProjectRef> project = projects.find(key);
        Optional<IssueType> issueType = IssueType.parse(type);
        if (project.isEmpty() || issueType.isEmpty()) {
            return Problems.notFound(project.isEmpty() ? NOT_FOUND : "Issue type not found");
        }
        Set<String> permissions = permissions(project.get());
        if (!permissions.contains("odt.issue.browse")) {
            return Problems.forbidden(NOT_A_MEMBER);
        }
        return ResponseEntity.ok(row(issueType.get(), layouts.of(project.get().id(), issueType.get()),
                permissions.contains("odt.project.edit")));
    }

    /** The whole layout of the type, from the version read (0 for a type without one), or 412 if it changed. */
    @ApiDoc(value = "Changes the field layout of an issue type", answer = LayoutRow.class,
            project = "odt.project.edit")
    @PutMapping("/api/projects/{key}/layouts/{type}")
    @Transactional
    ResponseEntity<?> edit(@PathVariable String key, @PathVariable String type, @RequestBody LayoutRequest request) {
        Optional<ProjectRef> project = projects.find(key);
        Optional<IssueType> issueType = IssueType.parse(type);
        if (project.isEmpty() || issueType.isEmpty()) {
            return Problems.notFound(project.isEmpty() ? NOT_FOUND : "Issue type not found");
        }
        if (!permissions(project.get()).contains("odt.project.edit")) {
            return Problems.forbidden("Only an admin of the project changes its layouts");
        }
        Optional<FieldLayoutEntity> found = repository.findByProjectIdAndIssueType(project.get().id(), issueType.get());
        FieldLayoutEntity layout = found.orElseGet(() -> new FieldLayoutEntity(project.get().id(), issueType.get()));
        if (request.version() == null || request.version() != layout.version()) {
            return Problems.changedMeanwhile();
        }
        List<String> hidden;
        List<String> required;
        List<String> custom;
        try {
            hidden = system(request.hidden(), issueType.get());
            required = system(request.required(), issueType.get());
            custom = custom(project.get(), request);
        } catch (IllegalArgumentException e) {
            return Problems.badRequest(e.getMessage());
        }
        if (hidden.stream().anyMatch(required::contains)) {
            return Problems.badRequest("A field is either hidden or required, not both");
        }
        String template = request.template() == null || request.template().isBlank() ? null : request.template();
        if (template != null && template.length() > FieldLayouts.MAX_TEMPLATE) {
            return Problems.badRequest("The template is at most " + FieldLayouts.MAX_TEMPLATE + " characters");
        }
        Map<String, Object> before = found.isEmpty() ? null : logged(layout);
        layout.edit(hidden, required, custom, template);
        try {
            repository.saveAndFlush(layout);
        } catch (ObjectOptimisticLockingFailureException e) {
            return Problems.changedMeanwhile();
        }
        log.project(project.get().id(), "customfield.layout_changed", issueType.get().value(), before, logged(layout));
        return ResponseEntity.ok(row(issueType.get(), layouts.of(project.get().id(), issueType.get()), true));
    }

    /** Optional system fields, without repetitions, in the order of the page; a subtask has no story points. */
    private static List<String> system(List<String> given, IssueType type) {
        if (given == null) {
            return List.of();
        }
        Set<String> names = new LinkedHashSet<>(given);
        for (String name : names) {
            if (!FieldLayouts.OPTIONAL.contains(name)) {
                throw new IllegalArgumentException("A field of a layout is one of "
                        + String.join(", ", FieldLayouts.OPTIONAL));
            }
        }
        if (type == IssueType.SUBTASK && names.contains("points")) {
            throw new IllegalArgumentException("A subtask has no story points: its parent has them (ADR-28)");
        }
        return FieldLayouts.OPTIONAL.stream().filter(names::contains).toList();
    }

    /** The custom fields of the type, in the order given, each a field of the project; {@code null} for all. */
    private List<String> custom(ProjectRef project, LayoutRequest request) {
        if (Boolean.TRUE.equals(request.allCustom()) || request.allCustom() == null && request.custom() == null) {
            return null;
        }
        Set<String> known = definitions.findByProjectIdOrderByPositionAscKeyAsc(project.id()).stream()
                .map(FieldDefinitionEntity::key).collect(Collectors.toSet());
        List<String> custom = new ArrayList<>(new LinkedHashSet<>(request.custom() == null ? List.of()
                : request.custom()));
        for (String key : custom) {
            if (!known.contains(key)) {
                throw new IllegalArgumentException("No custom field " + key + " in the project");
            }
        }
        return custom;
    }

    private Set<String> permissions(ProjectRef project) {
        return access.permissions(project.id(), user.username());
    }

    /** What the audit log keeps of a layout. */
    private static Map<String, Object> logged(FieldLayoutEntity l) {
        return values("hidden", l.hidden().isEmpty() ? null : String.join(", ", l.hidden()),
                "required", l.required().isEmpty() ? null : String.join(", ", l.required()),
                "custom", l.custom() == null ? null : String.join(", ", l.custom()),
                "template", l.template());
    }

    private static LayoutRow row(IssueType type, Layout layout, boolean edit) {
        return new LayoutRow(type.value(), layout.hidden(), layout.required(), layout.custom() == null,
                layout.custom() == null ? List.of() : layout.custom(), layout.template(), layout.version(),
                Map.of("edit", edit));
    }
}
