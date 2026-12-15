package eu.exeris.tooling.codegen.core.capability;

import eu.exeris.sdk.sourcemodel.ast.CapabilityModuleMetadata;
import eu.exeris.sdk.sourcemodel.ast.ProvidesMetadata;
import eu.exeris.sdk.sourcemodel.ast.RequiresMetadata;
import eu.exeris.tooling.diagnostics.DiagnosticId;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * The resolved capability composition graph — a <b>build-time, platform-side</b>
 * artifact. Nodes are {@code @CapabilityModule} classes; an edge {@code A → B} means
 * module A {@code @Requires} a service that module B {@code @Provides}.
 *
 * <p>This is deliberately <em>not</em> a kernel concern: {@code @Provides}/{@code @Requires}
 * model platform composition / SKU / mesh, and the dependency direction is platform → kernel,
 * never the reverse. The graph is resolved and validated here, at build time, and serialized to
 * {@code cap-manifest.json} as the platform registry input (feeds the cross-app mesh contract,
 * roadmap T12). No runtime wiring into the kernel is emitted or implied.
 *
 * <p>{@link #build(List)} resolves every {@code @Requires} against the providers, then fails the
 * build (via {@link CapabilityGraphException}) on any unsatisfied non-optional requirement, version
 * mismatch, or dependency cycle. An unsatisfied <em>optional</em> requirement is a warning, not an
 * error. A {@code @Requires} on a type of the kernel SPI namespace ({@link KernelTypeCatalog#NAMESPACE})
 * is a kernel requirement: the kernel the build pins satisfies it, no capability's {@code @Provides}
 * does, and it is checked against a {@link KernelTypeCatalog} rather than against the providers.
 * Output is fully deterministic (all collections sorted) so the manifest is byte-stable.
 *
 * @param schemaVersion the manifest schema version, {@link #SCHEMA_VERSION} for a built graph
 * @param stamp         the composition validation stamp; never {@code null}
 * @param modules       every capability module, sorted by qualified name
 * @param resolutions   one entry per {@code @Requires} edge, in module order
 * @param initOrder     module qualified names with every provider ahead of the modules that
 *                      require it
 * @param warnings      one line per unsatisfied optional requirement, sorted
 * @param unverifiedKernelRequirements one line per requirement on a kernel SPI type that could not
 *                      be checked because the build had no classpath to read, sorted; not part of
 *                      the manifest
 * @since 0.5
 */
public record CapabilityGraph(
        int schemaVersion,
        CompositionStamp stamp,
        List<CapabilityModuleDescriptor> modules,
        List<Resolution> resolutions,
        List<String> initOrder,
        List<String> warnings,
        @JsonIgnore List<String> unverifiedKernelRequirements
) {

    /**
     * Manifest schema version. Removing or renaming a member of the serialized manifest, or
     * changing the meaning or type of one, must bump this and ship a migration note for
     * {@code cap-manifest.json} consumers (the platform composition runtime that asserts
     * {@link CompositionStamp}, and the readers of a peer's contract). A member that a reader of
     * this version can ignore, and that is omitted when empty, does not bump it: the composition
     * runtime reads {@code schemaVersion}, {@code stamp}, {@code modules} and {@code initOrder}
     * and ignores every other member.
     *
     * <p>v2 introduces the ADR-024 {@link CompositionStamp} (validated verdict +
     * composition version + content binding) the platform composition runtime asserts.
     */
    public static final int SCHEMA_VERSION = 2;

    /**
     * Every graph is produced by {@link #build} on the validation-success path, so it is
     * always stamped. The guard makes that invariant explicit — a {@code null} stamp (e.g.
     * a stampless v1 manifest deserialized into this record) fails fast at construction
     * rather than NPE-ing later in {@code stamp().validated()}.
     */
    public CapabilityGraph {
        Objects.requireNonNull(stamp, "stamp");
    }

    /**
     * One resolved {@code @Requires} edge.
     *
     * @param module       requiring module's qualified name
     * @param service      required service FQN
     * @param versionRange declared range, or {@code null}
     * @param optional     whether the requirement is optional
     * @param satisfied    whether at least one provider matched
     * @param providers    qualified names of modules whose provided version matched (sorted); empty
     *                     for a requirement the kernel provides
     * @param providedByKernel whether the requirement names a kernel SPI type the pinned kernel
     *                     has; omitted from the manifest when {@code false}
     */
    public record Resolution(
            String module,
            String service,
            String versionRange,
            boolean optional,
            boolean satisfied,
            List<String> providers,
            @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean providedByKernel
    ) {

        /**
         * A requirement a capability satisfies, or fails to: not provided by the kernel.
         *
         * @param module       requiring module's qualified name
         * @param service      required service FQN
         * @param versionRange declared range, or {@code null}
         * @param optional     whether the requirement is optional
         * @param satisfied    whether at least one provider matched
         * @param providers    qualified names of modules whose provided version matched (sorted)
         */
        public Resolution(String module, String service, String versionRange, boolean optional,
                          boolean satisfied, List<String> providers) {
            this(module, service, versionRange, optional, satisfied, providers, false);
        }
    }

    private record Provider(String module, String version) {}

    /**
     * Resolves and validates the graph, stamping it as {@link CompositionStamp#UNVERSIONED}.
     * Equivalent to {@link #build(List, String)} with no composition version supplied.
     *
     * @param input the capability module descriptors (any order)
     * @return the resolved, deterministic, stamped graph
     * @throws CapabilityGraphException on unsatisfied requirement / version mismatch / cycle
     */
    public static CapabilityGraph build(List<CapabilityModuleDescriptor> input) {
        return build(input, CompositionStamp.UNVERSIONED);
    }

    /**
     * Resolves and validates the graph, then stamps it with the ADR-024
     * {@link CompositionStamp} (obligation 7). The stamp is computed only on the
     * validation-success path — an unsatisfied non-optional requirement, version mismatch,
     * or cycle throws before any stamp is produced. With no classpath to check a kernel
     * requirement against, one that is not optional leaves the stamp {@code validated:false}.
     *
     * @param input              the capability module descriptors (any order)
     * @param compositionVersion the composition release identity (the
     *                           {@code -Dexeris.composition.version} build seam), or
     *                           {@code null}/blank for {@link CompositionStamp#UNVERSIONED}
     * @return the resolved, deterministic, stamped graph
     * @throws CapabilityGraphException on unsatisfied requirement / version mismatch / cycle
     */
    public static CapabilityGraph build(List<CapabilityModuleDescriptor> input, String compositionVersion) {
        return build(input, compositionVersion, KernelTypeCatalog.UNAVAILABLE);
    }

    /**
     * Resolves and validates the graph, checking each requirement on a kernel SPI type against
     * {@code kernelTypes}. A kernel requirement is satisfied by the kernel when the type is present,
     * fails the build when the type is absent from the pinned kernel or carries a version range, and
     * is reported through {@link #unverifiedKernelRequirements()} when the catalog cannot say;
     * the stamp of a graph with such a requirement, unless it is optional, says
     * {@code validated: false}.
     *
     * @param input              the capability module descriptors (any order)
     * @param compositionVersion the composition release identity, or {@code null}/blank for
     *                           {@link CompositionStamp#UNVERSIONED}
     * @param kernelTypes        what the build's compile classpath says about kernel SPI types
     * @return the resolved, deterministic, stamped graph
     * @throws CapabilityGraphException on unsatisfied requirement / version mismatch / cycle /
     *         refused kernel requirement
     * @since 0.12
     */
    public static CapabilityGraph build(List<CapabilityModuleDescriptor> input, String compositionVersion,
                                        KernelTypeCatalog kernelTypes) {
        Objects.requireNonNull(kernelTypes, "kernelTypes");
        List<CapabilityModuleDescriptor> modules = new ArrayList<>(input);
        modules.sort(Comparator.comparing(CapabilityModuleDescriptor::qualifiedName));

        Map<String, List<Provider>> providersByService = providersByService(modules);

        List<String> problems = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<String> unverified = new ArrayList<>();
        List<Resolution> resolutions = new ArrayList<>();
        // depends-on adjacency for cycle detection + topo order (requirer -> provider)
        Map<String, Set<String>> dependsOn = new LinkedHashMap<>();
        for (CapabilityModuleDescriptor m : modules) {
            dependsOn.put(m.qualifiedName(), new LinkedHashSet<>());
        }

        for (CapabilityModuleDescriptor m : modules) {
            CapabilityModuleMetadata body = m.moduleOrEmpty();
            if (body.requires() == null) {
                continue;
            }
            for (RequiresMetadata r : body.requires()) {
                if (KernelTypeCatalog.isKernelType(r.service())) {
                    resolutions.add(resolveKernelRequirement(m.qualifiedName(), r, kernelTypes,
                            problems, warnings, unverified));
                } else {
                    resolutions.add(resolveAgainstProviders(m.qualifiedName(), r,
                            providersByService.getOrDefault(r.service(), List.of()),
                            dependsOn.get(m.qualifiedName()), problems, warnings));
                }
            }
        }

        problems.addAll(detectCycles(modules, dependsOn));

        if (!problems.isEmpty()) {
            throw new CapabilityGraphException(problems);
        }

        resolutions.sort(Comparator.comparing(Resolution::module).thenComparing(Resolution::service));
        warnings.sort(Comparator.naturalOrder());
        unverified.sort(Comparator.naturalOrder());
        List<String> initOrder = topoOrder(modules, dependsOn);

        // A refused requirement threw above, so one that is neither satisfied nor optional here was
        // left unchecked: the composition is not validated and its stamp must not say it is.
        boolean validated = resolutions.stream().allMatch(r -> r.satisfied() || r.optional());
        CompositionStamp stamp = CompositionStamp.of(modules, compositionVersion, validated);

        return new CapabilityGraph(SCHEMA_VERSION, stamp, List.copyOf(modules),
                List.copyOf(resolutions), List.copyOf(initOrder), List.copyOf(warnings),
                List.copyOf(unverified));
    }

    /** Service name to the modules that provide it, each list sorted by module name. */
    private static Map<String, List<Provider>> providersByService(List<CapabilityModuleDescriptor> modules) {
        Map<String, List<Provider>> providersByService = new TreeMap<>();
        for (CapabilityModuleDescriptor m : modules) {
            CapabilityModuleMetadata body = m.moduleOrEmpty();
            if (body.provides() != null) {
                for (ProvidesMetadata p : body.provides()) {
                    providersByService
                            .computeIfAbsent(p.service(), k -> new ArrayList<>())
                            .add(new Provider(m.qualifiedName(), p.version()));
                }
            }
        }
        for (List<Provider> ps : providersByService.values()) {
            ps.sort(Comparator.comparing(Provider::module));
        }
        return providersByService;
    }

    /**
     * Matches a requirement against the capabilities that provide its service, and records the
     * modules {@code module} depends on. A module that provides what it requires gets no edge to
     * itself, so it is no cycle.
     */
    private static Resolution resolveAgainstProviders(String module, RequiresMetadata r,
                                                      List<Provider> candidates, Set<String> dependsOn,
                                                      List<String> problems, List<String> warnings) {
        VersionRange range = VersionRange.parse(r.versionRange());
        List<String> matched = candidates.stream()
                .filter(p -> range.matches(p.version()))
                .map(Provider::module)
                .toList();
        matched.stream().filter(provider -> !provider.equals(module)).forEach(dependsOn::add);
        boolean satisfied = !matched.isEmpty();
        if (!satisfied) {
            String detail = describeUnsatisfied(module, r, candidates);
            if (r.optional()) {
                warnings.add(detail + " (optional — skipped)");
            } else {
                problems.add(detail);
            }
        }
        return new Resolution(module, r.service(), r.versionRange(), r.optional(), satisfied, matched);
    }

    /**
     * A kernel requirement is not matched against providers: the kernel is the build's pin, so a
     * range has nothing to compare with, and a capability's {@code @Provides} of the same name does
     * not stand in for the kernel.
     */
    private static Resolution resolveKernelRequirement(String module, RequiresMetadata r,
                                                       KernelTypeCatalog kernelTypes,
                                                       List<String> problems, List<String> warnings,
                                                       List<String> unverified) {
        String subject = "module " + module + " @Requires kernel SPI type " + r.service();
        if (r.versionRange() != null && !r.versionRange().isBlank()) {
            problems.add(DiagnosticId.CAP_KERNEL_REQUIRES_REFUSED.format(subject + " with version range "
                    + r.versionRange() + ": the kernel version is the build's pin, so a kernel "
                    + "requirement declares no range"));
            return new Resolution(module, r.service(), r.versionRange(), r.optional(), false, List.of());
        }
        switch (kernelTypes.presence(r.service())) {
            case PRESENT:
                return new Resolution(module, r.service(), null, r.optional(), true, List.of(), true);
            case ABSENT:
                String absent = subject + " but the pinned kernel has no such type on the compile classpath";
                if (r.optional()) {
                    warnings.add(absent + " (optional — skipped)");
                } else {
                    problems.add(DiagnosticId.CAP_KERNEL_REQUIRES_REFUSED.format(absent));
                }
                return new Resolution(module, r.service(), null, r.optional(), false, List.of());
            default:
                unverified.add(subject + ": the compile classpath is absent or incomplete, so "
                        + "the type cannot be looked up — unverified, not satisfied");
                return new Resolution(module, r.service(), null, r.optional(), false, List.of());
        }
    }

    private static String describeUnsatisfied(String module, RequiresMetadata r, List<Provider> candidates) {
        StringBuilder sb = new StringBuilder()
                .append("module ").append(module)
                .append(" @Requires service ").append(r.service());
        if (r.versionRange() != null && !r.versionRange().isBlank()) {
            sb.append(" version ").append(r.versionRange());
        }
        if (candidates.isEmpty()) {
            sb.append(" but no @CapabilityModule provides it");
        } else {
            sb.append(" but no provider matches (providers: ");
            for (int i = 0; i < candidates.size(); i++) {
                Provider p = candidates.get(i);
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(p.module()).append('=').append(p.version() == null ? "(unversioned)" : p.version());
            }
            sb.append(')');
        }
        return sb.toString();
    }

    /** DFS cycle detection (white/grey/black); returns one message per distinct cycle found. */
    private static List<String> detectCycles(List<CapabilityModuleDescriptor> modules,
                                             Map<String, Set<String>> dependsOn) {
        List<String> cycles = new ArrayList<>();
        Map<String, Integer> color = new LinkedHashMap<>();   // 0 white, 1 grey, 2 black
        for (CapabilityModuleDescriptor m : modules) {
            color.put(m.qualifiedName(), 0);
        }
        for (CapabilityModuleDescriptor m : modules) {
            if (color.get(m.qualifiedName()) == 0) {
                dfsCycle(m.qualifiedName(), dependsOn, color, new ArrayList<>(), cycles);
            }
        }
        return cycles;
    }

    private static void dfsCycle(String node, Map<String, Set<String>> dependsOn,
                                 Map<String, Integer> color, List<String> stack, List<String> cycles) {
        color.put(node, 1);
        stack.add(node);
        for (String next : dependsOn.getOrDefault(node, Set.of())) {
            Integer c = color.get(next);
            if (c != null && c == 1) {
                int from = stack.indexOf(next);
                List<String> cyc = new ArrayList<>(stack.subList(from, stack.size()));
                cyc.add(next);
                cycles.add("dependency cycle: " + String.join(" -> ", cyc));
            } else if (c != null && c == 0) {
                dfsCycle(next, dependsOn, color, stack, cycles);
            }
        }
        stack.remove(stack.size() - 1);
        color.put(node, 2);
    }

    /** Post-order DFS over depends-on edges → dependencies (providers) appear before dependents. */
    private static List<String> topoOrder(List<CapabilityModuleDescriptor> modules,
                                          Map<String, Set<String>> dependsOn) {
        List<String> order = new ArrayList<>();
        Set<String> visited = new LinkedHashSet<>();
        for (CapabilityModuleDescriptor m : modules) {
            topoVisit(m.qualifiedName(), dependsOn, visited, order);
        }
        return order;
    }

    private static void topoVisit(String node, Map<String, Set<String>> dependsOn,
                                  Set<String> visited, List<String> order) {
        if (!visited.add(node)) {
            return;
        }
        // neighbours iterated in sorted order for determinism
        List<String> neighbours = new ArrayList<>(dependsOn.getOrDefault(node, Set.of()));
        neighbours.sort(Comparator.naturalOrder());
        for (String next : neighbours) {
            topoVisit(next, dependsOn, visited, order);
        }
        order.add(node);
    }
}
