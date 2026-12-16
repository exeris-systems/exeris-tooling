package eu.exeris.tooling.codegen.java.kernel;

import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.CodeBlock;
import com.palantir.javapoet.FieldSpec;
import com.palantir.javapoet.MethodSpec;
import com.palantir.javapoet.TypeSpec;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.tooling.codegen.core.access.RouteRequirements;
import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import eu.exeris.tooling.codegen.core.generator.KernelArtifactGenerator.ArtifactType;
import eu.exeris.tooling.codegen.java.kernel.KernelCrudIntegrationTestGenerator.Body;
import eu.exeris.tooling.codegen.java.kernel.KernelCrudIntegrationTestGenerator.Context;
import eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSamples.Member;
import eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSamples.Value;
import eu.exeris.tooling.codegen.java.support.DataScopeSupport;
import eu.exeris.tooling.codegen.java.support.KernelScaffold;
import eu.exeris.tooling.codegen.java.support.PrimaryKeys;
import eu.exeris.tooling.codegen.java.support.ServerOwnedFields;

import javax.lang.model.element.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Emits {@code <Entity>TenantIsolationIT}, the generated integration test of one tenant-partitioned
 * entity's isolation between two tenants, on the application booted on PostgreSQL (ADR-058
 * Amendment 2).
 *
 * <p>Two tokens act as two tenants: the kernel takes a token's subject as the tenant, so
 * {@code IntegrationTokens.SUBJECT} is tenant A and {@code IntegrationTokens.OTHER_SUBJECT} is
 * tenant B. Each case asserts statuses and identifiers over HTTP, never SQL text:
 *
 * <ul>
 *   <li>tenant A creates a row: {@code 201} with a key;</li>
 *   <li>tenant B reads it: {@code 404}; B's list does not carry the key; B's {@code PUT} is
 *       {@code 404}, or {@code 409} for a versioned entity (ADR-076), where an update body can be
 *       synthesized; B's {@code DELETE} is {@code 404};</li>
 *   <li>tenant A reads it afterwards: {@code 200}, and the row is as it was, the posted values and,
 *       for a versioned entity, the version A's create returned;</li>
 *   <li>where the entity declares its owner field, a create of A's that names B as owner is
 *       {@code 400} (ADR-090), and B's list does not carry it.</li>
 * </ul>
 *
 * <p>Otherwise a body leaves the owner field out, and the repository stamps the bound tenant. No
 * body names a {@code UNIVERSE} entity's shared-scope field. Each request carries the scopes
 * {@code <Entity>CrudIT} sends.
 *
 * @since 0.12
 */
public final class KernelTenantIsolationIntegrationTestGenerator {

    private static final ClassName ASSERTIONS = ClassName.get("org.assertj.core.api", "Assertions");
    private static final ClassName STRING = ClassName.get(String.class);

    private static final String PATH = "PATH";
    private static final String KEY = "KEY";
    private static final String BEARER = "bearer()";
    private static final String BEARER_OTHER = "bearerOther()";
    private static final String SEND_BY_ID = "$T $N = $T.send($S, $N + \"/\" + id, $L, $L)";
    private static final String STATUS_IS = "$T.assertThat($N.status()).as($N.body()).isEqualTo($L)";
    private static final String NO_BODY = "null";
    private static final String STATUS_OK = "200";
    private static final String STATUS_BAD_REQUEST = "400";
    private static final String STATUS_NOT_FOUND = "404";
    private static final String STATUS_CONFLICT = "409";
    private static final String RESPONSE = "response";
    private static final String READ = "read";
    private static final String FOREIGN_READ = "foreignRead";
    private static final String FOREIGN_UPDATE = "foreignUpdate";
    private static final String FOREIGN_DELETE = "foreignDelete";
    private static final String AGAIN = "again";

    /**
     * Creates the generator. It keeps no state, so one instance serves every entity.
     */
    public KernelTenantIsolationIntegrationTestGenerator() {
        // no state to initialise
    }

    /**
     * Emits the isolation test of {@code metadata}.
     *
     * @param metadata    the entity
     * @param basePackage the build's base package, which holds the support classes
     * @param build       every entity of the build, {@code metadata} included
     * @return the emitted test, or {@code null} for an entity that is not tenant-partitioned, has no
     *         HTTP routes, has routes that demand no identity, which no tenant can call, or has no
     *         create body that can be synthesized
     */
    public GeneratedFile generate(DomainMetadata metadata, String basePackage, List<DomainMetadata> build) {
        if (!DataScopeSupport.isTenantPartitioned(metadata) || !metadata.restApi()) {
            return null;
        }
        RouteRequirements.Requirement requirement = RouteRequirements.forEntity(metadata);
        if (requirement == null || !requirement.demandsIdentity()) {
            return null;
        }
        KernelApplicationGenerator.requireDomainPackages(List.of(metadata));
        String support = KernelTestSupportGenerator.supportPackage(basePackage);
        ClassName http = ClassName.get(support, KernelIntegrationSupportGenerator.INTEGRATION_HTTP);
        Context context = new Context(metadata, build, http, http.nestedClass("Response"),
                ClassName.get(support, KernelIntegrationSupportGenerator.INTEGRATION_TOKENS));
        Optional<Body> create = KernelCrudIntegrationTestGenerator.createBody(metadata, build, http);
        if (create.isEmpty()) {
            return null;
        }
        Optional<Body> update = KernelCrudIntegrationTestGenerator.members(metadata, build, http,
                KernelCrudIntegrationTestGenerator.excludedOnUpdate(metadata), true);

        String domainPackage = metadata.packageName();
        String packageName = domainPackage.substring(0, domainPackage.lastIndexOf(".domain")) + ".handler";
        String className = metadata.entityName() + "TenantIsolationIT";
        TypeSpec.Builder type = KernelScaffold.publicClass(className)
                .addModifiers(Modifier.FINAL)
                .addJavadoc("Generated integration test of the isolation of two tenants on the {@code $L} routes of\n",
                        metadata.effectivePath())
                .addJavadoc("{@code $L}, on the application booted on PostgreSQL (ADR-058 Amendment 2). Tenant A\n",
                        metadata.entityName())
                .addJavadoc("is the subject of {@code IntegrationTokens.SUBJECT}, tenant B of\n")
                .addJavadoc("{@code IntegrationTokens.OTHER_SUBJECT}. Failsafe runs it, by name.\n");
        KernelIntegrationSupportGenerator.addRuntimeNeeds(type, build);
        type.addJavadoc("<p><b>DO NOT EDIT</b> - Regenerate from domain models.\n")
                .addAnnotation(KernelCrudIntegrationTestGenerator.displayName(metadata.entityName()
                        + " rows of one tenant, over HTTP as another tenant"))
                .addField(privateConstant(PATH, CodeBlock.of("$S", metadata.effectivePath())))
                .addField(privateConstant(KEY, CodeBlock.of("$S", PrimaryKeys.field(metadata))));

        type.addMethod(isolationCase(context, create.get(), update));
        ownerMember(context).ifPresent(owner -> type.addMethod(ownerCase(context, create.get(), owner)));
        type.addMethod(KernelCrudIntegrationTestGenerator.bearerMethod(context, "bearer", metadata));
        type.addMethod(otherBearerMethod(context, requirement));
        KernelCrudIntegrationTestGenerator.targetNames(metadata, build).forEach(name ->
                KernelCrudIntegrationTestGenerator.addTargetCreator(type, context,
                        KernelCrudIntegrationTestGenerator.byName(build, name)));
        if (metadata.versioned()) {
            type.addMethod(memberMethod());
        }
        return new GeneratedFile(packageName, className, KernelScaffold.render(packageName, type.build()),
                ArtifactType.TEST);
    }

    private static MethodSpec isolationCase(Context context, Body create, Optional<Body> update) {
        DomainMetadata entity = context.entity();
        boolean versioned = entity.versioned();
        MethodSpec.Builder method = KernelCrudIntegrationTestGenerator.testMethod("aRowOfOneTenantIsAbsentForTheOther",
                "a row tenant A created is 404, unlisted and untouched for tenant B, and unchanged for A");
        method.addCode(KernelCrudIntegrationTestGenerator.targets(context, create, null));
        method.addStatement("$T created = $T.send($S, $N, $L, $L)", context.response(), context.http(), "POST", PATH,
                KernelIntegrationSamples.body(create.members()), BEARER);
        method.addStatement(STATUS_IS, ASSERTIONS, "created", "created", "201");
        method.addStatement("String id = $T.idOf(created.body(), $N)", context.http(), KEY);
        method.addStatement(SEND_BY_ID, context.response(), READ, context.http(), "GET", PATH, NO_BODY, BEARER);
        method.addStatement(STATUS_IS, ASSERTIONS, READ, READ, STATUS_OK);
        for (Member member : create.members()) {
            if (member.value().fixed() != null && member.value().assertable() && plainProperty(member.name())) {
                method.addStatement("$T.assertThat(read.body()).contains($S)", ASSERTIONS,
                        KernelIntegrationSamples.quote(member.name()) + ":" + member.value().fixed());
            }
        }
        if (versioned) {
            method.addStatement("$T.assertThat(read.body()).contains($S + member(created.body(), $S))",
                    ASSERTIONS, KernelIntegrationSamples.quote(ServerOwnedFields.versionField(entity)) + ":",
                    ServerOwnedFields.versionField(entity));
        }

        method.addStatement(SEND_BY_ID, context.response(), FOREIGN_READ, context.http(), "GET", PATH, NO_BODY,
                BEARER_OTHER);
        method.addStatement(STATUS_IS, ASSERTIONS, FOREIGN_READ, FOREIGN_READ, STATUS_NOT_FOUND);
        method.addStatement("$T.assertThat($T.listed($N, id, $L)).as($S).isFalse()", ASSERTIONS, context.http(), PATH,
                BEARER_OTHER, "listed for the other tenant");
        update.ifPresent(body -> {
            method.addStatement(SEND_BY_ID, context.response(), FOREIGN_UPDATE, context.http(), "PUT", PATH,
                    KernelIntegrationSamples.body(KernelCrudIntegrationTestGenerator.withVersion(entity,
                            body.members())), BEARER_OTHER);
            method.addStatement(STATUS_IS, ASSERTIONS, FOREIGN_UPDATE, FOREIGN_UPDATE,
                    versioned ? STATUS_CONFLICT : STATUS_NOT_FOUND);
        });
        method.addStatement(SEND_BY_ID, context.response(), FOREIGN_DELETE, context.http(), "DELETE", PATH, NO_BODY,
                BEARER_OTHER);
        method.addStatement(STATUS_IS, ASSERTIONS, FOREIGN_DELETE, FOREIGN_DELETE, STATUS_NOT_FOUND);

        method.addStatement(SEND_BY_ID, context.response(), AGAIN, context.http(), "GET", PATH, NO_BODY, BEARER);
        method.addStatement(STATUS_IS, ASSERTIONS, AGAIN, AGAIN, STATUS_OK);
        method.addStatement("$T.assertThat(again.body()).isEqualTo(read.body())", ASSERTIONS);
        return method.build();
    }

    private static MethodSpec ownerCase(Context context, Body create, Member owner) {
        MethodSpec.Builder method = KernelCrudIntegrationTestGenerator.testMethod(
                "aCreateNamingTheOtherTenantAsOwnerIsBadRequest",
                "a POST by tenant A that names tenant B as owner is 400, and the row is not B's");
        method.addCode(KernelCrudIntegrationTestGenerator.targets(context, create, null));
        List<Member> members = new ArrayList<>(create.members());
        members.add(owner);
        method.addStatement("$T $N = $T.send($S, $N, $L, $L)", context.response(), RESPONSE, context.http(), "POST",
                PATH, KernelIntegrationSamples.body(members), BEARER);
        method.addStatement(STATUS_IS, ASSERTIONS, RESPONSE, RESPONSE, STATUS_BAD_REQUEST);
        method.addStatement("$T list = $T.send($S, $N + $S, null, $L)", context.response(), context.http(), "GET",
                PATH, "?size=100", BEARER_OTHER);
        method.addStatement(STATUS_IS, ASSERTIONS, "list", "list", STATUS_OK);
        method.addStatement("$T.assertThat(list.body()).doesNotContain($S + $T.OTHER_SUBJECT + $S)", ASSERTIONS,
                KernelIntegrationSamples.quote(owner.name()) + ":\"", context.tokens(), "\"");
        return method.build();
    }

    /**
     * The owner field as a body member naming tenant B, when the entity declares the field: a body
     * carries it only then, and the repository refuses a row naming a tenant other than the bound one.
     */
    private static Optional<Member> ownerMember(Context context) {
        DomainMetadata entity = context.entity();
        return DataScopeSupport.ownerFieldName(entity)
                .filter(name -> entity.hasFields() && entity.fields().stream().anyMatch(f -> f.name().equals(name)))
                .filter(KernelTenantIsolationIntegrationTestGenerator::plainProperty)
                .map(name -> new Member(name, Value.runtime(
                        CodeBlock.of("$S + $T.OTHER_SUBJECT + $S", "\"", context.tokens(), "\""))));
    }

    /** Tenant B's token, with the scopes tenant A's carries. */
    private static MethodSpec otherBearerMethod(Context context, RouteRequirements.Requirement requirement) {
        CodeBlock expression = requirement.scopes().isEmpty()
                ? CodeBlock.of("$T.bearerAs($T.OTHER_SUBJECT)", context.tokens(), context.tokens())
                : CodeBlock.of("$T.bearerAs($T.OTHER_SUBJECT, $S)", context.tokens(), context.tokens(),
                        requirement.scopes().getFirst());
        return MethodSpec.methodBuilder("bearerOther")
                .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                .returns(STRING)
                .addStatement("return $L", expression)
                .build();
    }

    /** The raw JSON text of a top-level member of an object, up to the next separator. */
    private static MethodSpec memberMethod() {
        return MethodSpec.methodBuilder("member")
                .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                .returns(STRING)
                .addParameter(STRING, "body")
                .addParameter(STRING, "name")
                .addCode("""
                        String marker = "\\"" + name + "\\":";
                        int start = body.indexOf(marker);
                        if (start < 0) {
                            throw new IllegalStateException("no \\"" + name + "\\" member in " + body);
                        }
                        int from = start + marker.length();
                        int end = from;
                        while (end < body.length() && ",}".indexOf(body.charAt(end)) < 0) {
                            end++;
                        }
                        return body.substring(from, end);
                        """)
                .build();
    }

    private static boolean plainProperty(String name) {
        return KernelCrudIntegrationTestGenerator.plainProperty(name);
    }

    private static FieldSpec privateConstant(String name, CodeBlock value) {
        return FieldSpec.builder(STRING, name, Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                .initializer(value)
                .build();
    }
}
