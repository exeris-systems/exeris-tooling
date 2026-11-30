package eu.exeris.tooling.codegen.java.kernel;

import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.CodeBlock;
import com.palantir.javapoet.FieldSpec;
import com.palantir.javapoet.MethodSpec;
import com.palantir.javapoet.ParameterizedTypeName;
import com.palantir.javapoet.TypeName;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;

import javax.lang.model.element.Modifier;

/**
 * The verbs and paths a generated HTTP client sends for one entity, written once for every client
 * that calls the entity's routes: the application's own {@code <Entity>Client} and the peer client
 * of ADR-048 Amendment 3.
 *
 * <p>The two clients differ in the types they exchange and in how they address the peer, and in
 * nothing else, so the request each operation makes is derived here. A route the generated server
 * serves changes in this class and in the server's route table together, which
 * {@code CrudRouteParityE2ETest} holds to each other.
 *
 * <p>The emitted methods call a field named {@value #CLIENT_FIELD} of type {@code KernelWebClient}
 * and a constant named {@value #BASE_PATH_FIELD}.
 *
 * @since 0.12
 */
final class ClientRoutes {

    /** The {@code KernelWebClient} the emitted verbs are sent through. */
    static final String CLIENT_FIELD = "client";

    /** The constant holding the entity's collection path. */
    static final String BASE_PATH_FIELD = "BASE_PATH";

    static final ClassName WEB_CLIENT =
            ClassName.get("eu.exeris.kernel.core.http.client", "KernelWebClient");
    static final ClassName WEB_CLIENT_EXCEPTION =
            ClassName.get("eu.exeris.kernel.core.http.client", "KernelWebClient", "WebClientException");

    private static final ClassName UUID = ClassName.get("java.util", "UUID");
    private static final ClassName OPTIONAL = ClassName.get("java.util", "Optional");
    private static final ClassName VOID = ClassName.get("java.lang", "Void");

    private static final String SLASH = "/";
    private static final String QUERY_MARK = "?";
    private static final String ID = "id";
    private static final String ENTITY = "entity";
    private static final String ID_PARAM_DOC = "@param id the entity ID\n";

    private ClientRoutes() {
    }

    /**
     * The path the generated server serves the entity's routes at, which is the path the client
     * requests, because these two are the only pair in the suite that talk to each other.
     *
     * <p>{@link DomainMetadata#effectivePath()} is the SDK-canonical derivation shared by every
     * other generator: the explicit path, else {@code /} and the kebab-cased {@code pluralName()}.
     * {@code @ExerisDomain.apiVersion} reaches no emitted artifact, so no client requests a
     * versioned path.
     *
     * @param metadata the entity
     * @return the collection path
     */
    static String basePath(DomainMetadata metadata) {
        return metadata.effectivePath();
    }

    /**
     * The {@code BASE_PATH} constant of a client.
     *
     * @param metadata the entity
     * @return the field
     */
    static FieldSpec basePathField(DomainMetadata metadata) {
        return FieldSpec.builder(String.class, BASE_PATH_FIELD,
                        Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                .initializer("$S", basePath(metadata))
                .build();
    }

    /**
     * The {@code client} field of a client.
     *
     * @return the field
     */
    static FieldSpec clientField() {
        return FieldSpec.builder(WEB_CLIENT, CLIENT_FIELD, Modifier.PRIVATE, Modifier.FINAL).build();
    }

    /**
     * {@code GET {base}/{id}}, empty when the peer answers 404.
     *
     * @param entity     the entity's simple name
     * @param entityType the type the response decodes to
     * @return the method
     */
    static MethodSpec findById(String entity, ClassName entityType) {
        TypeName optionalOfEntity = ParameterizedTypeName.get(OPTIONAL, entityType);
        return MethodSpec.methodBuilder("findById")
                .addJavadoc("Finds a $L by ID.\n", entity)
                .addJavadoc("\n")
                .addJavadoc(ID_PARAM_DOC)
                .addJavadoc("@return the entity or empty if not found\n")
                .addModifiers(Modifier.PUBLIC)
                .returns(optionalOfEntity)
                .addParameter(UUID, ID)
                .beginControlFlow("try")
                .addStatement("return $T.ofNullable($L.get($L + $S + $L, $T.class))",
                        OPTIONAL, CLIENT_FIELD, BASE_PATH_FIELD, SLASH, ID, entityType)
                .nextControlFlow("catch ($T e)", WEB_CLIENT_EXCEPTION)
                .beginControlFlow("if (e.isNotFound())")
                .addStatement("return $T.empty()", OPTIONAL)
                .endControlFlow()
                .addStatement("throw e")
                .endControlFlow()
                .build();
    }

    /**
     * {@code GET {base}?{query}}, decoded as {@code pageType}.
     *
     * @param queryExpression a Java expression for the query string, without the leading {@code ?}
     * @param pageType        the type the response decodes to
     * @return the statement a {@code return} is written in front of
     */
    static CodeBlock listRequest(String queryExpression, TypeName pageType) {
        return CodeBlock.of("$L.get($L + $S + $L, $T.class)",
                CLIENT_FIELD, BASE_PATH_FIELD, QUERY_MARK, queryExpression, pageType);
    }

    /**
     * {@code POST {base}}.
     *
     * @param entity     the entity's simple name
     * @param entityType the request and response type
     * @return the method
     */
    static MethodSpec create(String entity, ClassName entityType) {
        return MethodSpec.methodBuilder("create")
                .addJavadoc("Creates a new $L.\n", entity)
                .addJavadoc("\n")
                .addJavadoc("@param entity the entity to create\n")
                .addJavadoc("@return the created entity\n")
                .addModifiers(Modifier.PUBLIC)
                .returns(entityType)
                .addParameter(entityType, ENTITY)
                .addStatement("return $L.post($L, $L, $T.class)", CLIENT_FIELD, BASE_PATH_FIELD, ENTITY,
                        entityType)
                .build();
    }

    /**
     * {@code PUT {base}/{id}}, the verb the generated router serves for an update.
     *
     * @param entity     the entity's simple name
     * @param entityType the request and response type
     * @return the method
     */
    static MethodSpec update(String entity, ClassName entityType) {
        return MethodSpec.methodBuilder("update")
                .addJavadoc("Updates an existing $L.\n", entity)
                .addJavadoc("\n")
                .addJavadoc(ID_PARAM_DOC)
                .addJavadoc("@param entity the entity with updated data\n")
                .addJavadoc("@return the updated entity\n")
                .addModifiers(Modifier.PUBLIC)
                .returns(entityType)
                .addParameter(UUID, ID)
                .addParameter(entityType, ENTITY)
                .addStatement("return $L.put($L + $S + $L, $L, $T.class)", CLIENT_FIELD, BASE_PATH_FIELD,
                        SLASH, ID, ENTITY, entityType)
                .build();
    }

    /**
     * {@code DELETE {base}/{id}}.
     *
     * @param entity the entity's simple name
     * @return the method
     */
    static MethodSpec delete(String entity) {
        return MethodSpec.methodBuilder("delete")
                .addJavadoc("Deletes a $L by ID.\n", entity)
                .addJavadoc("\n")
                .addJavadoc(ID_PARAM_DOC)
                .addModifiers(Modifier.PUBLIC)
                .returns(TypeName.VOID)
                .addParameter(UUID, ID)
                .addStatement("$L.delete($L + $S + $L, $T.class)", CLIENT_FIELD, BASE_PATH_FIELD, SLASH, ID,
                        VOID)
                .build();
    }
}
