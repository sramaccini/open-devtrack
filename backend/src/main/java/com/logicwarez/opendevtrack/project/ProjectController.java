/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.project;

import static com.logicwarez.opendevtrack.shared.ConfigurationChanged.values;

import com.logicwarez.opendevtrack.access.PermissionSchemes;
import com.logicwarez.opendevtrack.access.ProjectAccess;
import com.logicwarez.opendevtrack.access.ProjectAccess.Change;
import com.logicwarez.opendevtrack.access.ProjectGroup;
import com.logicwarez.opendevtrack.access.ProjectMember;
import com.logicwarez.opendevtrack.access.ProjectRole;
import com.logicwarez.opendevtrack.identity.TenantUsers;
import com.logicwarez.opendevtrack.platform.AdminLog;
import com.logicwarez.opendevtrack.platform.ApiDoc;
import com.logicwarez.opendevtrack.platform.CurrentUser;
import com.logicwarez.opendevtrack.platform.Problems;
import com.logicwarez.opendevtrack.project.ProjectApi.CreateProject;
import com.logicwarez.opendevtrack.project.ProjectApi.EditProject;
import com.logicwarez.opendevtrack.project.ProjectApi.MemberRequest;
import com.logicwarez.opendevtrack.project.ProjectApi.MemberView;
import com.logicwarez.opendevtrack.project.ProjectApi.ProjectGroupView;
import com.logicwarez.opendevtrack.project.ProjectApi.ProjectGroupRequest;
import com.logicwarez.opendevtrack.project.ProjectApi.ProjectView;
import com.logicwarez.opendevtrack.project.ProjectApi.SchemeChoice;
import static com.logicwarez.opendevtrack.shared.ConfigurationChanged.values;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Projects of the tenant of the session (E1) and their members.
 *
 * <ul>
 *   <li>{@code odt.project.browse} (global): list and read the projects of the tenant and their members;</li>
 *   <li>{@code odt.project.create} (global): create one; the creator becomes its lead and admin;</li>
 *   <li>{@code odt.project.edit}, {@code odt.member.manage} (project role admin): edit it, pick its permission scheme
 *   (ADR-22), manage its members.</li>
 * </ul>
 * A project of another tenant answers 404, as one that does not exist (ADR-09).
 */
@RestController
@Transactional(readOnly = true)
@PreAuthorize("hasAuthority('odt.project.browse')")
class ProjectController {

    static final Pattern KEY = Pattern.compile("^[A-Z][A-Z0-9]{1,9}$");
    private static final String NOT_FOUND = "Project not found";

    private final ProjectRepository projects;
    private final ProjectAccess access;
    private final PermissionSchemes schemes;
    private final TenantUsers users;
    private final CurrentUser user;
    private final ApplicationEventPublisher events;
    private final AdminLog log;

    ProjectController(ProjectRepository projects, ProjectAccess access, PermissionSchemes schemes, TenantUsers users,
                      CurrentUser user, ApplicationEventPublisher events, AdminLog log) {
        this.projects = projects;
        this.access = access;
        this.schemes = schemes;
        this.users = users;
        this.user = user;
        this.events = events;
        this.log = log;
    }

    @ApiDoc(value = "The projects of the tenant the user sees", answer = ProjectView.class, list = true)
    @GetMapping("/api/projects")
    List<ProjectView> list(@RequestParam(name = "q", defaultValue = "") String text,
                           @RequestParam(defaultValue = "false") boolean creatable) {
        // q: key or name containing the text, for a lookup; creatable: only those where the user creates issues.
        String typed = text.strip().toLowerCase(Locale.ROOT);
        List<ProjectEntity> all = projects.findByTenantIdOrderByKey(user.tenantId()).stream()
                .filter(p -> typed.isEmpty() || p.key().toLowerCase(Locale.ROOT).contains(typed)
                        || p.name().toLowerCase(Locale.ROOT).contains(typed))
                .toList();
        Map<UUID, ProjectRole> roles = access.roles(all.stream().map(ProjectEntity::id).toList(), user.username());
        return all.stream().map(p -> view(p, Optional.ofNullable(roles.get(p.id()))))
                .filter(v -> !creatable || v.perm().get("createIssue"))
                .toList();
    }

    @ApiDoc(value = "A project", answer = ProjectView.class)
    @GetMapping("/api/projects/{key}")
    ResponseEntity<?> get(@PathVariable String key) {
        return find(key).<ResponseEntity<?>>map(p -> ResponseEntity.ok(view(p, access.role(p.id(), user.username()))))
                .orElseGet(() -> Problems.notFound(NOT_FOUND));
    }

    @ApiDoc(value = "Creates a project; its author becomes its admin", answer = ProjectView.class, status = 201)
    @PostMapping("/api/projects")
    @PreAuthorize("hasAuthority('odt.project.create')")
    @Transactional
    ResponseEntity<?> create(@RequestBody CreateProject request) {
        String key = request.key() == null ? "" : request.key().strip();
        if (!KEY.matcher(key).matches()) {
            return Problems.badRequest("The key is 2 to 10 capital letters or digits, starting with a letter (for example ODT)");
        }
        Optional<String> invalid = checkName(request.name(), request.description());
        if (invalid.isPresent()) {
            return Problems.badRequest(invalid.get());
        }
        if (projects.existsByTenantIdAndKey(user.tenantId(), key)) {
            return Problems.conflict("A project with the key " + key + " already exists");
        }
        ProjectEntity project = projects.saveAndFlush(new ProjectEntity(user.tenantId(), key, request.name().strip(),
                blankToNull(request.description()), user.username(), Instant.now()));
        access.grant(project.id(), user.username(), ProjectRole.ADMIN, user.username());
        events.publishEvent(new ProjectCreated(project.id(), project.tenantId(), key, user.username(), project.createdAt()));
        log.project(project.id(), "project.created", key, null,
                values("key", key, "name", project.name(), "description", project.description(), "lead", project.lead()));
        return ResponseEntity.status(HttpStatus.CREATED).body(view(project, Optional.of(ProjectRole.ADMIN)));
    }

    /** Name, description and lead; the version read with the project, or 412 if someone saved in the meantime. */
    @ApiDoc(value = "Changes a project", answer = ProjectView.class, project = "odt.project.edit")
    @PutMapping("/api/projects/{key}")
    @Transactional
    ResponseEntity<?> edit(@PathVariable String key, @RequestBody EditProject request) {
        Optional<ProjectEntity> found = find(key);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        ProjectEntity project = found.get();
        if (!can(project, "odt.project.edit")) {
            return Problems.forbidden("Only an admin of the project can edit it");
        }
        Optional<String> invalid = checkName(request.name(), request.description());
        if (invalid.isPresent()) {
            return Problems.badRequest(invalid.get());
        }
        String lead = request.lead() == null || request.lead().isBlank() ? project.lead() : request.lead().strip();
        if (access.role(project.id(), lead).isEmpty()) {
            return Problems.badRequest("The lead must be a member of the project");
        }
        if (request.version() == null || request.version() != project.version()) {
            return Problems.changedMeanwhile();
        }
        var before = values("name", project.name(), "description", project.description(), "lead", project.lead());
        project.edit(request.name().strip(), blankToNull(request.description()), lead);
        log.project(project.id(), "project.changed", project.key(), before,
                values("name", project.name(), "description", project.description(), "lead", project.lead()));
        try {
            projects.saveAndFlush(project);
        } catch (ObjectOptimisticLockingFailureException e) {
            return Problems.changedMeanwhile();
        }
        return ResponseEntity.ok(view(project, access.role(project.id(), user.username())));
    }

    /** Members of the project; {@code q} keeps those whose name contains it (the pickers of assignees). */
    @ApiDoc(value = "The members of a project and their roles", answer = MemberView.class, list = true)
    @GetMapping("/api/projects/{key}/members")
    ResponseEntity<?> members(@PathVariable String key, @RequestParam(required = false) String q) {
        String text = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        return find(key).<ResponseEntity<?>>map(p -> {
            boolean manage = can(p, "odt.member.manage");
            return ResponseEntity.ok(access.members(p.id()).stream()
                    .filter(m -> m.username().toLowerCase(Locale.ROOT).contains(text))
                    .map(m -> memberView(m, manage)).toList());
        }).orElseGet(() -> Problems.notFound(NOT_FOUND));
    }

    /** Adds a member, or changes the role of one: only users of the tenant. */
    @ApiDoc(value = "Adds a member to a project, or changes the role of one",
            answer = MemberView.class, project = "odt.member.manage")
    @PostMapping("/api/projects/{key}/members")
    @Transactional
    ResponseEntity<?> addMember(@PathVariable String key, @RequestBody MemberRequest request) {
        return setRole(key, request.username(), request.role());
    }

    @ApiDoc(value = "Changes the role of a member", answer = MemberView.class, project = "odt.member.manage")
    @PutMapping("/api/projects/{key}/members/{username}")
    @Transactional
    ResponseEntity<?> changeRole(@PathVariable String key, @PathVariable String username, @RequestBody MemberRequest request) {
        return setRole(key, username, request.role());
    }

    @ApiDoc(value = "Removes a member from a project", status = 204, project = "odt.member.manage")
    @DeleteMapping("/api/projects/{key}/members/{username}")
    @Transactional
    ResponseEntity<?> removeMember(@PathVariable String key, @PathVariable String username) {
        Optional<ProjectEntity> found = find(key);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!can(found.get(), "odt.member.manage")) {
            return Problems.forbidden("Only an admin of the project can manage its members");
        }
        Optional<ProjectRole> was = ownRole(found.get(), username);
        return switch (access.revoke(found.get().id(), username)) {
            case DONE -> {
                log.project(found.get().id(), "member.removed", username, values("role", was.map(ProjectRole::value).orElse(null)), null);
                yield ResponseEntity.noContent().build();
            }
            case NOT_A_MEMBER -> Problems.notFound("Not a member of the project");
            case LAST_ADMIN -> Problems.conflict("A project keeps at least one admin");
        };
    }

    private ResponseEntity<?> setRole(String key, String username, String roleName) {
        Optional<ProjectEntity> found = find(key);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        ProjectEntity project = found.get();
        if (!can(project, "odt.member.manage")) {
            return Problems.forbidden("Only an admin of the project can manage its members");
        }
        Optional<ProjectRole> role = ProjectRole.parse(roleName);
        if (role.isEmpty()) {
            return Problems.badRequest("The role is one of " + String.join(", ", ProjectRole.names()));
        }
        if (username == null || users.find(username.strip()).isEmpty()) {
            return Problems.badRequest("No user with this name in the workspace");
        }
        String member = username.strip();
        Optional<ProjectRole> was = ownRole(project, member);
        if (access.grant(project.id(), member, role.get(), user.username()) == Change.LAST_ADMIN) {
            return Problems.conflict("A project keeps at least one admin");
        }
        ProjectMember saved = access.members(project.id()).stream().filter(m -> m.username().equals(member)).findFirst().orElseThrow();
        log.project(project.id(), was.isEmpty() ? "member.added" : "member.role_changed", member,
                was.map(r -> values("role", r.value())).orElse(null), values("role", role.get().value()));
        return ResponseEntity.ok(memberView(saved, true));
    }

    /** The groups that are members of the project, with their roles (ADR-22). */
    @ApiDoc(value = "The groups of a project and their roles", answer = ProjectGroupView.class, list = true)
    @GetMapping("/api/projects/{key}/groups")
    ResponseEntity<?> groups(@PathVariable String key) {
        return find(key).<ResponseEntity<?>>map(p -> {
            boolean manage = can(p, "odt.member.manage");
            return ResponseEntity.ok(access.groups(p.id()).stream().map(g -> groupView(g, manage)).toList());
        }).orElseGet(() -> Problems.notFound(NOT_FOUND));
    }

    /** Adds a group of the workspace to the project with a role, or changes its role. */
    @ApiDoc(value = "Adds a group to a project, or changes its role", answer = ProjectGroupView.class,
            project = "odt.member.manage")
    @PostMapping("/api/projects/{key}/groups")
    @Transactional
    ResponseEntity<?> addGroup(@PathVariable String key, @RequestBody ProjectGroupRequest request) {
        Optional<ProjectEntity> found = find(key);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        ProjectEntity project = found.get();
        if (!can(project, "odt.member.manage")) {
            return Problems.forbidden("Only an admin of the project can manage its members");
        }
        Optional<ProjectRole> role = request == null ? Optional.empty() : ProjectRole.parse(request.role());
        if (role.isEmpty()) {
            return Problems.badRequest("The role is one of " + String.join(", ", ProjectRole.names()));
        }
        if (request.group() == null) {
            return Problems.badRequest("No group with this id in the workspace");
        }
        Optional<ProjectGroup> wasGroup = access.groups(project.id()).stream().filter(g -> g.id().equals(request.group())).findFirst();
        Optional<Change> change = access.grantGroup(project.id(), request.group(), role.get(), user.username());
        if (change.isEmpty()) {
            return Problems.badRequest("No group with this id in the workspace");
        }
        if (change.get() == Change.LAST_ADMIN) {
            return Problems.conflict("A project keeps at least one admin");
        }
        ProjectGroup saved = access.groups(project.id()).stream().filter(g -> g.id().equals(request.group()))
                .findFirst().orElseThrow();
        log.project(project.id(), wasGroup.isEmpty() ? "project.group_added" : "project.group_role_changed", saved.name(),
                wasGroup.map(g -> values("role", g.role().value())).orElse(null), values("role", saved.role().value()));
        return ResponseEntity.ok(groupView(saved, true));
    }

    @ApiDoc(value = "Removes a group from a project", status = 204, project = "odt.member.manage")
    @DeleteMapping("/api/projects/{key}/groups/{group}")
    @Transactional
    ResponseEntity<?> removeGroup(@PathVariable String key, @PathVariable UUID group) {
        Optional<ProjectEntity> found = find(key);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!can(found.get(), "odt.member.manage")) {
            return Problems.forbidden("Only an admin of the project can manage its members");
        }
        Optional<ProjectGroup> was = access.groups(found.get().id()).stream().filter(g -> g.id().equals(group)).findFirst();
        return switch (access.revokeGroup(found.get().id(), group)) {
            case DONE -> {
                log.project(found.get().id(), "project.group_removed", was.map(ProjectGroup::name).orElse(group.toString()),
                        values("role", was.map(g -> g.role().value()).orElse(null)), null);
                yield ResponseEntity.noContent().build();
            }
            case NOT_A_MEMBER -> Problems.notFound("The group is not in the project");
            case LAST_ADMIN -> Problems.conflict("A project keeps at least one admin");
        };
    }

    /** The permission scheme the project uses, among those of the tenant; the default one drops the choice. */
    @ApiDoc(value = "Picks the permission scheme of a project", answer = ProjectView.class, project = "odt.project.edit")
    @PutMapping("/api/projects/{key}/permission-scheme")
    @Transactional
    ResponseEntity<?> useScheme(@PathVariable String key, @RequestBody SchemeChoice request) {
        Optional<ProjectEntity> found = find(key);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        ProjectEntity project = found.get();
        if (!can(project, "odt.project.edit")) {
            return Problems.forbidden("Only an admin of the project can pick its permission scheme");
        }
        String before = schemes.scheme(user.tenantId(), project.id()).name();
        Optional<PermissionSchemes.SchemeRef> used = request == null || request.scheme() == null ? Optional.empty()
                : schemes.use(user.tenantId(), project.id(), request.scheme());
        if (used.isEmpty()) {
            return Problems.badRequest("No permission scheme with this id in the workspace");
        }
        log.project(project.id(), "project.scheme_changed", project.key(), values("scheme", before), values("scheme", used.get().name()));
        return ResponseEntity.ok(view(project, access.role(project.id(), user.username())));
    }

    private Optional<ProjectRole> ownRole(ProjectEntity project, String username) {
        return access.members(project.id()).stream().filter(m -> m.username().equals(username)).findFirst()
                .map(ProjectMember::own);
    }

    private Optional<ProjectEntity> find(String key) {
        return projects.findByTenantIdAndKey(user.tenantId(), key);
    }

    private boolean can(ProjectEntity project, String permission) {
        return access.permissions(project.id(), user.username()).contains(permission);
    }

    private static Optional<String> checkName(String name, String description) {
        if (name == null || name.isBlank() || name.strip().length() > 100) {
            return Optional.of("The name is required, at most 100 characters");
        }
        if (description != null && description.length() > 2000) {
            return Optional.of("The description is at most 2000 characters");
        }
        return Optional.empty();
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }

    private ProjectView view(ProjectEntity p, Optional<ProjectRole> role) {
        Set<String> permissions = access.permissions(p.id(), role);
        Map<String, Boolean> perm = Map.of(
                "browse", permissions.contains("odt.issue.browse"),
                "edit", permissions.contains("odt.project.edit"),
                "manageMembers", permissions.contains("odt.member.manage"),
                "createIssue", permissions.contains("odt.issue.create"),
                "manageSprints", permissions.contains("odt.sprint.manage"));
        PermissionSchemes.SchemeRef scheme = schemes.scheme(p.tenantId(), p.id());
        return new ProjectView(p.id(), p.key(), p.name(), p.description(), p.lead(), role.map(ProjectRole::value).orElse(null),
                p.createdAt(), p.version(), scheme.id(), scheme.name(), perm);
    }

    private MemberView memberView(ProjectMember m, boolean manage) {
        return new MemberView(m.username(), m.role().value(), m.own() == null ? null : m.own().value(), m.groups(),
                m.grantedBy(), m.grantedAt(),
                Map.of("change", manage, "remove", manage && m.own() != null && !m.username().equals(user.username())));
    }

    private static ProjectGroupView groupView(ProjectGroup g, boolean manage) {
        return new ProjectGroupView(g.id(), g.name(), g.role().value(), g.grantedBy(), g.grantedAt(),
                Map.of("change", manage, "remove", manage));
    }
}
