/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package com.logicwarez.opendevtrack.shared;

import dev.cel.bundle.Cel;
import dev.cel.bundle.CelFactory;
import dev.cel.common.CelFunctionDecl;
import dev.cel.common.CelOptions;
import dev.cel.common.CelOverloadDecl;
import dev.cel.common.CelValidationException;
import dev.cel.common.CelValidationResult;
import dev.cel.common.types.MapType;
import dev.cel.common.types.SimpleType;
import dev.cel.parser.CelStandardMacro;
import dev.cel.runtime.CelEvaluationException;
import dev.cel.runtime.CelFunctionBinding;
import dev.cel.runtime.CelLateFunctionBindings;
import dev.cel.runtime.CelRuntime.Program;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The CEL conditions of OpenDevTrack: the guards of the transitions (ADR-10) and the {@code required_if} of the custom
 * fields (ADR-11), with the variables {@code issue} and {@code user} (maps) and the function {@code can(permission)} on
 * the project permissions of the user, as in the expressions of the screens. CEL has no I/O and always ends; the macros
 * over lists ({@code exists}, {@code all}…) are bounded by {@link #MAX_ITERATIONS}. A condition that fails to evaluate
 * (for example a field that is not there) or that is not a boolean (the fields of the maps are {@code dyn}, so
 * {@code issue.summary} compiles) is false.
 *
 * <p>The conditions of the automation rules (ADR-33) have their own variables: {@code issue}, {@code change} and
 * {@code comment} (maps, empty when the trigger has none) and {@code actor} (who made the change), with the same
 * limits.
 */
@Component
public class Conditions {

    public static final int MAX_ITERATIONS = 1_000;
    private static final int MAX_LENGTH = 1_000;
    private static final String CAN = "can_string";
    private static final Logger LOG = LoggerFactory.getLogger(Conditions.class);

    private final Cel cel = CelFactory.standardCelBuilder()
            .setOptions(CelOptions.current().comprehensionMaxIterations(MAX_ITERATIONS).build())
            .setStandardMacros(CelStandardMacro.STANDARD_MACROS)
            .addVar("issue", MapType.create(SimpleType.STRING, SimpleType.DYN))
            .addVar("user", MapType.create(SimpleType.STRING, SimpleType.DYN))
            .addFunctionDeclarations(CelFunctionDecl.newFunctionDeclaration("can",
                    CelOverloadDecl.newGlobalOverload(CAN, SimpleType.BOOL, SimpleType.STRING)))
            .setResultType(SimpleType.BOOL)
            .build();

    private final Cel rules = CelFactory.standardCelBuilder()
            .setOptions(CelOptions.current().comprehensionMaxIterations(MAX_ITERATIONS).build())
            .setStandardMacros(CelStandardMacro.STANDARD_MACROS)
            .addVar("issue", MapType.create(SimpleType.STRING, SimpleType.DYN))
            .addVar("change", MapType.create(SimpleType.STRING, SimpleType.DYN))
            .addVar("comment", MapType.create(SimpleType.STRING, SimpleType.DYN))
            .addVar("actor", SimpleType.STRING)
            .setResultType(SimpleType.BOOL)
            .build();

    private final Map<String, Program> rulePrograms = new ConcurrentHashMap<>();

    /** Compiled once per expression; the expressions are few (those of the workflows and fields of the projects). */
    private final Map<String, Program> programs = new ConcurrentHashMap<>();

    /** Why the expression cannot be a condition, with the position of the error; empty if it can. */
    public Optional<String> check(String expression) {
        if (expression.length() > MAX_LENGTH) {
            return Optional.of("A condition is at most " + MAX_LENGTH + " characters");
        }
        CelValidationResult result = cel.compile(expression);
        return result.hasError() ? Optional.of(result.getErrorString()) : Optional.empty();
    }

    /** True for an empty condition; the values of {@code issue} and {@code user} may be null. */
    public boolean allows(String expression, Map<String, ?> issue, Map<String, ?> user, Set<String> permissions) {
        if (expression == null || expression.isBlank()) {
            return true;
        }
        try {
            Object result = programs.computeIfAbsent(expression, this::program).eval(
                    Map.of("issue", celValue(issue), "user", celValue(user)),
                    CelLateFunctionBindings.from(CelFunctionBinding.from(CAN, String.class, permissions::contains)));
            return Boolean.TRUE.equals(result);
        } catch (CelEvaluationException e) {
            LOG.debug("Condition {} false: {}", expression, e.getMessage());
            return false;
        } catch (IllegalStateException e) {
            LOG.warn(e.getMessage());
            return false;
        }
    }

    /** Why the expression cannot be the condition of a rule (ADR-33), with the position of the error; empty if it can. */
    public Optional<String> checkRule(String expression) {
        if (expression.length() > MAX_LENGTH) {
            return Optional.of("A condition is at most " + MAX_LENGTH + " characters");
        }
        CelValidationResult result = rules.compile(expression);
        return result.hasError() ? Optional.of(result.getErrorString()) : Optional.empty();
    }

    /**
     * Whether the condition of a rule holds: true for an empty one, false for one that fails to evaluate. The maps may
     * be empty, never null.
     */
    public boolean rule(String expression, Map<String, ?> issue, Map<String, ?> change, Map<String, ?> comment,
                        String actor) {
        if (expression == null || expression.isBlank()) {
            return true;
        }
        try {
            Program program = rulePrograms.computeIfAbsent(expression, e -> {
                try {
                    return rules.createProgram(rules.compile(e).getAst());
                } catch (CelValidationException | CelEvaluationException x) {
                    throw new IllegalStateException("Invalid condition " + e + ": " + x.getMessage(), x);
                }
            });
            Object result = program.eval(Map.of("issue", celValue(issue), "change", celValue(change),
                    "comment", celValue(comment), "actor", actor));
            return Boolean.TRUE.equals(result);
        } catch (CelEvaluationException e) {
            LOG.debug("Condition {} false: {}", expression, e.getMessage());
            return false;
        } catch (IllegalStateException e) {
            LOG.warn(e.getMessage());
            return false;
        }
    }

    /**
     * A value as CEL takes it: its integers are {@code long} and its decimals {@code double}, while values read from
     * JSON (the custom fields) come as {@code Integer} or {@code BigDecimal}, which CEL would not compare.
     */
    private static Object celValue(Object value) {
        return switch (value) {
            case Map<?, ?> map -> {
                Map<Object, Object> copy = new HashMap<>();
                map.forEach((k, v) -> copy.put(k, celValue(v)));
                yield copy;
            }
            case List<?> list -> list.stream().map(Conditions::celValue).toList();
            case Integer i -> i.longValue();
            case Short s -> s.longValue();
            case Byte b -> b.longValue();
            case Float f -> f.doubleValue();
            case BigInteger i -> i.longValue();
            case BigDecimal d -> d.doubleValue();
            case null, default -> value;
        };
    }

    private Program program(String expression) {
        try {
            return cel.createProgram(cel.compile(expression).getAst());
        } catch (CelValidationException | CelEvaluationException e) {
            // Saved conditions are checked first: this is one written in the database by hand.
            throw new IllegalStateException("Invalid condition " + expression + ": " + e.getMessage(), e);
        }
    }
}
