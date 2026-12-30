/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.issue;

import com.logicwarez.opendevtrack.access.ProjectAccess;
import com.logicwarez.opendevtrack.issue.ArchivedIssues.Lock;
import com.logicwarez.opendevtrack.issue.IssueApi.ArchiveRequest;
import com.logicwarez.opendevtrack.issue.IssueApi.ChildRow;
import com.logicwarez.opendevtrack.issue.IssueApi.Children;
import com.logicwarez.opendevtrack.issue.IssueApi.CloneRequest;
import com.logicwarez.opendevtrack.issue.IssueApi.IssuePatch;
import com.logicwarez.opendevtrack.issue.IssueApi.IssueRequest;
import com.logicwarez.opendevtrack.issue.IssueApi.IssueRow;
import com.logicwarez.opendevtrack.issue.IssueApi.LabelRow;
import com.logicwarez.opendevtrack.issue.IssueApi.ProjectMoveAnswer;
import com.logicwarez.opendevtrack.issue.IssueApi.ProjectMoveRequest;
import com.logicwarez.opendevtrack.issue.IssueApi.IssueView;
import com.logicwarez.opendevtrack.issue.IssueApi.LayoutView;
import com.logicwarez.opendevtrack.issue.IssueApi.ParentCandidate;
import com.logicwarez.opendevtrack.issue.IssueApi.ParentView;
import com.logicwarez.opendevtrack.issue.IssueApi.TransitionRequest;
import com.logicwarez.opendevtrack.issue.IssueApi.TransitionView;
import com.logicwarez.opendevtrack.issue.IssueApi.IssueWorkflowStatus;
import com.logicwarez.opendevtrack.issue.IssueApi.IssueWorkflowTransition;
import com.logicwarez.opendevtrack.issue.IssueApi.IssueWorkflow;
import com.logicwarez.opendevtrack.issue.IssueEvents.FieldChange;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueChanged;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueCreated;
import com.logicwarez.opendevtrack.issue.IssueEvents.IssueDeleted;
import com.logicwarez.opendevtrack.issue.IssueEditor.Fields;
import com.logicwarez.opendevtrack.issue.IssueEditor.InvalidCustom;
import com.logicwarez.opendevtrack.issue.IssueEditor.InvalidField;
import com.logicwarez.opendevtrack.issue.IssueEditor.Parent;
import com.logicwarez.opendevtrack.issue.Issues.Found;
import com.logicwarez.opendevtrack.platform.ApiDoc;
import com.logicwarez.opendevtrack.platform.CurrentUser;
import com.logicwarez.opendevtrack.platform.Problems;
import com.logicwarez.opendevtrack.project.ProjectRef;
import com.logicwarez.opendevtrack.project.Projects;
import com.logicwarez.opendevtrack.workflow.Labels;
import com.logicwarez.opendevtrack.workflow.Workflows;
import com.logicwarez.opendevtrack.workflow.Workflows.Decision;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Issues of the projects (E2), by the role of the user in the project (module access):
 *
 * <ul>
 *   <li>{@code odt.issue.browse} (viewer): list and read them;</li>
 *   <li>{@code odt.issue.create}, {@code odt.issue.edit} (developer): create them, change their fields;</li>
 *   <li>{@code odt.issue.transition} (developer): move them through the workflow of the project, when the guard of the
 *   transition is true (module workflow, ADR-10);</li>
 *   <li>{@code odt.issue.delete} (admin): delete them;</li>
 *   <li>{@code odt.reporter.edit} (admin): change their reporter;</li>
 *   <li>{@code odt.issue.move} (admin): move them to another project, with {@code odt.issue.create} there (ADR-27);</li>
 *   <li>{@code odt.issue.archive} (admin): archive and restore them (ADR-39).</li>
 * </ul>
 * The status changes only through the transitions; the reporter, the assignee and the reviewer watch the issue
 * ({@link WatcherController}). An issue of a project of another tenant answers 404, as one that does not exist
 * (ADR-09). Every change is published as an event of {@link IssueEvents}.
 */
@RestController
@Transactional(readOnly = true)
@PreAuthorize("hasAuthority('odt.project.browse')")
class IssueController {

    private static final int MAX_SUGGESTED = 20;
    private static final int MAX_LIST = 500;
    private static final String NOT_FOUND = "Issue not found";
    private static final String NOT_A_MEMBER = "Only the members of the project see its issues";
    private static final String NOT_AN_EDITOR = "Only a developer or an admin of the project edits issues";
    private static final String NOT_A_CREATOR = "Only a developer or an admin of the project creates issues";
    private static final String REPORTER = "odt.reporter.edit";
    private static final String CLONE_PREFIX = "CLONE - ";
    private static final String PARENT_ARCHIVED = "The parent is archived: restore it first";
    private static final int MAX_SUMMARY = 255;

    private final IssueRepository issues;
    private final IssueLinkRepository links;
    private final Issues finder;
    private final Projects projects;
    private final ProjectAccess access;
    private final CurrentUser user;
    private final ApplicationEventPublisher events;
    private final Workflows workflows;
    private final WatcherRepository watchers;
    private final VoteRepository votes;
    private final CustomFields customFields;
    private final IssueEditor editor;
    private final IssueMover mover;
    private final IssueArchiver archiver;
    private final ArchivedIssues archived;
    private final Clock clock;
    private final LinkTypes linkTypes;
    private final FieldLayouts layouts;
    private final IssueLevels levels;

    IssueController(IssueRepository issues, IssueLinkRepository links, Issues finder, Projects projects, ProjectAccess access, CurrentUser user,
                    ApplicationEventPublisher events, Workflows workflows, WatcherRepository watchers,
                    VoteRepository votes, CustomFields customFields, IssueEditor editor, IssueMover mover,
                    IssueArchiver archiver, ArchivedIssues archived,
                    LinkTypes linkTypes, FieldLayouts layouts, IssueLevels levels, @Value("${odt.reporting.zone:UTC}") String zone) {
        this.layouts = layouts;
        this.levels = levels;
        this.linkTypes = linkTypes;
        this.editor = editor;
        this.mover = mover;
        this.archiver = archiver;
        this.archived = archived;
        this.clock = Clock.system(ZoneId.of(zone));
        this.workflows = workflows;
        this.customFields = customFields;
        this.watchers = watchers;
        this.votes = votes;
        this.issues = issues;
        this.links = links;
        this.finder = finder;
        this.projects = projects;
        this.access = access;
        this.user = user;
        this.events = events;
    }

    /**
     * Issues of the project, newest first; {@code assignee=me} for those of the user. Archived issues are left out, and
     * {@code archived=true} lists only them (ADR-39).
     */
    @ApiDoc(value = "The issues of a project, newest first (at most 500; the search pages them)",
            answer = IssueRow.class, list = true, project = "odt.issue.browse")
    @GetMapping("/api/projects/{key}/issues")
    ResponseEntity<?> list(@PathVariable String key, @RequestParam(required = false) String status,
                           @RequestParam(required = false) String assignee, @RequestParam(required = false) String q,
                           @RequestParam(name = "archived", defaultValue = "false") boolean onlyArchived) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound("Project not found");
        }
        if (!permissions(project.get()).contains("odt.issue.browse")) {
            return Problems.forbidden(NOT_A_MEMBER);
        }
        String who = "me".equals(assignee) ? user.username() : blankToNull(assignee);
        String text = q == null || q.isBlank() ? null : "%" + q.strip().toLowerCase(Locale.ROOT) + "%";
        Map<String, String> categories = new HashMap<>();
        workflows.statuses(project.get().id()).forEach(s -> categories.put(s.code(), s.category()));
        Labels labels = labels(project.get().id());
        LocalDate today = LocalDate.now(clock);
        List<IssueRow> rows = issues.search(project.get().id(), blankToNull(status), who, text, onlyArchived,
                        Limit.of(MAX_LIST)).stream()
                .filter(finder.visibleIn(project.get().id()))
                .map(i -> new IssueRow(key(project.get(), i), i.number(), i.type().value(), i.summary(), i.status(),
                        labels.status(i.projectId(), i.status()), i.priority().value(), i.assignee(), i.dueOn(),
                        overdue(i.dueOn(), categories.get(i.status()), today) ? "overdue" : null, i.labels(), i.updatedAt(),
                        i.flagged()))
                .toList();
        return ResponseEntity.ok(rows);
    }

    /**
     * The labels already used in the issues of the project that start with {@code q} (all without it), in alphabetical
     * order, at most 20: the suggestions of the labels field.
     */
    @ApiDoc(value = "The labels used in a project that start with q",
            answer = LabelRow.class, list = true, project = "odt.issue.browse", internal = true)
    @GetMapping("/api/projects/{key}/labels")
    ResponseEntity<?> labels(@PathVariable String key, @RequestParam(required = false) String q) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound("Project not found");
        }
        if (!permissions(project.get()).contains("odt.issue.browse")) {
            return Problems.forbidden(NOT_A_MEMBER);
        }
        String prefix = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        return ResponseEntity.ok(issues.labels(project.get().id(), prefix, MAX_SUGGESTED).stream().map(LabelRow::new).toList());
    }

    @ApiDoc(value = "Creates an issue", answer = IssueView.class, status = 201, project = "odt.issue.create")
    @PostMapping("/api/projects/{key}/issues")
    @Transactional
    ResponseEntity<?> create(@PathVariable String key, @RequestBody IssueRequest request) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound("Project not found");
        }
        Set<String> permissions = permissions(project.get());
        if (!permissions.contains("odt.issue.create")) {
            return Problems.forbidden(NOT_A_CREATOR);
        }
        workflows.hold(project.get().id());
        Optional<IssueEntity> parent = editor.newParent(project.get(), null, request.parent());
        archived.among(Lock.BESIDE, parent.stream().map(IssueEntity::id).toList());
        Optional<ResponseEntity<?>> refused = refusedParent(project.get(), parent);
        if (refused.isPresent()) {
            return refused.get();
        }
        IssueEntity issue;
        try {
            issue = newIssue(project.get(), request, permissions, true, null, Parent.NONE, Instant.now());
        } catch (IssueLevels.NotAllowed e) {
            return Problems.forbidden(e.getMessage());
        } catch (InvalidField e) {
            return Problems.badRequest(e.getMessage());
        } catch (InvalidCustom e) {
            return Problems.invalidFields(InvalidCustom.TITLE, e.errors);
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(view(project.get(), issue, permissions));
    }

    /**
     * A copy of an issue in its project, as Jira clones: the summary given (else «CLONE - » and the original's), the
     * type, priority, assignee, reviewer, due date, description, labels and custom fields. The user is its reporter, the
     * status the initial one, and it is linked to the original as «clones»; comments, attachments, watchers, votes, the
     * flag and the plan stay with the original.
     */
    @ApiDoc(value = "Copies an issue into a new one of the same project, linked as a clone",
            answer = IssueView.class, status = 201, project = "odt.issue.create")
    @PostMapping("/api/issues/{issueKey}/clone")
    @Transactional
    ResponseEntity<?> cloneIssue(@PathVariable String issueKey, @RequestBody(required = false) CloneRequest request) {
        Optional<Found> found = find(issueKey);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        ProjectRef project = found.get().project();
        Set<String> permissions = permissions(project);
        if (!permissions.contains("odt.issue.browse")) {
            return Problems.forbidden(NOT_A_MEMBER);
        }
        if (!permissions.contains("odt.issue.create")) {
            return Problems.forbidden(NOT_A_CREATOR);
        }
        IssueEntity original = found.get().issue();
        workflows.hold(project.id());
        // The original and its parent in one call, then both read again: the clone takes what they are now.
        Optional<IssueEntity> above = Optional.ofNullable(original.parentId()).flatMap(issues::findById);
        archived.among(Lock.BESIDE, Stream.concat(Stream.of(original), above.stream()).map(IssueEntity::id).toList());
        if (!archived.reread(original, project.id())
                || !Objects.equals(original.parentId(), above.map(IssueEntity::id).orElse(null))
                || above.isPresent() && !archived.reread(above.get(), project.id())) {
            return Problems.changedMeanwhile();
        }
        if (!finder.visible(project.id(), original)) {
            return Problems.notFound(NOT_FOUND);
        }
        // An archived parent takes no new child (ADR-39): an epic is left out, a subtask waits for its parent.
        Parent parent = editor.parentOf(project, original);
        if (above.filter(IssueEntity::archived).isPresent()) {
            if (original.type() == IssueType.SUBTASK) {
                return Problems.conflict(PARENT_ARCHIVED);
            }
            parent = Parent.NONE;
        }
        String summary = request == null || request.summary() == null ? cloneSummary(original.summary()) : request.summary();
        IssueRequest fields = new IssueRequest(original.type().value(), summary, original.description(),
                original.priority().value(), original.assignee(),
                original.dueOn() == null ? null : original.dueOn().toString(),
                original.startOn() == null ? null : original.startOn().toString(), original.reviewer(), original.labels(),
                original.custom(), editor.durations(original.originalEstimate()), null, editor.teamName(original.teamId()),
                null, null);
        Instant now = Instant.now();
        IssueEntity clone;
        try {
            clone = newIssue(project, fields, permissions, false, original, parent, now);
        } catch (IssueLevels.NotAllowed e) {
            return Problems.forbidden(e.getMessage());
        } catch (InvalidField e) {
            return Problems.badRequest(e.getMessage());
        } catch (InvalidCustom e) {
            return Problems.invalidFields(InvalidCustom.TITLE, e.errors);
        }
        // clones is a system type (ADR-29): never removed, made with the others if the tenant has none yet.
        LinkTypeEntity clones = linkTypes.find(original.tenantId(), LinkTypeDefaults.CLONES).orElseThrow();
        links.saveAndFlush(new IssueLinkEntity(clone.id(), original.id(), clones.code(), user.username(), now));
        String cloneKey = key(project, clone);
        String originalKey = key(project, original);
        events.publishEvent(new IssueChanged(clone.id(), project.id(), cloneKey, user.username(), now,
                List.of(new FieldChange("links", null, LinkTypes.relation(clones, true) + " " + originalKey))));
        events.publishEvent(new IssueChanged(original.id(), project.id(), originalKey, user.username(), now,
                List.of(new FieldChange("links", null, LinkTypes.relation(clones, false) + " " + cloneKey))));
        return ResponseEntity.status(HttpStatus.CREATED).body(view(project, clone, permissions));
    }

    /**
     * Moves the issue to another project of the tenant (ADR-27, Jira's «Move»): see {@link IssueMover}. With
     * {@code dryRun} nothing changes and the answer says what the move would drop and clear.
     */
    @ApiDoc(value = "Moves an issue to another project, with a new key; the old one keeps leading to it",
            answer = ProjectMoveAnswer.class, project = "odt.issue.move")
    @PostMapping("/api/issues/{issueKey}/move")
    @Transactional
    ResponseEntity<?> move(@PathVariable String issueKey, @RequestBody ProjectMoveRequest request) {
        Optional<Found> found = find(issueKey);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!permissions(found.get().project()).contains("odt.issue.browse")) {
            return Problems.forbidden(NOT_A_MEMBER);
        }
        return mover.move(found.get(), request, (project, issue) -> view(project, issue, permissions(project)));
    }

    /** Archives the issue (ADR-39): see {@link IssueArchiver}. */
    @ApiDoc(value = "Archives an issue: it leaves the default search until it is restored",
            answer = IssueView.class, project = "odt.issue.archive")
    @PostMapping("/api/issues/{issueKey}/archive")
    @Transactional
    ResponseEntity<?> archive(@PathVariable String issueKey, @RequestBody(required = false) ArchiveRequest request) {
        Optional<Found> found = find(issueKey);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        Set<String> permissions = permissions(found.get().project());
        if (!permissions.contains("odt.issue.browse")) {
            return Problems.forbidden(NOT_A_MEMBER);
        }
        return archiver.archive(found.get(), request, (project, issue) -> view(project, issue, permissions));
    }

    /** Restores an archived issue (ADR-39): see {@link IssueArchiver}. */
    @ApiDoc(value = "Restores an archived issue", answer = IssueView.class, project = "odt.issue.archive")
    @PostMapping("/api/issues/{issueKey}/restore")
    @Transactional
    ResponseEntity<?> restore(@PathVariable String issueKey, @RequestBody(required = false) ArchiveRequest request) {
        Optional<Found> found = find(issueKey);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        Set<String> permissions = permissions(found.get().project());
        if (!permissions.contains("odt.issue.browse")) {
            return Problems.forbidden(NOT_A_MEMBER);
        }
        return archiver.restore(found.get(), request, (project, issue) -> view(project, issue, permissions));
    }

    /** «CLONE - » and the summary, within the length of a summary. */
    static String cloneSummary(String summary) {
        String text = CLONE_PREFIX + summary;
        return text.length() <= MAX_SUMMARY ? text : text.substring(0, MAX_SUMMARY);
    }

    /**
     * A new issue of the project with the fields of the request, checked, in the initial status of its workflow; with
     * {@code template}, an issue without a description gets the template of its type (ADR-32). The security level
     * (ADR-34) is that of the request, of the parent for a subtask, or that of {@code original} for a clone, which has the
     * parent {@code before}, also when the user does not see it.
     */
    private IssueEntity newIssue(ProjectRef project, IssueRequest request, Set<String> permissions, boolean template,
                                 IssueEntity original, Parent before, Instant now)
            throws InvalidField, InvalidCustom, IssueLevels.NotAllowed {
        Fields fields = editor.fields(project, request, Fields.EMPTY);
        if (template) {
            fields = editor.withTemplate(project, fields);
        }
        Parent parent = editor.parent(project, null, fields.type(), request.parent(), before);
        String initial = workflows.initialStatus(project.id(), fields.type().value());
        editor.checkRequired(project, null, fields, initial, user.username(), permissions);
        UUID level;
        boolean asked = request.securityLevel() != null && !request.securityLevel().isBlank();
        if (fields.type() == IssueType.SUBTASK) {
            if (asked) {
                throw new InvalidField("A subtask has the security level of its parent");
            }
            level = levels.ofParent(parent.id());
        } else if (original != null) {
            level = original.securityLevelId();
        } else {
            level = asked ? levels.chosen(project, request.securityLevel(), permissions, user.username(),
                    fields.assignee()) : null;
        }
        IssueEntity issue = new IssueEntity(user.tenantId(), project.id(), projects.nextIssueNumber(project.id()),
                initial, user.username(), now);
        fields.applyTo(issue, now);
        issue.secureWith(level, now);
        if (parent.id() != null) {
            issue.parentTo(parent.id(), now);
        }
        issues.saveAndFlush(issue);
        watchers.watch(issue.id(), issue.reporter(), now);
        editor.watchAssignee(issue, now);
        editor.watchReviewer(issue, now);
        List<FieldChange> created = new ArrayList<>(Fields.of(issue).changesFrom(Fields.EMPTY, editor.durations(),
                editor::teamName));
        if (parent.key() != null) {
            created.add(new FieldChange("parent", null, parent.key()));
        }
        if (level != null) {
            created.add(new FieldChange("securityLevel", null, levels.name(level)));
        }
        events.publishEvent(new IssueCreated(issue.id(), project.id(), key(project, issue), user.username(), now,
                created));
        return issue;
    }

    @ApiDoc(value = "An issue", answer = IssueView.class, project = "odt.issue.browse")
    @GetMapping("/api/issues/{issueKey}")
    ResponseEntity<?> get(@PathVariable String issueKey) {
        Optional<Found> found = find(issueKey);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        Set<String> permissions = permissions(found.get().project());
        if (!permissions.contains("odt.issue.browse")) {
            return Problems.forbidden(NOT_A_MEMBER);
        }
        return ResponseEntity.ok(view(found.get().project(), found.get().issue(), permissions));
    }

    /** Changes the fields, from the version read with the issue, or 412 if someone saved it in the meantime. */
    @ApiDoc(value = "Changes the fields of an issue", answer = IssueView.class, project = "odt.issue.edit")
    @PutMapping("/api/issues/{issueKey}")
    @Transactional
    ResponseEntity<?> edit(@PathVariable String issueKey, @RequestBody IssueRequest request) {
        Optional<Found> found = find(issueKey);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        Set<String> permissions = permissions(found.get().project());
        if (!permissions.contains("odt.issue.edit")) {
            return Problems.forbidden(NOT_AN_EDITOR);
        }
        Optional<ResponseEntity<?>> refused = taken(found.get(), request.parent());
        if (refused.isPresent()) {
            return refused.get();
        }
        return save(found.get(), request, permissions, null,
                request.securityLevel() == null ? Optional.empty() : Optional.of(request.securityLevel()));
    }

    /**
     * Changes only the fields named in the body, from the version read with the issue, or 412 if someone saved it in
     * the meantime: the other fields keep their values, and the custom fields given leave the others as they are. The
     * checks are those of the full change. The reporter changes only here, with {@code odt.reporter.edit} (admin, as
     * in Jira), to a member of the project.
     */
    @ApiDoc(value = "Changes some fields of an issue", answer = IssueView.class, project = "odt.issue.edit")
    @PatchMapping("/api/issues/{issueKey}")
    @Transactional
    ResponseEntity<?> patch(@PathVariable String issueKey, @RequestBody IssuePatch body) {
        Optional<Found> found = find(issueKey);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        Set<String> permissions = permissions(found.get().project());
        if (!permissions.contains("odt.issue.edit")) {
            return Problems.forbidden(NOT_AN_EDITOR);
        }
        if (body.has("reporter") && !permissions.contains(REPORTER)) {
            return Problems.forbidden("Only an admin of the project changes the reporter");
        }
        // Before the checks of the body: an archived issue answers that it is, whatever is asked of it.
        Optional<ResponseEntity<?>> refused = taken(found.get(), body.has("parent") ? body.getParent() : null);
        if (refused.isPresent()) {
            return refused.get();
        }
        String reporter = null;
        if (body.has("reporter")) {
            reporter = blankToNull(body.getReporter());
            if (reporter == null) {
                return Problems.badRequest("The reporter is required");
            }
            if (access.role(found.get().project().id(), reporter).isEmpty()) {
                return Problems.badRequest("The reporter must be a member of the project");
            }
        }
        IssueRequest request;
        try {
            request = editor.patched(found.get().issue(), body);
        } catch (InvalidField e) {
            return Problems.badRequest(e.getMessage());
        }
        Optional<String> level = body.has("securityLevel")
                ? Optional.of(body.getSecurityLevel() == null ? "" : body.getSecurityLevel()) : Optional.empty();
        return save(found.get(), request, permissions, reporter, level);
    }

    /**
     * Locks the issue for a change of its fields, with the new parent it asks for in the same call, and reads both
     * again; or the answer that refuses the change (ADR-39).
     */
    private Optional<ResponseEntity<?>> taken(Found found, String parentAsked) {
        IssueEntity issue = found.issue();
        // The type may change, and the status with it.
        workflows.hold(found.project().id());
        Optional<IssueEntity> parent = editor.newParent(found.project(), issue, parentAsked);
        Set<UUID> now = archived.among(Lock.CHANGE,
                Stream.concat(Stream.of(issue), parent.stream()).map(IssueEntity::id).toList());
        if (now.contains(issue.id())) {
            return Optional.of(ArchivedIssues.refusal());
        }
        if (!archived.reread(issue)) {
            return Optional.of(Problems.notFound(NOT_FOUND));
        }
        return refusedParent(found.project(), parent);
    }

    /**
     * Reads again the new parent of an issue, its row locked, before anything is checked on it or taken from it; or the
     * answer that refuses it: 412 when it has left the project or is gone, 409 when it is archived, since it takes no
     * new child (ADR-39). One that the user does not see any more is refused with the others that are not there, by
     * {@link IssueEditor#parent}.
     */
    private Optional<ResponseEntity<?>> refusedParent(ProjectRef project, Optional<IssueEntity> parent) {
        if (parent.isEmpty()) {
            return Optional.empty();
        }
        if (!archived.reread(parent.get(), project.id())) {
            return Optional.of(Problems.changedMeanwhile());
        }
        return parent.get().archived() && finder.visible(project.id(), parent.get())
                ? Optional.of(Problems.conflict(PARENT_ARCHIVED)) : Optional.empty();
    }

    /**
     * Checks a change against the version read with the issue and saves it, with its changelog and its event; the issue
     * is {@link #taken}; a {@code reporter} not null is the new reporter, already checked.
     */
    private ResponseEntity<?> save(Found found, IssueRequest request, Set<String> permissions, String reporter,
                                   Optional<String> levelAsked) {
        ProjectRef project = found.project();
        IssueEntity issue = found.issue();
        IssueEditor.Edit edit;
        try {
            edit = editor.edit(project, issue, request, permissions);
        } catch (InvalidField e) {
            return Problems.badRequest(e.getMessage());
        } catch (InvalidCustom e) {
            return Problems.invalidFields(InvalidCustom.TITLE, e.errors);
        }
        if (request.version() == null || request.version() != issue.version()) {
            return Problems.changedMeanwhile();
        }
        // The security level (ADR-34): a subtask has that of its parent; another issue the one asked, or its own.
        UUID levelBefore = issue.securityLevelId();
        UUID level = levelBefore;
        // The level it has, asked again (a form sends every field), is no change and needs no permission.
        String current = levels.name(levelBefore);
        Optional<String> asked = levelAsked.filter(n -> n.isBlank() ? current != null : !n.strip().equalsIgnoreCase(current));
        try {
            if (edit.fields().type() == IssueType.SUBTASK) {
                if (asked.isPresent()) {
                    return Problems.badRequest("A subtask has the security level of its parent");
                }
                level = levels.ofParent(edit.parent().id());
            } else if (asked.isPresent()) {
                level = levels.chosen(project, asked.get().strip(), permissions,
                        reporter != null ? reporter : issue.reporter(), edit.fields().assignee());
            }
        } catch (InvalidField e) {
            return Problems.badRequest(e.getMessage());
        } catch (IssueLevels.NotAllowed e) {
            return Problems.forbidden(e.getMessage());
        }
        List<FieldChange> changes = new ArrayList<>(edit.changes());
        boolean newLevel = !Objects.equals(levelBefore, level);
        if (newLevel) {
            changes.add(new FieldChange("securityLevel", levels.name(levelBefore), levels.name(level)));
        }
        boolean newReporter = reporter != null && !reporter.equals(issue.reporter());
        if (newReporter) {
            changes.add(new FieldChange("reporter", issue.reporter(), reporter));
        }
        if (changes.isEmpty()) {
            return ResponseEntity.ok(view(project, issue, permissions));
        }
        Instant now = Instant.now();
        editor.apply(issue, edit, now);
        if (newReporter) {
            issue.reportedBy(reporter, now);
        }
        if (newLevel) {
            issue.secureWith(level, now);
        }
        try {
            issues.saveAndFlush(issue);
        } catch (ObjectOptimisticLockingFailureException e) {
            return Problems.changedMeanwhile();
        }
        editor.watch(issue, changes, now);
        events.publishEvent(new IssueChanged(issue.id(), project.id(), key(project, issue), user.username(), now, changes));
        if (newLevel) {
            for (IssueEntity child : levels.follow(issue, now)) {
                events.publishEvent(new IssueChanged(child.id(), project.id(), key(project, child), user.username(), now,
                        List.of(new FieldChange("securityLevel", levels.name(levelBefore), levels.name(level)))));
            }
        }
        return ResponseEntity.ok(view(project, issue, permissions));
    }

    @ApiDoc(value = "Deletes an issue", status = 204, project = "odt.issue.delete")
    @DeleteMapping("/api/issues/{issueKey}")
    @Transactional
    ResponseEntity<?> delete(@PathVariable String issueKey) {
        Optional<Found> found = find(issueKey);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!permissions(found.get().project()).contains("odt.issue.delete")) {
            return Problems.forbidden("Only an admin of the project deletes issues");
        }
        ProjectRef project = found.get().project();
        IssueEntity issue = found.get().issue();
        // An archived issue is deleted as another (ADR-39). The rows of the issue and of its children are taken before
        // the first change, in the order of the archive.
        archived.withChildren(issue.id());
        if (!archived.reread(issue)) {
            return Problems.notFound(NOT_FOUND);
        }
        // Moved while this waited: what the user may do was asked for the project it left.
        if (!issue.projectId().equals(project.id())) {
            return Problems.changedMeanwhile();
        }
        Instant now = Instant.now();
        String parentKey = key(project, issue);
        for (IssueEntity child : issues.findByParentIdOrderByNumber(issue.id())) {
            if (child.type() == IssueType.SUBTASK) {
                issues.delete(child);
                events.publishEvent(new IssueDeleted(child.id(), project.id(), key(project, child), user.username(), now));
            } else {
                child.parentTo(null, now);
                issues.save(child);
                events.publishEvent(new IssueChanged(child.id(), project.id(), key(project, child), user.username(), now,
                        List.of(new FieldChange("parent", parentKey, null))));
            }
        }
        issues.delete(issue);
        events.publishEvent(new IssueDeleted(issue.id(), project.id(), parentKey, user.username(), now));
        return ResponseEntity.noContent().build();
    }

    /**
     * The children of the issue (ADR-28): the subtasks of a story, task or bug, the issues of an epic, with how many
     * are in each category of status.
     */
    @ApiDoc(value = "The children of an issue: its subtasks, or the issues of an epic, with their progress",
            answer = Children.class, project = "odt.issue.browse")
    @GetMapping("/api/issues/{issueKey}/children")
    ResponseEntity<?> children(@PathVariable String issueKey) {
        Optional<Found> found = find(issueKey);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!permissions(found.get().project()).contains("odt.issue.browse")) {
            return Problems.forbidden(NOT_A_MEMBER);
        }
        ProjectRef project = found.get().project();
        IssueEntity issue = found.get().issue();
        Map<String, String> categories = categories(issue);
        Labels labels = labels(project.id());
        Map<String, Integer> progress = new LinkedHashMap<>();
        progress.put("todo", 0);
        progress.put("in_progress", 0);
        progress.put("done", 0);
        List<IssueEntity> all = issues.findByParentIdOrderByNumber(issue.id()).stream()
                .filter(finder.visibleIn(project.id())).toList();
        // An active issue leaves its archived children out and names them; an archived one shows all it holds (ADR-39).
        Predicate<IssueEntity> shown = c -> issue.archived() || !c.archived();
        List<ChildRow> rows = all.stream().filter(shown).map(c -> {
            String category = categories.getOrDefault(c.status(), "todo");
            progress.merge(category, 1, Integer::sum);
            return new ChildRow(key(project, c), c.type().value(), c.summary(), c.status(),
                    labels.status(project.id(), c.status()), category, c.priority().value(), c.assignee(), c.archived());
        }).toList();
        return ResponseEntity.ok(new Children(rows, progress, progress.get("done"), rows.size(), childType(issue),
                String.join(", ", rows.stream().map(ChildRow::key).toList()),
                String.join(", ", all.stream().filter(shown.negate()).map(c -> key(project, c)).toList())));
    }

    /**
     * The issues of the project that can be the parent of an issue of {@code type} (ADR-28): epics for a story, task or
     * bug, those for a subtask, none for an epic; whose key or summary has {@code q}, without {@code exclude} (the issue
     * itself), at most 20.
     */
    @ApiDoc(value = "The issues of a project that can be the parent of an issue of a type",
            answer = ParentCandidate.class, list = true, project = "odt.issue.browse", internal = true)
    @GetMapping("/api/projects/{key}/parents")
    ResponseEntity<?> parents(@PathVariable String key, @RequestParam(required = false) String type,
                              @RequestParam(required = false) String q, @RequestParam(required = false) String exclude) {
        Optional<ProjectRef> project = projects.find(key);
        if (project.isEmpty()) {
            return Problems.notFound("Project not found");
        }
        if (!permissions(project.get()).contains("odt.issue.browse")) {
            return Problems.forbidden(NOT_A_MEMBER);
        }
        IssueType child = type == null || type.isBlank() ? IssueType.TASK : IssueType.parse(type).orElse(null);
        if (child == null) {
            return Problems.badRequest("The type is one of " + String.join(", ", IssueType.names()));
        }
        String word = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        String skip = exclude == null ? "" : exclude.strip().toUpperCase(Locale.ROOT);
        List<ParentCandidate> rows = issues.findByProjectIdAndArchivedAtIsNullOrderByNumber(project.get().id(),
                        Limit.of(MAX_LIST)).stream()
                .filter(finder.visibleIn(project.get().id()))
                .filter(i -> i.type().level() == child.level() + 1)
                .filter(i -> !key(project.get(), i).equals(skip))
                .filter(i -> word.isEmpty() || key(project.get(), i).toLowerCase(Locale.ROOT).contains(word)
                        || i.summary().toLowerCase(Locale.ROOT).contains(word))
                .limit(MAX_SUGGESTED)
                .map(i -> new ParentCandidate(key(project.get(), i), key(project.get(), i) + " " + i.summary()))
                .toList();
        return ResponseEntity.ok(rows);
    }

    /** The type a new child of the issue takes: a task under an epic, a subtask under the others, none under a subtask. */
    static String childType(IssueEntity issue) {
        return switch (issue.type()) {
            case EPIC -> IssueType.TASK.value();
            case SUBTASK -> null;
            default -> IssueType.SUBTASK.value();
        };
    }

    /** The custom fields of the issue for {@code fieldsFrom}, required as their rules say for the issue as it is. */
    @ApiDoc(value = "The custom fields of an issue, as the fields of a form",
            answer = CustomFields.FieldRow.class, list = true, project = "odt.issue.browse", internal = true)
    @GetMapping("/api/issues/{issueKey}/fields")
    ResponseEntity<?> customFields(@PathVariable String issueKey) {
        Optional<Found> found = find(issueKey);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        Set<String> permissions = permissions(found.get().project());
        if (!permissions.contains("odt.issue.browse")) {
            return Problems.forbidden(NOT_A_MEMBER);
        }
        UUID projectId = found.get().project().id();
        return ResponseEntity.ok(layouts.order(projectId, found.get().issue().type(),
                customFields.rows(projectId, guardInput(found.get()), userInput(), permissions)));
    }

    /** The transitions that can run now on the issue, for the user (empty without {@code odt.issue.transition}). */
    @ApiDoc(value = "The transitions the user may take from the status of an issue",
            answer = TransitionView.class, list = true, project = "odt.issue.browse")
    @GetMapping("/api/issues/{issueKey}/transitions")
    ResponseEntity<?> transitions(@PathVariable String issueKey) {
        Optional<Found> found = find(issueKey);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        Set<String> permissions = permissions(found.get().project());
        if (!permissions.contains("odt.issue.browse")) {
            return Problems.forbidden(NOT_A_MEMBER);
        }
        IssueEntity issue = found.get().issue();
        if (issue.archived()) {
            return ResponseEntity.ok(List.of());
        }
        Map<String, String> categories = categories(issue);
        Labels labels = labels(issue.projectId());
        return ResponseEntity.ok(workflows.available(issue.projectId(), issue.type().value(), issue.status(),
                guardInput(found.get()), userInput(), permissions).stream()
                .map(t -> new TransitionView(t.code(), t.name(), labels.transition(t.code(), t.name()), t.to(),
                        labels.status(issue.projectId(), t.to()), categories.get(t.to()), issue.version())).toList());
    }

    /** The workflow the issue follows (the one its scheme gives to its type), to draw it; 404 in a project without one. */
    @ApiDoc(value = "The workflow an issue follows, with its statuses and transitions",
            answer = IssueWorkflow.class, project = "odt.issue.browse")
    @GetMapping("/api/issues/{issueKey}/workflow")
    ResponseEntity<?> workflow(@PathVariable String issueKey) {
        Optional<Found> found = find(issueKey);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        if (!permissions(found.get().project()).contains("odt.issue.browse")) {
            return Problems.forbidden(NOT_A_MEMBER);
        }
        IssueEntity issue = found.get().issue();
        UUID projectId = issue.projectId();
        Labels labels = labels(projectId);
        return workflows.graph(projectId, issue.type().value())
                .<ResponseEntity<?>>map(g -> ResponseEntity.ok(new IssueWorkflow(g.name(), issue.status(),
                        labels.status(projectId, issue.status()), categories(issue).get(issue.status()),
                        g.statuses().stream().map(s -> new IssueWorkflowStatus(s.code(),
                                labels.statusName(projectId, s.code()), labels.status(projectId, s.code()),
                                s.category())).toList(),
                        g.transitions().stream().map(t -> new IssueWorkflowTransition(t.code(), t.name(),
                                labels.transition(t.code(), t.name()), t.from(), t.to())).toList())))
                .orElseGet(() -> Problems.notFound("The project of the issue has no workflow"));
    }

    /** What to show for the statuses and transitions of the project, in the language of the request (ADR-38). */
    private Labels labels(UUID projectId) {
        return workflows.labels(List.of(projectId), LocaleContextHolder.getLocale());
    }

    /** The category of each status of the project, by code (a code has one category in a project). */
    private Map<String, String> categories(IssueEntity issue) {
        Map<String, String> categories = new HashMap<>();
        workflows.statuses(issue.projectId()).forEach(s -> categories.put(s.code(), s.category()));
        return categories;
    }

    /** Runs a transition, from the version read with the issue: 409 when it cannot run now, 412 if the issue changed. */
    @ApiDoc(value = "Takes a transition of the workflow", answer = IssueView.class, project = "odt.issue.transition")
    @PostMapping("/api/issues/{issueKey}/transitions")
    @Transactional
    ResponseEntity<?> transition(@PathVariable String issueKey, @RequestBody TransitionRequest request) {
        Optional<Found> found = find(issueKey);
        if (found.isEmpty()) {
            return Problems.notFound(NOT_FOUND);
        }
        ProjectRef project = found.get().project();
        IssueEntity issue = found.get().issue();
        Set<String> permissions = permissions(project);
        if (!permissions.contains("odt.issue.browse")) {
            return Problems.forbidden(NOT_A_MEMBER);
        }
        workflows.hold(project.id());
        // Read again once its row is locked: the decision and the version are those of now.
        boolean readOnly = !archived.among(Lock.CHANGE, List.of(issue.id())).isEmpty();
        if (!archived.reread(issue)) {
            return Problems.notFound(NOT_FOUND);
        }
        Decision decision = workflows.decide(issue.projectId(), issue.type().value(),
                request.transition() == null ? "" : request.transition(), issue.status(), guardInput(found.get()),
                userInput(), permissions);
        // Who may not take it is told first; then an archived issue takes none.
        if (readOnly && decision.outcome() != Decision.Outcome.NOT_PERMITTED) {
            return ArchivedIssues.refusal();
        }
        switch (decision.outcome()) {
            case UNKNOWN -> {
                return Problems.badRequest("No transition with this name in the workflow of the project");
            }
            case NOT_PERMITTED -> {
                return Problems.forbidden("Only a developer or an admin of the project moves issues");
            }
            case NOT_FROM_HERE -> {
                return Problems.conflict("The transition does not start from the status of the issue");
            }
            case GUARD_FALSE -> {
                return Problems.conflict("The conditions of the transition are not met");
            }
            case ALLOWED -> {
                // Below.
            }
        }
        if (request.version() == null || request.version() != issue.version()) {
            return Problems.changedMeanwhile();
        }
        String from = issue.status();
        Instant now = Instant.now();
        issue.moveTo(decision.transition().to(), now);
        try {
            issues.saveAndFlush(issue);
        } catch (ObjectOptimisticLockingFailureException e) {
            return Problems.changedMeanwhile();
        }
        events.publishEvent(new IssueChanged(issue.id(), project.id(), key(project, issue), user.username(), now,
                List.of(new FieldChange("status", from, issue.status()))));
        return ResponseEntity.ok(view(project, issue, permissions));
    }

    /** Past its due date and not done (ADR-19): the day is in the zone of the reports. */
    static boolean overdue(LocalDate dueOn, String category, LocalDate today) {
        return dueOn != null && dueOn.isBefore(today) && !"done".equals(category);
    }

    /** The issue as the guards see it ({@code issue.assignee}, {@code issue.custom.customer}…). */
    static Map<String, Object> guardInput(Found found) {
        IssueEntity i = found.issue();
        return IssueEditor.conditionInput(found.project(), key(found.project(), i), Fields.of(i), i.status(), i.reporter());
    }

    private Map<String, Object> userInput() {
        return userInput(user);
    }

    /** The user as the conditions see it ({@code user.username}, {@code user.roles}). */
    static Map<String, Object> userInput(CurrentUser user) {
        return Map.of("username", user.username(), "roles", List.copyOf(user.session().roles()));
    }

    private Optional<Found> find(String issueKey) {
        return finder.findEntity(issueKey);
    }

    private Set<String> permissions(ProjectRef project) {
        return access.permissions(project.id(), user.username());
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }

    static String key(ProjectRef project, IssueEntity issue) {
        return project.key() + "-" + issue.number();
    }

    private IssueView view(ProjectRef project, IssueEntity i, Set<String> permissions) {
        Optional<IssueEntity> above = i.parentId() == null ? Optional.empty() : issues.findById(i.parentId());
        // A subtask comes back only under a parent that is not archived (ADR-39).
        boolean held = i.type() == IssueType.SUBTASK && above.map(IssueEntity::archived).orElse(false);
        // An archived issue is read-only (ADR-39): it is only deleted, cloned, restored and watched.
        boolean active = !i.archived();
        Map<String, Boolean> perm = Map.ofEntries(
                Map.entry("edit", active && permissions.contains("odt.issue.edit")),
                Map.entry("delete", permissions.contains("odt.issue.delete")),
                Map.entry("transition", active && permissions.contains("odt.issue.transition")),
                Map.entry("comment", active && permissions.contains("odt.issue.comment")),
                Map.entry("attach", active && permissions.contains("odt.issue.attach")),
                Map.entry("clone", permissions.contains("odt.issue.create")),
                Map.entry("move", active && permissions.contains(IssueMover.MOVE)),
                Map.entry("archive", active && permissions.contains(IssueArchiver.ARCHIVE)),
                Map.entry("restore", !active && permissions.contains(IssueArchiver.ARCHIVE) && !held),
                Map.entry("reporter", active && permissions.contains("odt.issue.edit") && permissions.contains(REPORTER)),
                Map.entry("vote", active && !user.username().equals(i.reporter())
                        && !FlagAndVoteController.done(workflows, i)),
                Map.entry("child", active && permissions.contains("odt.issue.create") && i.type() != IssueType.SUBTASK),
                Map.entry("worklog", active && permissions.contains("odt.worklog.add")),
                Map.entry("secure", active && permissions.contains(IssueLevels.SECURE) && i.type() != IssueType.SUBTASK),
                // Who watches is not part of the issue: its editors add and remove the others, archived or not.
                Map.entry("watchers", permissions.contains("odt.issue.edit")));
        Labels labels = labels(project.id());
        ParentView parent = above.filter(p -> finder.visible(project.id(), p))
                .map(p -> new ParentView(key(project, p), p.summary(), p.type().value(), p.status(),
                        labels.status(project.id(), p.status()), p.archived())).orElse(null);
        return new IssueView(key(project, i), project.key(), i.number(), i.type().value(), i.summary(), i.description(),
                i.status(), labels.status(project.id(), i.status()), i.priority().value(), i.assignee(), i.reporter(), i.dueOn(), i.startOn(), i.reviewer(), i.labels(), i.custom(),
                i.createdAt(), i.updatedAt(), i.version(), watchers.existsByIssueIdAndUsername(i.id(), user.username()),
                i.flagged(), i.archived(), i.archivedAt(), i.archivedBy(), !active && held,
                votes.countByIssueId(i.id()),
                votes.existsByIssueIdAndUsername(i.id(), user.username()), parent,
                parent == null ? null : parent.key(), editor.durations(i.originalEstimate()), i.originalEstimate(),
                editor.durations(i.remainingEstimate()), i.remainingEstimate(), editor.durations(i.timeSpent()), i.timeSpent(),
                editor.teamName(i.teamId()), levels.name(i.securityLevelId()),
                layoutView(layouts.of(project.id(), i.type())), perm);
    }

    private static LayoutView layoutView(FieldLayouts.Layout layout) {
        return new LayoutView(layout.hidden(), layout.required(), layout.template());
    }
}
