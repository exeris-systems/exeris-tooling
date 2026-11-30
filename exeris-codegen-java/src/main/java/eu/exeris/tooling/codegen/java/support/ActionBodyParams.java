package eu.exeris.tooling.codegen.java.support;

import eu.exeris.sdk.sourcemodel.ast.ActionParamMetadata;

import java.util.Set;

/**
 * Which body parameters of an action a handler can refuse as missing.
 *
 * <p>The handler, the OpenAPI request schema and the contract tests answer "is this parameter
 * required" from this one rule, so the published {@code required} list and the 400 the handler
 * answers cannot disagree.
 */
public final class ActionBodyParams {

    private static final Set<String> PRIMITIVES = Set.of(
            "boolean", "byte", "short", "int", "long", "char", "float", "double");

    private ActionBodyParams() {}

    /**
     * Whether a request that omits this body parameter is refused. The parameter is required, it
     * declares no default that stands in for the omitted value, and its type is a reference type:
     * a primitive component reads an omitted value as its zero value, which a caller could have
     * sent, so absence is not observable there.
     *
     * @param p a body-bound action parameter
     * @return {@code true} when a missing value is answered as the caller's fault
     */
    public static boolean refusedWhenMissing(ActionParamMetadata p) {
        boolean defaulted = p.defaultValue() != null && !p.defaultValue().isBlank();
        return p.required() && !defaulted && !PRIMITIVES.contains(p.type());
    }
}
