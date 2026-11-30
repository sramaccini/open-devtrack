/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.reporting;

import com.logicwarez.opendevtrack.access.ProjectAccess;
import com.logicwarez.opendevtrack.access.SecurityLevels;
import com.logicwarez.opendevtrack.platform.ApiDoc;
import com.logicwarez.opendevtrack.platform.CurrentUser;
import com.logicwarez.opendevtrack.platform.Problems;
import com.logicwarez.opendevtrack.project.ProjectRef;
import com.logicwarez.opendevtrack.project.Projects;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The reports of a project (ADR-17) for its dashboard: indicators, burndown, velocity, cumulative flow, created vs
 * resolved, time tracking of a sprint and logged time (ADR-36). For the members of the project (and the admin of the tenant), counting the issues they see (ADR-34).
 */
@RestController
@PreAuthorize("hasAuthority('odt.project.browse')")
class ReportController {

    static final String BROWSE = "odt.issue.browse";

    private final Reports reports;
    private final Projects projects;
    private final ProjectAccess access;
    private final CurrentUser user;
    private final SecurityLevels levels;

    ReportController(Reports reports, Projects projects, ProjectAccess access, CurrentUser user,
                     SecurityLevels levels) {
        this.reports = reports;
        this.projects = projects;
        this.access = access;
        this.user = user;
        this.levels = levels;
    }

    @ApiDoc(value = "The indicators of a project", answer = Map.class, project = "odt.issue.browse")
    @GetMapping("/api/projects/{key}/reports/summary")
    ResponseEntity<?> summary(@PathVariable String key) {
        return of(key, (p, seen) -> reports.summary(p.id(), seen));
    }

    @ApiDoc(value = "The sprints of a project that match q, for the choice of the burndown",
            answer = Map.class, list = true, project = "odt.issue.browse", internal = true)
    @GetMapping("/api/projects/{key}/reports/sprints")
    ResponseEntity<?> sprints(@PathVariable String key, @RequestParam(required = false) String q) {
        return of(key, (p, seen) -> reports.sprints(p.id(), q));
    }

    @ApiDoc(value = "The burndown of a sprint, by day (the active one, else the last, without sprint)",
            answer = Map.class, list = true, project = "odt.issue.browse")
    @GetMapping("/api/projects/{key}/reports/burndown")
    ResponseEntity<?> burndown(@PathVariable String key, @RequestParam(required = false) String sprint) {
        UUID sprintId;
        try {
            sprintId = sprint == null || sprint.isBlank() ? null : UUID.fromString(sprint);
        } catch (IllegalArgumentException e) {
            return Problems.badRequest("Not a sprint: " + sprint);
        }
        return of(key, (p, seen) -> reports.burndown(p.id(), sprintId, seen));
    }

    @ApiDoc(value = "Time tracking of a sprint: its issues with estimates and time logged (the active one, else the last)",
            answer = Map.class, list = true, project = "odt.issue.browse")
    @GetMapping("/api/projects/{key}/reports/time-tracking")
    ResponseEntity<?> timeTracking(@PathVariable String key, @RequestParam(required = false) String sprint) {
        UUID sprintId;
        try {
            sprintId = sprint == null || sprint.isBlank() ? null : UUID.fromString(sprint);
        } catch (IllegalArgumentException e) {
            return Problems.badRequest("Not a sprint: " + sprint);
        }
        return of(key, (p, seen) -> reports.timeTracking(p.id(), sprintId, seen));
    }

    @ApiDoc(value = "The time logged per person and week, the last 8 weeks",
            answer = Map.class, list = true, project = "odt.issue.browse")
    @GetMapping("/api/projects/{key}/reports/logged-time")
    ResponseEntity<?> loggedTime(@PathVariable String key) {
        return of(key, (p, seen) -> reports.loggedTime(p.id(), seen));
    }

    @ApiDoc(value = "The points committed and done in the last sprints",
            answer = Map.class, list = true, project = "odt.issue.browse")
    @GetMapping("/api/projects/{key}/reports/velocity")
    ResponseEntity<?> velocity(@PathVariable String key) {
        return of(key, (p, seen) -> reports.velocity(p.id(), seen));
    }

    @ApiDoc(value = "The indicators of the Summary: resolved, updated and created in the last 7 days, due in the next 7",
            answer = Map.class, project = "odt.issue.browse")
    @GetMapping("/api/projects/{key}/reports/overview")
    ResponseEntity<?> overview(@PathVariable String key, @RequestParam(required = false) String assignee) {
        return of(key, (p, seen) -> reports.overview(p.id(), seen, assignee));
    }

    @ApiDoc(value = "The issues per status, priority, type or assignee, with their share in percent",
            answer = Map.class, list = true, project = "odt.issue.browse")
    @GetMapping("/api/projects/{key}/reports/breakdown")
    ResponseEntity<?> breakdown(@PathVariable String key, @RequestParam String by,
                                @RequestParam(required = false) String assignee) {
        if (!Reports.BREAKDOWNS.contains(by)) {
            return Problems.badRequest("Not a breakdown: " + by);
        }
        return of(key, (p, seen) -> reports.breakdown(p.id(), seen, by, assignee));
    }

    @ApiDoc(value = "The issues of each status category, by day",
            answer = Map.class, list = true, project = "odt.issue.browse")
    @GetMapping("/api/projects/{key}/reports/flow")
    ResponseEntity<?> flow(@PathVariable String key) {
        return of(key, (p, seen) -> reports.flow(p.id(), seen));
    }

    @ApiDoc(value = "The issues created and resolved, by day",
            answer = Map.class, list = true, project = "odt.issue.browse")
    @GetMapping("/api/projects/{key}/reports/created-resolved")
    ResponseEntity<?> createdResolved(@PathVariable String key) {
        return of(key, (p, seen) -> reports.createdResolved(p.id(), seen));
    }

    private ResponseEntity<?> of(String key, BiFunction<ProjectRef, Reports.Seen, Object> report) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound("Project not found");
        }
        if (!access.permissions(project.get().id(), user.username()).contains(BROWSE)) {
            return Problems.forbidden("Only the members of the project see its reports");
        }
        UUID id = project.get().id();
        Reports.Seen seen = Reports.Seen.of(levels.reach(id, user.username()),
                levels.of(id).stream().map(SecurityLevels.Level::id).toList(), user.username());
        return ResponseEntity.ok(report.apply(project.get(), seen));
    }
}
