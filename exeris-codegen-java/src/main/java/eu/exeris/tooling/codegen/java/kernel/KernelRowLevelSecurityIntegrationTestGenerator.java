package eu.exeris.tooling.codegen.java.kernel;

import com.palantir.javapoet.ArrayTypeName;
import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.CodeBlock;
import com.palantir.javapoet.FieldSpec;
import com.palantir.javapoet.MethodSpec;
import com.palantir.javapoet.TypeSpec;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import eu.exeris.tooling.codegen.core.generator.KernelArtifactGenerator.ArtifactType;
import eu.exeris.tooling.codegen.java.kernel.KernelCrudIntegrationTestGenerator.Body;
import eu.exeris.tooling.codegen.java.kernel.KernelCrudIntegrationTestGenerator.Context;
import eu.exeris.tooling.codegen.java.support.DataScopeSupport;
import eu.exeris.tooling.codegen.java.support.KernelScaffold;
import eu.exeris.tooling.codegen.java.support.PrimaryKeys;

import javax.lang.model.element.Modifier;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Emits {@code RowLevelSecurityIT}, the generated integration test of the row-level security of the
 * database the application is booted on (ADR-058 Amendment 2). One per build that boots on
 * PostgreSQL, in the base package.
 *
 * <p>It is the one generated test that reads the database. It asks for catalogue facts, row counts
 * and one SQLSTATE, never for SQL text, through {@code ApplicationUnderTest.connect()}, a new
 * connection as the role the application runs as:
 *
 * <ul>
 *   <li>the role is neither {@code rolsuper} nor {@code rolbypassrls};</li>
 *   <li>every tenant-partitioned table has {@code relrowsecurity} and {@code relforcerowsecurity};</li>
 *   <li>for each tenant-partitioned entity with HTTP routes and a create body that can be
 *       synthesized: the test creates a row over HTTP as tenant A, then reads it by key. With
 *       {@code exeris.tenant_id} set to tenant A the read finds the row, set to tenant B it finds
 *       none, and set to the empty string it raises SQLSTATE {@code 22P02}, which only the
 *       tenant-policy migration's unguarded cast does.</li>
 * </ul>
 *
 * <p>The test creates the rows it reads, so it holds whatever the class order. Table and key column
 * names come from the rules the migrations use.
 *
 * @since 0.12
 */
public final class KernelRowLevelSecurityIntegrationTestGenerator {

    /** Simple name of the emitted test. */
    public static final String CLASS_NAME = "RowLevelSecurityIT";

    private static final String JAVA_SQL = KernelIntegrationSupportGenerator.JAVA_SQL;
    private static final ClassName ASSERTIONS = ClassName.get("org.assertj.core.api", "Assertions");
    private static final ClassName STRING = ClassName.get(String.class);
    private static final ClassName CONNECTION = ClassName.get(JAVA_SQL, "Connection");
    private static final ClassName PREPARED_STATEMENT = ClassName.get(JAVA_SQL, "PreparedStatement");
    private static final ClassName RESULT_SET = ClassName.get(JAVA_SQL, "ResultSet");
    private static final ClassName STATEMENT = ClassName.get(JAVA_SQL, "Statement");
    private static final ClassName SQL_EXCEPTION = ClassName.get(JAVA_SQL, "SQLException");

    private static final String CREATED = "created";
    private static final String SUFFIX_CREATE = "create";
    private static final String BEARER_FOR = "bearerFor";
    private static final String OPEN_CONNECTION = "$T.connect()";

    /**
     * Creates the generator. It keeps no state, so one instance serves every build.
     */
    public KernelRowLevelSecurityIntegrationTestGenerator() {
        // no state to initialise
    }

    /**
     * The {@code RowLevelSecurityIT} of the build, which asserts that the database refuses a tenant
     * the rows of another without the application's own filter.
     *
     * @param domains     every entity of the build, in build order
     * @param basePackage the build's base package, where the test goes
     * @return the test, or {@code null} for a build with no tenant-partitioned entity
     */
    public GeneratedFile generate(List<DomainMetadata> domains, String basePackage) {
        List<DomainMetadata> tenants = domains.stream().filter(DataScopeSupport::isTenantPartitioned).toList();
        if (tenants.isEmpty()) {
            return null;
        }
        String support = KernelTestSupportGenerator.supportPackage(basePackage);
        ClassName http = ClassName.get(support, KernelIntegrationSupportGenerator.INTEGRATION_HTTP);
        ClassName tokens = ClassName.get(support, KernelIntegrationSupportGenerator.INTEGRATION_TOKENS);
        ClassName application = ClassName.get(support, KernelIntegrationSupportGenerator.APPLICATION_UNDER_TEST);

        Map<DomainMetadata, Body> probed = new LinkedHashMap<>();
        for (DomainMetadata entity : tenants) {
            if (entity.restApi()) {
                KernelCrudIntegrationTestGenerator.createBody(entity, domains, http)
                        .ifPresent(body -> probed.put(entity, body));
            }
        }

        TypeSpec.Builder type = KernelScaffold.publicClass(CLASS_NAME)
                .addModifiers(Modifier.FINAL)
                .addJavadoc("Generated integration test of the row-level security of the database the application\n")
                .addJavadoc("is booted on (ADR-058 Amendment 2). Failsafe runs it, by name.\n")
                .addJavadoc("<p>It reads the database through {@link $T#connect()}: a connection as the role the\n",
                        application)
                .addJavadoc("application runs as. It asks for catalogue facts, row counts and one SQLSTATE, never\n")
                .addJavadoc("for SQL text, and creates the rows it reads.\n");
        KernelIntegrationSupportGenerator.addRuntimeNeeds(type, domains);
        type.addJavadoc("<p><b>DO NOT EDIT</b> - Regenerate from domain models.\n")
                .addAnnotation(KernelCrudIntegrationTestGenerator.displayName(
                        "Row-level security of the database the application runs on"))
                .addField(FieldSpec.builder(ArrayTypeName.of(STRING), "TABLES",
                                Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                        .initializer(KernelIntegrationSupportGenerator.stringArray(tenants.stream()
                                .map(KernelTableNaming::effectiveTable).toList()))
                        .build());

        type.addMethod(roleCase(application));
        type.addMethod(forcedCase(application));
        Set<String> created = new TreeSet<>();
        for (Map.Entry<DomainMetadata, Body> probe : probed.entrySet()) {
            Context context = new Context(probe.getKey(), domains, http, http.nestedClass("Response"), tokens);
            type.addMethod(rowsCase(context, application, tokens));
            type.addMethod(rowCreator(context, probe.getValue()));
            type.addMethod(KernelCrudIntegrationTestGenerator.bearerMethod(context,
                    BEARER_FOR + probe.getKey().entityName(), probe.getKey()));
            created.add(probe.getKey().entityName());
        }
        Set<String> targets = new TreeSet<>();
        for (DomainMetadata entity : probed.keySet()) {
            targets.addAll(KernelCrudIntegrationTestGenerator.targetNames(entity, domains));
        }
        targets.removeAll(created);
        for (String name : targets) {
            Context context = new Context(KernelCrudIntegrationTestGenerator.byName(domains, name), domains, http,
                    http.nestedClass("Response"), tokens);
            KernelCrudIntegrationTestGenerator.addTargetCreator(type, context, context.entity());
        }
        if (!probed.isEmpty()) {
            type.addMethod(rowsMethod());
        }
        return new GeneratedFile(basePackage, CLASS_NAME, KernelScaffold.render(basePackage, type.build()),
                ArtifactType.TEST);
    }

    private static MethodSpec roleCase(ClassName application) {
        return KernelCrudIntegrationTestGenerator.testMethod("theRoleIsNeitherSuperuserNorAllowedToBypassPolicies",
                        "the role the application runs as is not rolsuper and not rolbypassrls")
                .addException(SQL_EXCEPTION)
                .addCode("""
                        try ($T connection = $L;
                             $T statement = connection.createStatement();
                             $T row = statement.executeQuery(
                                     "SELECT rolsuper, rolbypassrls FROM pg_roles WHERE rolname = current_user")) {
                            $T.assertThat(row.next()).isTrue();
                            $T.assertThat(row.getBoolean(1)).as("rolsuper").isFalse();
                            $T.assertThat(row.getBoolean(2)).as("rolbypassrls").isFalse();
                        }
                        """, CONNECTION, CodeBlock.of(OPEN_CONNECTION, application), STATEMENT, RESULT_SET,
                        ASSERTIONS, ASSERTIONS, ASSERTIONS)
                .build();
    }

    private static MethodSpec forcedCase(ClassName application) {
        return KernelCrudIntegrationTestGenerator.testMethod("everyTenantTableEnablesAndForcesRowLevelSecurity",
                        "every tenant-partitioned table has relrowsecurity and relforcerowsecurity")
                .addException(SQL_EXCEPTION)
                .addCode("""
                        try ($T connection = $L;
                             $T statement = connection.prepareStatement(
                                     "SELECT c.relrowsecurity, c.relforcerowsecurity FROM pg_class c"
                                             + " JOIN pg_namespace n ON n.oid = c.relnamespace"
                                             + " WHERE c.relname = ? AND n.nspname = current_schema()")) {
                            for (String table : TABLES) {
                                statement.setString(1, table);
                                try ($T row = statement.executeQuery()) {
                                    $T.assertThat(row.next()).as(table + " exists").isTrue();
                                    $T.assertThat(row.getBoolean(1)).as(table + " relrowsecurity").isTrue();
                                    $T.assertThat(row.getBoolean(2)).as(table + " relforcerowsecurity").isTrue();
                                }
                            }
                        }
                        """, CONNECTION, CodeBlock.of(OPEN_CONNECTION, application), PREPARED_STATEMENT, RESULT_SET,
                        ASSERTIONS, ASSERTIONS, ASSERTIONS)
                .build();
    }

    private static MethodSpec rowsCase(Context context, ClassName application, ClassName tokens) {
        DomainMetadata entity = context.entity();
        String table = KernelTableNaming.effectiveTable(entity);
        String key = PrimaryKeys.column(entity);
        return KernelCrudIntegrationTestGenerator.testMethod(
                        KernelCrudIntegrationTestGenerator.lowerCamel(entity.entityName())
                                + "RowsFollowTheTenantSetting",
                        entity.entityName() + " rows are visible with their tenant set, hidden with another and"
                                + " an error with none")
                .addException(SQL_EXCEPTION)
                .addStatement("String id = $L$L()", SUFFIX_CREATE, entity.entityName())
                .addCode("""
                        try ($T connection = $L) {
                            $T.assertThat(rows(connection, $S, $S, id, $T.SUBJECT)).as("as the tenant that owns it")
                                    .isEqualTo(1);
                            $T.assertThat(rows(connection, $S, $S, id, $T.OTHER_SUBJECT)).as("as another tenant")
                                    .isZero();
                            $T.assertThatThrownBy(() -> rows(connection, $S, $S, id, ""))
                                    .as("with no tenant set")
                                    .isInstanceOf($T.class)
                                    .satisfies(e -> $T.assertThat(((SQLException) e).getSQLState()).isEqualTo("22P02"));
                        }
                        """, CONNECTION, CodeBlock.of(OPEN_CONNECTION, application), ASSERTIONS, table, key, tokens,
                        ASSERTIONS, table, key, tokens, ASSERTIONS, table, key, SQL_EXCEPTION, ASSERTIONS)
                .build();
    }

    private static MethodSpec rowCreator(Context context, Body create) {
        DomainMetadata entity = context.entity();
        return MethodSpec.methodBuilder(SUFFIX_CREATE + entity.entityName())
                .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                .returns(STRING)
                .addCode(KernelCrudIntegrationTestGenerator.targets(context, create, null))
                .addStatement("$T $N = $T.send($S, $S, $L, $L$L())", context.response(), CREATED, context.http(),
                        "POST", entity.effectivePath(), KernelIntegrationSamples.body(create.members()), BEARER_FOR,
                        entity.entityName())
                .addStatement("$T.assertThat($N.status()).as($N.body()).isEqualTo($L)", ASSERTIONS, CREATED,
                        CREATED, "201")
                .addStatement("return $T.idOf($N.body(), $S)", context.http(), CREATED, PrimaryKeys.field(entity))
                .build();
    }

    /** Counts the rows of a table with the key, on a connection whose tenant setting it first sets. */
    private static MethodSpec rowsMethod() {
        return MethodSpec.methodBuilder("rows")
                .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                .returns(int.class)
                .addException(SQL_EXCEPTION)
                .addParameter(CONNECTION, "connection")
                .addParameter(STRING, "table")
                .addParameter(STRING, "keyColumn")
                .addParameter(STRING, "id")
                .addParameter(STRING, "tenant")
                .addJavadoc("Counts the rows of {@code table} whose key is {@code id}, with the session's\n")
                .addJavadoc("{@code exeris.tenant_id} set to {@code tenant}, as the kernel sets it.\n")
                .addCode("""
                        try ($T setting = connection.prepareStatement(
                                "SELECT set_config('exeris.tenant_id', ?, false)")) {
                            setting.setString(1, tenant);
                            setting.execute();
                        }
                        try ($T count = connection.prepareStatement(
                                "SELECT count(*) FROM " + table + " WHERE " + keyColumn + "::text = ?")) {
                            count.setString(1, id);
                            try ($T row = count.executeQuery()) {
                                row.next();
                                return row.getInt(1);
                            }
                        }
                        """, PREPARED_STATEMENT, PREPARED_STATEMENT, RESULT_SET)
                .build();
    }
}
