/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.project;

import static com.logicwarez.opendevtrack.shared.ConfigurationChanged.values;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.logicwarez.opendevtrack.access.ProjectAccess;
import com.logicwarez.opendevtrack.access.SecurityLevels;
import com.logicwarez.opendevtrack.access.SecurityLevels.InvalidLevel;
import com.logicwarez.opendevtrack.access.SecurityLevels.Level;
import com.logicwarez.opendevtrack.platform.AdminLog;
import com.logicwarez.opendevtrack.platform.ApiDoc;
import com.logicwarez.opendevtrack.platform.CurrentUser;
import com.logicwarez.opendevtrack.platform.Problems;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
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
 * The security levels of a project (ADR-34). Its members read them; with {@code mine} only those the user belongs to,
 * the levels they may give an issue (none without {@code odt.issue.secure}). The admins of the project
 * ({@code odt.project.edit}) add, change and delete them; a level that issues have is not deleted.
 */
@RestController
@Transactional(readOnly = true)
@PreAuthorize("hasAuthority('odt.project.browse')")
class SecurityLevelController {

    private static final String NOT_FOUND = "Project not found";
    private static final String NOT_AN_ADMIN = "Only an admin of the project changes its security levels";

    private final Projects projects;
    private final SecurityLevels levels;
    private final ProjectAccess access;
    private final CurrentUser user;
    private final AdminLog log;

    SecurityLevelController(Projects projects, SecurityLevels levels, ProjectAccess access, CurrentUser user,
                            AdminLog log) {
        this.projects = projects;
        this.levels = levels;
        this.access = access;
        this.user = user;
        this.log = log;
    }

    /** A level: its members one per line ({@code role:developer}, {@code group:Leads}, {@code user:luisa}...). */
    record LevelView(UUID id, String name, String description, String members, long version,
                     @JsonProperty("_perm") Map<String, Boolean> perm) {
    }

    record LevelRequest(String name, String description, String members, Long version) {
    }

    @ApiDoc(value = "The security levels of a project; with mine=true those the user belongs to",
            answer = LevelView.class, list = true, project = "odt.issue.browse")
    @GetMapping("/api/projects/{key}/security-levels")
    ResponseEntity<?> list(@PathVariable String key, @RequestParam(required = false) Boolean mine) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        Set<String> permissions = access.permissions(project.get().id(), user.username());
        if (!permissions.contains("odt.issue.browse")) {
            return Problems.forbidden("Only the members of the project see its security levels");
        }
        boolean edit = permissions.contains("odt.project.edit");
        // Mine: those the user may give an issue, so none without the permission to set the level.
        Set<UUID> reach = !Boolean.TRUE.equals(mine) ? null : permissions.contains("odt.issue.secure")
                ? levels.reach(project.get().id(), user.username()).always() : Set.of();
        return ResponseEntity.ok(levels.of(project.get().id()).stream()
                .filter(l -> reach == null || reach.contains(l.id()))
                .map(l -> view(l, edit)).toList());
    }

    @ApiDoc(value = "Adds a security level", answer = LevelView.class, status = 201, project = "odt.project.edit")
    @PostMapping("/api/projects/{key}/security-levels")
    @Transactional
    ResponseEntity<?> create(@PathVariable String key, @RequestBody LevelRequest request) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!can(project.get())) {
            return Problems.forbidden(NOT_AN_ADMIN);
        }
        Level level;
        try {
            level = levels.create(project.get().id(), user.tenantId(), request.name(), request.description(),
                    request.members());
        } catch (InvalidLevel e) {
            return Problems.badRequest(e.getMessage());
        }
        log.project(project.get().id(), "securitylevel.created", level.name(), null, logged(level));
        return ResponseEntity.status(HttpStatus.CREATED).body(view(level, true));
    }

    @ApiDoc(value = "Changes a security level", answer = LevelView.class, project = "odt.project.edit")
    @PutMapping("/api/projects/{key}/security-levels/{id}")
    @Transactional
    ResponseEntity<?> edit(@PathVariable String key, @PathVariable UUID id, @RequestBody LevelRequest request) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!can(project.get())) {
            return Problems.forbidden(NOT_AN_ADMIN);
        }
        Optional<Level> before = levels.byId(project.get().id(), id);
        if (before.isEmpty()) {
            return Problems.notFound("Security level not found");
        }
        if (request.version() == null || request.version() != before.get().version()) {
            return Problems.changedMeanwhile();
        }
        Optional<Level> level;
        try {
            level = levels.edit(project.get().id(), id, user.tenantId(), request.name(), request.description(),
                    request.members(), request.version());
        } catch (InvalidLevel e) {
            return Problems.badRequest(e.getMessage());
        } catch (ObjectOptimisticLockingFailureException e) {
            return Problems.changedMeanwhile();
        }
        log.project(project.get().id(), "securitylevel.changed", level.get().name(), logged(before.get()),
                logged(level.get()));
        return ResponseEntity.ok(view(level.get(), true));
    }

    @ApiDoc(value = "Deletes a security level that no issue has", status = 204, project = "odt.project.edit")
    @DeleteMapping("/api/projects/{key}/security-levels/{id}")
    @Transactional
    ResponseEntity<?> delete(@PathVariable String key, @PathVariable UUID id) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!can(project.get())) {
            return Problems.forbidden(NOT_AN_ADMIN);
        }
        Optional<Level> before = levels.byId(project.get().id(), id);
        if (!levels.delete(project.get().id(), id)) {
            return Problems.conflict("Some issues have this level: give them another one first");
        }
        before.ifPresent(l -> log.project(project.get().id(), "securitylevel.deleted", l.name(), logged(l), null));
        return ResponseEntity.noContent().build();
    }

    private boolean can(ProjectRef project) {
        return access.permissions(project.id(), user.username()).contains("odt.project.edit");
    }

    private static Map<String, Object> logged(Level l) {
        return values("name", l.name(), "description", l.description(), "members", String.join(", ", l.members()));
    }

    private static LevelView view(Level l, boolean edit) {
        return new LevelView(l.id(), l.name(), l.description(), String.join("\n", l.members()), l.version(),
                Map.of("edit", edit));
    }
}
