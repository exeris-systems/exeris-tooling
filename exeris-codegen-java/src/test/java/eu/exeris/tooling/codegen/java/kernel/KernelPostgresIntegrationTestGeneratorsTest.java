package eu.exeris.tooling.codegen.java.kernel;

import eu.exeris.sdk.sourcemodel.ast.BlobMetadata;
import eu.exeris.sdk.sourcemodel.ast.DataScope;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.FieldMetadata;
import eu.exeris.sdk.sourcemodel.ast.GraphMetadata;
import eu.exeris.sdk.sourcemodel.ast.RouteAccess;
import eu.exeris.sdk.sourcemodel.ast.SystemFieldsMetadata;
import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The emitted text of the generated integration tests of a build with a tenant-partitioned entity
 * (ADR-058 Amendment 2): the scope, the PostgreSQL support class, the isolation and row-level-security
 * tests, and the body rule for a shared scope. Whether they pass against a booted application is
 * {@code GeneratedIntegrationTestsPostgresE2ETest}'s.
 */
@DisplayName("Generated integration tests on PostgreSQL: scope, support, isolation and row-level security")
class KernelPostgresIntegrationTestGeneratorsTest {

    private static final String BASE = "com.shop";
    private static final String DOMAIN = "com.shop.domain";
    private static final Pattern IMPORT = Pattern.compile("^import (?:static )?([\\w.]+);", Pattern.MULTILINE);

    private static DomainMetadata tenant(String name, String path, RouteAccess access) {
        return DomainMetadata.builder(name, DOMAIN).path(path).dataScope(DataScope.TENANT)
                .routeAccess(access)
                .systemFields(SystemFieldsMetadata.builder().tenantIdField("tenantId").build())
                .fields(List.of(FieldMetadata.builder("title", "String").build(),
                        FieldMetadata.builder("tenantId", "java.util.UUID").build()))
                .build();
    }

    private static DomainMetadata universe() {
        return DomainMetadata.builder("Outpost", DOMAIN).path("/outposts").dataScope(DataScope.UNIVERSE)
                .routeAccess(RouteAccess.AUTHENTICATED)
                .systemFields(SystemFieldsMetadata.builder()
                        .tenantIdField("ownerTenantId").sharedScopeField("universeId").build())
                .fields(List.of(FieldMetadata.builder("label", "String").build(),
                        FieldMetadata.builder("ownerTenantId", "java.util.UUID").build(),
                        FieldMetadata.builder("universeId", "java.util.UUID").build()))
                .build();
    }

    private static DomainMetadata global() {
        return DomainMetadata.builder("Note", DOMAIN).path("/notes").routeAccess(RouteAccess.AUTHENTICATED)
                .fields(List.of(FieldMetadata.builder("title", "String").build())).build();
    }

    @Nested
    @DisplayName("scope")
    class Scope {

        @Test
        @DisplayName("a tenant-partitioned entity whose routes are authenticated is in scope")
        void authenticatedTenantEntityIsInScope() {
            assertThat(KernelIntegrationScope.withheldReason(
                    List.of(tenant("Invoice", "/invoices", RouteAccess.AUTHENTICATED), universe()), false)).isEmpty();
        }

        @Test
        @DisplayName("a tenant-partitioned entity whose routes declare no access is withheld, naming the remedy")
        void undeclaredAccessIsWithheld() {
            assertThat(KernelIntegrationScope.withheldReason(
                    List.of(global(), tenant("Invoice", "/invoices", null)), false))
                    .hasValueSatisfying(reason -> assertThat(reason).contains("com.shop.domain.Invoice", "TENANT",
                            "declare no access", "@RouteAccess(AUTHENTICATED)", "500"));
        }

        @Test
        @DisplayName("a tenant-partitioned entity whose routes are public is withheld")
        void publicAccessIsWithheld() {
            assertThat(KernelIntegrationScope.withheldReason(
                    List.of(tenant("Invoice", "/invoices", RouteAccess.PUBLIC)), false))
                    .hasValueSatisfying(reason -> assertThat(reason).contains("are public"));
        }

        @Test
        @DisplayName("a tenant-partitioned entity without REST routes needs no access declaration")
        void entityWithoutRoutesIsInScope() {
            DomainMetadata internal = DomainMetadata.builder("Ledger", DOMAIN).path("/ledgers")
                    .dataScope(DataScope.TENANT).restApi(false).build();

            assertThat(KernelIntegrationScope.withheldReason(List.of(internal), false)).isEmpty();
        }

        @Test
        @DisplayName("the reasons come in a fixed order: tenant access, graph, blob, composition")
        void reasonsKeepTheirOrder() {
            DomainMetadata graph = DomainMetadata.builder("Node", DOMAIN).path("/nodes")
                    .graphMetadata(GraphMetadata.simple("Node")).build();
            DomainMetadata blob = DomainMetadata.builder("Scan", DOMAIN).path("/scans")
                    .fields(List.of(FieldMetadata.builder("file", "BlobRef")
                            .blob(BlobMetadata.ofContentTypes(List.of("application/pdf"))).build())).build();
            DomainMetadata open = tenant("Invoice", "/invoices", null);

            assertThat(KernelIntegrationScope.withheldReason(List.of(graph, blob, open), true))
                    .hasValueSatisfying(reason -> assertThat(reason).contains("Invoice"));
            assertThat(KernelIntegrationScope.withheldReason(List.of(graph, blob), true))
                    .hasValueSatisfying(reason -> assertThat(reason).contains("graph"));
            assertThat(KernelIntegrationScope.withheldReason(List.of(blob), true))
                    .hasValueSatisfying(reason -> assertThat(reason).contains("@Blob"));
            assertThat(KernelIntegrationScope.withheldReason(List.of(global()), true))
                    .hasValueSatisfying(reason -> assertThat(reason).contains("@CapabilityModule"));
            assertThat(KernelIntegrationScope.withheldReason(List.of(global(), universe()), false)).isEmpty();
        }
    }

    @Nested
    @DisplayName("support")
    class Support {

        private final List<DomainMetadata> build =
                List.of(tenant("Invoice", "/invoices", RouteAccess.AUTHENTICATED), universe(), global());

        @Test
        @DisplayName("any tenant-partitioned entity makes the build boot on PostgreSQL, and only that")
        void databaseFollowsTheBuild() {
            assertThat(KernelIntegrationSupportGenerator.bootsOnPostgres(build)).isTrue();
            assertThat(KernelIntegrationSupportGenerator.bootsOnPostgres(List.of(global()))).isFalse();
        }

        @Test
        @DisplayName("the migrations of a PostgreSQL build include the shared-scope and tenant-policy files, in version order")
        void migrationsIncludeThePolicies() {
            List<String> migrations = KernelIntegrationSupportGenerator.migrations(build);

            assertThat(migrations).isSorted()
                    .anyMatch(m -> m.contains("tenant_policy_invoices"))
                    .anyMatch(m -> m.contains("tenant_policy_outposts"))
                    .anyMatch(m -> m.contains("shared_scope_outposts"))
                    .noneMatch(m -> m.contains("tenant_policy_notes"));
            assertThat(KernelIntegrationSupportGenerator.migrations(List.of(global())))
                    .noneMatch(m -> m.contains("policy") || m.contains("shared_scope"));
        }

        @Test
        @DisplayName("ApplicationUnderTest starts a pinned container or uses a named server, as a role without BYPASSRLS")
        void applicationUnderTestOnPostgres() {
            String boot = new KernelIntegrationSupportGenerator().generateAll(build, BASE).getFirst().content();

            assertThat(boot).contains("import org.testcontainers.postgresql.PostgreSQLContainer;",
                    "\"exeris.it.postgres.url\"", "\"exeris.it.postgres.username\"",
                    "\"exeris.it.postgres.password\"", "\"exeris.it.postgres.image\"",
                    KernelIntegrationSupportGenerator.POSTGRES_IMAGE,
                    "asCompatibleSubstituteFor(\"postgres\")",
                    "LOGIN NOSUPERUSER NOBYPASSRLS\"", "NOCREATEDB NOCREATEROLE PASSWORD",
                    "REVOKE CONNECT ON DATABASE",
                    "\"exeris.persistence.rlsEnabled\", \"true\"",
                    "public static Connection connect() throws SQLException",
                    "-DskipITs", "WITH (FORCE)")
                    .contains("tenant_policy_invoices", "shared_scope_outposts")
                    .doesNotContain("jdbc:h2", "org.h2", "rlsAllowBypassRole");
        }

        @Test
        @DisplayName("no failure message carries the credentials a server URL may hold")
        void failureMessagesLeaveOutTheCredentials() {
            String boot = new KernelIntegrationSupportGenerator().generateAll(build, BASE).getFirst().content();

            assertThat(boot.replaceAll("\\s+", " "))
                    .contains("role and database on \" + withoutCredentials(serverUrl)",
                            "on \" + withoutCredentials(url)")
                    .doesNotContain("+ serverUrl", "+ url +");
        }

        @Test
        @DisplayName("IntegrationTokens names two tenants and signs a token for either")
        void tokensNameTwoTenants() {
            List<GeneratedFile> files = new KernelIntegrationSupportGenerator().generateAll(build, BASE);

            String tokens = files.stream().filter(f -> f.className().equals("IntegrationTokens"))
                    .findFirst().orElseThrow().content();
            assertThat(tokens).contains("SUBJECT = \"01890000-0000-7000-8000-000000000001\"",
                    "OTHER_SUBJECT = \"01890000-0000-7000-8000-000000000002\"",
                    "public static String bearerAs(String subject, String... scopes)");
        }

        @Test
        @DisplayName("only ApplicationUnderTest of a PostgreSQL tree imports Testcontainers, and none imports H2 or the driver")
        void onlyTheSupportClassImportsTestcontainers() {
            KernelTenantIsolationIntegrationTestGenerator isolation = new KernelTenantIsolationIntegrationTestGenerator();
            java.util.ArrayList<GeneratedFile> tree = new java.util.ArrayList<>(
                    new KernelIntegrationSupportGenerator().generateAll(build, BASE));
            for (DomainMetadata entity : build) {
                tree.add(new KernelCrudIntegrationTestGenerator().generate(entity, BASE, build));
                GeneratedFile it = isolation.generate(entity, BASE, build);
                if (it != null) {
                    tree.add(it);
                }
            }
            tree.add(new KernelRowLevelSecurityIntegrationTestGenerator().generate(build, BASE));
            tree.add(new KernelRoutePolicyIntegrationTestGenerator().generate(build, BASE));

            for (GeneratedFile file : tree) {
                Matcher imports = IMPORT.matcher(file.content());
                while (imports.find()) {
                    String imported = imports.group(1);
                    assertThat(imported).as(file.className()).doesNotStartWith("org.h2.")
                            .doesNotStartWith("org.postgresql.");
                    if (imported.startsWith("org.testcontainers.")) {
                        assertThat(file.className()).isEqualTo("ApplicationUnderTest");
                    }
                }
            }
        }
    }

    @Nested
    @DisplayName("isolation")
    class Isolation {

        private final List<DomainMetadata> build =
                List.of(tenant("Invoice", "/invoices", RouteAccess.AUTHENTICATED), universe(), global());
        private final KernelTenantIsolationIntegrationTestGenerator generator =
                new KernelTenantIsolationIntegrationTestGenerator();

        @Test
        @DisplayName("a GLOBAL entity and a build of GLOBAL entities get no isolation test")
        void globalGetsNone() {
            assertThat(generator.generate(global(), BASE, List.of(global()))).isNull();
        }

        @Test
        @DisplayName("a tenant entity whose routes demand no identity gets no isolation test")
        void routesWithoutIdentityGetNone() {
            DomainMetadata undeclared = tenant("Invoice", "/invoices", null);
            DomainMetadata open = tenant("Invoice", "/invoices", RouteAccess.PUBLIC);

            assertThat(generator.generate(undeclared, BASE, List.of(undeclared))).isNull();
            assertThat(generator.generate(open, BASE, List.of(open))).isNull();
        }

        @Test
        @DisplayName("a tenant entity's test has tenant B read, list, update and delete tenant A's row")
        void tenantIsolationCases() {
            GeneratedFile file = generator.generate(build.getFirst(), BASE, build);

            assertThat(file.className()).isEqualTo("InvoiceTenantIsolationIT");
            assertThat(file.content()).contains("package com.shop.handler;",
                    "aRowOfOneTenantIsAbsentForTheOther", "isEqualTo(404)",
                    "IntegrationHttp.listed(PATH, id, bearerOther())", "\"DELETE\"", "\"PUT\"",
                    "IntegrationTokens.bearerAs(IntegrationTokens.OTHER_SUBJECT",
                    "aCreateNamingTheOtherTenantAsOwnerIsBadRequest", "isEqualTo(400)");
        }

        @Test
        @DisplayName("a UNIVERSE entity's bodies leave its shared-scope field out, create and update alike")
        void universeBodiesOmitTheSharedScope() {
            DomainMetadata outpost = universe();

            String isolation = generator.generate(outpost, BASE, build).content();
            String crud = new KernelCrudIntegrationTestGenerator().generate(outpost, BASE, build).content();

            assertThat(isolation).contains("label").doesNotContain("universeId");
            assertThat(crud).contains("label").doesNotContain("universeId");
        }
    }

    @Nested
    @DisplayName("row-level security")
    class RowLevelSecurity {

        @Test
        @DisplayName("a build with no tenant-partitioned entity gets none")
        void globalBuildGetsNone() {
            assertThat(new KernelRowLevelSecurityIntegrationTestGenerator().generate(List.of(global()), BASE)).isNull();
        }

        @Test
        @DisplayName("the test names every tenant table, the role's attributes and the three tenant settings")
        void rowLevelSecurityCases() {
            List<DomainMetadata> build =
                    List.of(tenant("Invoice", "/invoices", RouteAccess.AUTHENTICATED), universe(), global());

            GeneratedFile file = new KernelRowLevelSecurityIntegrationTestGenerator().generate(build, BASE);

            assertThat(file.className()).isEqualTo("RowLevelSecurityIT");
            assertThat(file.content()).contains("package com.shop;", "\"invoices\"", "\"outposts\"",
                    "rolsuper", "rolbypassrls", "relrowsecurity", "relforcerowsecurity",
                    "set_config('exeris.tenant_id', ?, false)", "22P02",
                    "IntegrationTokens.OTHER_SUBJECT")
                    .doesNotContain("\"notes\"");
        }
    }
}
