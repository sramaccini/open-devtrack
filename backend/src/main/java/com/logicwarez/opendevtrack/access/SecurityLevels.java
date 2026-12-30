/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.access;

import com.logicwarez.opendevtrack.access.SecurityLevelMemberEntity.Kind;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The security levels of the projects (ADR-34). A level lists its members, one per line: {@code role:developer} (that
 * project role and those above it, held by the user or through a group), {@code group:<name>}, {@code user:<name>},
 * {@code reporter} and {@code assignee} (of each issue). An issue with a level is seen only by its members, whatever
 * else they may do in the project: an admin who is not in the level does not see it either.
 */
@Service
@Transactional(readOnly = true)
public class SecurityLevels {

    public static final int MAX_LEVELS = 20;
    private static final int MAX_NAME = 60;
    private static final int MAX_DESCRIPTION = 500;
    private static final int MAX_MEMBERS = 50;

    private final SecurityLevelRepository levels;
    private final SecurityLevelMemberRepository members;
    private final GroupRepository groups;
    private final GroupMemberRepository groupMembers;
    private final ProjectAccess access;
    private final ObjectProvider<Usage> usage;

    SecurityLevels(SecurityLevelRepository levels, SecurityLevelMemberRepository members, GroupRepository groups,
                   GroupMemberRepository groupMembers, ProjectAccess access, ObjectProvider<Usage> usage) {
        this.levels = levels;
        this.members = members;
        this.groups = groups;
        this.groupMembers = groupMembers;
        this.access = access;
        this.usage = usage;
    }

    /** How many issues have a level: the module {@code issue} answers, so that a level in use is not deleted. */
    public interface Usage {
        long issuesWith(UUID levelId);
    }

    /** A level as its admins see it: the members as lines of text, groups by their name. */
    public record Level(UUID id, String name, String description, List<String> members, long version) {
    }

    /** Why a level cannot be saved. */
    public static final class InvalidLevel extends Exception {
        public InvalidLevel(String message) {
            super(message);
        }
    }

    /**
     * The levels a user belongs to: {@code always} those that name them (by role, group or name), and those that
     * name the reporter or the assignee, which they belong to on the issues where they are that.
     */
    public record Reach(Set<UUID> always, Set<UUID> asReporter, Set<UUID> asAssignee) {

        public static final Reach NONE = new Reach(Set.of(), Set.of(), Set.of());

        /** Whether the user sees an issue with this level ({@code null}: no level, everyone of the project). */
        public boolean sees(UUID levelId, String reporter, String assignee, String username) {
            return levelId == null || always.contains(levelId)
                    || asReporter.contains(levelId) && username.equals(reporter)
                    || asAssignee.contains(levelId) && username.equals(assignee);
        }
    }

    public List<Level> of(UUID projectId) {
        List<SecurityLevelEntity> found = levels.findByProjectIdOrderByPositionAscNameAsc(projectId);
        if (found.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<SecurityLevelMemberEntity>> byLevel = members.findByLevelIdIn(
                found.stream().map(SecurityLevelEntity::id).toList()).stream()
                .collect(Collectors.groupingBy(SecurityLevelMemberEntity::levelId));
        Set<UUID> groupIds = byLevel.values().stream().flatMap(List::stream).filter(m -> m.kind() == Kind.GROUP)
                .map(m -> UUID.fromString(m.value())).collect(Collectors.toSet());
        Map<UUID, String> groupNames = groupIds.isEmpty() ? Map.of() : groups.findByIdIn(groupIds).stream()
                .collect(Collectors.toMap(GroupEntity::id, GroupEntity::name));
        return found.stream().map(l -> new Level(l.id(), l.name(), l.description(),
                byLevel.getOrDefault(l.id(), List.of()).stream().map(m -> line(m, groupNames)).sorted().toList(),
                l.version())).toList();
    }

    /** The names of the levels of these projects, by their identifier, in their order: read at once, for the search. */
    public Map<UUID, String> namesIn(Collection<UUID> projectIds) {
        Map<UUID, String> names = new LinkedHashMap<>();
        if (!projectIds.isEmpty()) {
            levels.findByProjectIdInOrderByPositionAscNameAsc(projectIds).forEach(l -> names.put(l.id(), l.name()));
        }
        return names;
    }

    /** The level of the project with this name, in any case. */
    public Optional<Level> named(UUID projectId, String name) {
        String wanted = name == null ? "" : name.strip();
        return of(projectId).stream().filter(l -> l.name().equalsIgnoreCase(wanted)).findFirst();
    }

    public Optional<Level> byId(UUID projectId, UUID id) {
        return of(projectId).stream().filter(l -> l.id().equals(id)).findFirst();
    }

    /** The names of some levels, by their identifier; a level gone is not there. */
    public Map<UUID, String> names(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return levels.findAllById(ids).stream().collect(Collectors.toMap(SecurityLevelEntity::id,
                SecurityLevelEntity::name));
    }

    /** The levels of the projects that the user belongs to. Works without a session, for the notifications. */
    public Reach reach(Collection<UUID> projectIds, String username) {
        if (projectIds.isEmpty()) {
            return Reach.NONE;
        }
        // The search asks for every project of the user: one query, and no entity for each level.
        List<SecurityLevelMemberRepository.InProject> all = members.findByProjectIdIn(projectIds);
        if (all.isEmpty()) {
            return Reach.NONE;
        }
        Map<UUID, ProjectRole> roles = access.roles(all.stream().map(SecurityLevelMemberRepository.InProject::projectId)
                .distinct().toList(), username);
        Set<String> mine = groupMembers.findByUsername(username).stream().map(g -> g.groupId().toString())
                .collect(Collectors.toSet());
        Set<UUID> always = new HashSet<>();
        Set<UUID> asReporter = new HashSet<>();
        Set<UUID> asAssignee = new HashSet<>();
        for (SecurityLevelMemberRepository.InProject m : all) {
            ProjectRole role = roles.get(m.projectId());
            switch (m.kind()) {
                case ROLE -> {
                    Optional<ProjectRole> named = ProjectRole.parse(m.value());
                    if (role != null && named.isPresent() && role.ordinal() >= named.get().ordinal()) {
                        always.add(m.levelId());
                    }
                }
                case GROUP -> {
                    if (mine.contains(m.value())) {
                        always.add(m.levelId());
                    }
                }
                case USER -> {
                    if (m.value().equals(username)) {
                        always.add(m.levelId());
                    }
                }
                case REPORTER -> asReporter.add(m.levelId());
                case ASSIGNEE -> asAssignee.add(m.levelId());
            }
        }
        return new Reach(Set.copyOf(always), Set.copyOf(asReporter), Set.copyOf(asAssignee));
    }

    public Reach reach(UUID projectId, String username) {
        return reach(List.of(projectId), username);
    }

    /** Whether the user sees an issue of the project with this level and these people; no level: yes. */
    public boolean sees(UUID projectId, UUID levelId, String reporter, String assignee, String username) {
        return levelId == null || reach(projectId, username).sees(levelId, reporter, assignee, username);
    }

    /** A new level, last of the project; {@code tenantId} to find the groups by name. */
    @Transactional
    public Level create(UUID projectId, String tenantId, String name, String description, String memberLines)
            throws InvalidLevel {
        long count = levels.countByProjectId(projectId);
        if (count >= MAX_LEVELS) {
            throw new InvalidLevel("At most " + MAX_LEVELS + " security levels per project");
        }
        String checked = checkedName(projectId, null, name);
        String text = checkedDescription(description);
        List<SecurityLevelMemberEntity.Key> parsed = parse(tenantId, memberLines);
        SecurityLevelEntity level = new SecurityLevelEntity(projectId, (int) count);
        level.edit(checked, text);
        levels.saveAndFlush(level);
        members.saveAll(parsed.stream().map(k -> new SecurityLevelMemberEntity(level.id(), k.kind(), k.value()))
                .toList());
        members.flush();
        return byId(projectId, level.id()).orElseThrow();
    }

    /** A level changed from the version read; empty when it is not a level of the project. */
    @Transactional
    public Optional<Level> edit(UUID projectId, UUID id, String tenantId, String name, String description,
                                String memberLines, long version) throws InvalidLevel {
        Optional<SecurityLevelEntity> found = levels.findById(id).filter(l -> l.projectId().equals(projectId));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        SecurityLevelEntity level = found.get();
        if (level.version() != version) {
            throw new ObjectOptimisticLockingFailureException(SecurityLevelEntity.class, id);
        }
        String checked = checkedName(projectId, id, name);
        String text = checkedDescription(description);
        List<SecurityLevelMemberEntity.Key> parsed = parse(tenantId, memberLines);
        level.edit(checked, text);
        levels.saveAndFlush(level);
        members.deleteByLevel(id);
        members.saveAll(parsed.stream().map(k -> new SecurityLevelMemberEntity(id, k.kind(), k.value())).toList());
        members.flush();
        return byId(projectId, id);
    }

    /** Deletes a level that no issue has; false when issues still have it. */
    @Transactional
    public boolean delete(UUID projectId, UUID id) {
        Optional<SecurityLevelEntity> found = levels.findById(id).filter(l -> l.projectId().equals(projectId));
        if (found.isEmpty()) {
            return true;
        }
        if (usage.stream().anyMatch(u -> u.issuesWith(id) > 0)) {
            return false;
        }
        levels.delete(found.get());
        return true;
    }

    private String checkedName(UUID projectId, UUID id, String name) throws InvalidLevel {
        String n = name == null ? "" : name.strip();
        if (n.isEmpty() || n.length() > MAX_NAME) {
            throw new InvalidLevel("The name is required, at most " + MAX_NAME + " characters");
        }
        boolean taken = levels.findByProjectIdOrderByPositionAscNameAsc(projectId).stream()
                .anyMatch(l -> !l.id().equals(id) && l.name().equalsIgnoreCase(n));
        if (taken) {
            throw new InvalidLevel("The project already has a level with this name");
        }
        return n;
    }

    private static String checkedDescription(String description) throws InvalidLevel {
        String d = description == null || description.isBlank() ? null : description.strip();
        if (d != null && d.length() > MAX_DESCRIPTION) {
            throw new InvalidLevel("The description is at most " + MAX_DESCRIPTION + " characters");
        }
        return d;
    }

    /** The members of a level, one per line; at least one. The level of the keys is filled in by the caller. */
    private List<SecurityLevelMemberEntity.Key> parse(String tenantId, String lines) throws InvalidLevel {
        Set<SecurityLevelMemberEntity.Key> keys = new LinkedHashSet<>();
        Map<String, UUID> groupIds = new HashMap<>();
        if (lines != null) {
            for (String raw : lines.split("\\R")) {
                String line = raw.strip();
                if (line.isEmpty()) {
                    continue;
                }
                int colon = line.indexOf(':');
                String kind = (colon < 0 ? line : line.substring(0, colon)).strip().toLowerCase(Locale.ROOT);
                String value = colon < 0 ? "" : line.substring(colon + 1).strip();
                keys.add(member(tenantId, kind, value, groupIds));
            }
        }
        if (keys.isEmpty()) {
            throw new InvalidLevel("A level has at least one member");
        }
        if (keys.size() > MAX_MEMBERS) {
            throw new InvalidLevel("At most " + MAX_MEMBERS + " members per level");
        }
        return new ArrayList<>(keys);
    }

    private SecurityLevelMemberEntity.Key member(String tenantId, String kind, String value, Map<String, UUID> groupIds)
            throws InvalidLevel {
        switch (kind) {
            case "reporter", "assignee" -> {
                if (!value.isEmpty()) {
                    throw new InvalidLevel("reporter and assignee take no value");
                }
                return new SecurityLevelMemberEntity.Key(null, kind.equals("reporter") ? Kind.REPORTER : Kind.ASSIGNEE,
                        "");
            }
            case "role" -> {
                ProjectRole role = ProjectRole.parse(value.toLowerCase(Locale.ROOT)).orElseThrow(
                        () -> new InvalidLevel("A role is one of " + String.join(", ", ProjectRole.names())));
                return new SecurityLevelMemberEntity.Key(null, Kind.ROLE, role.value());
            }
            case "group" -> {
                if (groupIds.isEmpty()) {
                    groups.findByTenantIdOrderByNameAsc(tenantId)
                            .forEach(g -> groupIds.put(g.name().toLowerCase(Locale.ROOT), g.id()));
                }
                UUID group = groupIds.get(value.toLowerCase(Locale.ROOT));
                if (group == null) {
                    throw new InvalidLevel("No group " + value + " in the workspace");
                }
                return new SecurityLevelMemberEntity.Key(null, Kind.GROUP, group.toString());
            }
            case "user" -> {
                if (value.isEmpty() || value.length() > 150) {
                    throw new InvalidLevel("A user is named after user:");
                }
                return new SecurityLevelMemberEntity.Key(null, Kind.USER, value);
            }
            default -> throw new InvalidLevel("A member is role:<role>, group:<name>, user:<name>, reporter or "
                    + "assignee, one per line");
        }
    }

    private static String line(SecurityLevelMemberEntity m, Map<UUID, String> groupNames) {
        return switch (m.kind()) {
            case ROLE -> "role:" + m.value();
            case GROUP -> "group:" + groupNames.getOrDefault(UUID.fromString(m.value()), m.value());
            case USER -> "user:" + m.value();
            case REPORTER -> "reporter";
            case ASSIGNEE -> "assignee";
        };
    }
}
