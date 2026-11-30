package eu.exeris.e2e.codegen;

import eu.exeris.e2e.codegen.compile.EmittedJavac;
import eu.exeris.e2e.codegen.compile.ProcessorCompiler;
import eu.exeris.tooling.codegen.java.CodegenPipeline;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code restApi} and {@code internalClient} written by the real processor on two entities and read
 * from {@code contract/rest-surface/}: {@code Ledger} declares {@code restApi = false}, is the target
 * of {@code Account}'s {@code MANY_TO_ONE}, carries a {@code MANUAL} event and takes part in a saga;
 * {@code Account} declares {@code internalClient = true}. {@code rest-surface.spec.ts} in
 * {@code exeris-codegen-ts} reads the same metadata files and holds the TypeScript output to the
 * same split, so the two builds agree on which entity has an HTTP surface.
 */
@Tag("e2e")
@Tag("codegen")
@DisplayName("REST surface: the processor's metadata == the contract files, and the Java output follows restApi and internalClient")
class RestSurfaceContractE2ETest {

    private static final String RESOURCE = "/contract/rest-surface/exeris-metadata/";
    private static final String BASE = "eu/exeris/e2e/surface/";

    @TempDir
    static Path workspace;

    private static JsonMapper json;
    private static Path metadata;
    private static Path main;
    private static Path tests;
    private static Path integrationTests;

    @BeforeAll
    static void build() throws IOException {
        json = JsonMapper.builder().build();
        Path classes = workspace.resolve("target/classes");
        ProcessorCompiler.compile(workspace.resolve("src/main/java"), classes, null, Map.of(
                BASE + "domain/Ledger.java", """
                        package eu.exeris.e2e.surface.domain;

                        import eu.exeris.sdk.annotation.DomainEvent;
                        import eu.exeris.sdk.annotation.ExerisDomain;
                        import eu.exeris.sdk.annotation.Field;
                        import eu.exeris.sdk.annotation.Saga;
                        import eu.exeris.sdk.annotation.SagaStep;

                        import java.util.UUID;

                        @ExerisDomain(module = "books", path = "/ledgers", restApi = false)
                        @DomainEvent(name = "LedgerReconciled", topic = "books.ledger.reconciled",
                                trigger = DomainEvent.Trigger.MANUAL)
                        @Saga(name = "LedgerClosing", timeout = "PT5M", maxRetries = 1)
                        public class Ledger {

                            private UUID id;

                            @Field(label = "Name", required = true)
                            private String name;

                            public UUID getId() { return id; }
                            public void setId(UUID id) { this.id = id; }
                            public String getName() { return name; }
                            public void setName(String name) { this.name = name; }

                            @SagaStep(order = 1, name = "freeze", service = "books", command = "Freeze")
                            public void freeze() {}
                        }
                        """,
                BASE + "domain/Account.java", """
                        package eu.exeris.e2e.surface.domain;

                        import eu.exeris.sdk.annotation.ExerisDomain;
                        import eu.exeris.sdk.annotation.Field;
                        import eu.exeris.sdk.annotation.Relationship;

                        import java.util.UUID;

                        @ExerisDomain(module = "books", path = "/accounts", internalClient = true)
                        public class Account {

                            private UUID id;

                            @Field(label = "Name", required = true)
                            private String name;

                            @Relationship(targetEntity = Ledger.class, displayField = "name",
                                    relationshipType = Relationship.RelationshipType.MANY_TO_ONE)
                            private UUID ledgerId;

                            public UUID getId() { return id; }
                            public void setId(UUID id) { this.id = id; }
                            public String getName() { return name; }
                            public void setName(String name) { this.name = name; }
                            public UUID getLedgerId() { return ledgerId; }
                            public void setLedgerId(UUID ledgerId) { this.ledgerId = ledgerId; }
                        }
                        """));
        metadata = classes.resolve("exeris-metadata");
        main = workspace.resolve("src/main/generated/java");
        tests = workspace.resolve("src/test/generated/java");
        CodegenPipeline pipeline = CodegenPipeline.createDefault();
        pipeline.run(metadata, main, "eu.exeris.e2e.surface");
        pipeline.runTests(metadata, tests, "eu.exeris.e2e.surface");
        integrationTests = workspace.resolve("src/test/generated-it/java");
        pipeline.runIntegrationTests(metadata, integrationTests, "eu.exeris.e2e.surface");
    }

    @Test
    @DisplayName("the processor writes the metadata files of the contract directory")
    void processorWritesTheContractFiles() throws IOException {
        for (String entity : List.of("Ledger", "Account")) {
            assertThat(json.readTree(metadata.resolve(entity + ".json").toFile()))
                    .as(entity)
                    .isEqualTo(resource(entity + ".json"));
        }
        assertThat(resource("Ledger.json").get("restApi").asBoolean()).isFalse();
        assertThat(resource("Ledger.json").get("internalClient").asBoolean()).isFalse();
        assertThat(resource("Account.json").get("restApi").asBoolean()).isTrue();
        assertThat(resource("Account.json").get("internalClient").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("Ledger keeps its persistence, service, events and saga, and has no handler, OpenAPI document, client or test of them")
    void ledgerHasNoHttpSurface() {
        for (String kept : List.of("repository/LedgerRepository", "service/LedgerService",
                "event/LedgerEventPublisher", "event/LedgerEventSubscriber", "saga/LedgerClosingFlow")) {
            assertThat(main.resolve(BASE + kept + ".java")).as(kept).exists();
        }
        assertThat(main.resolve(BASE + "handler/LedgerHandler.java")).doesNotExist();
        assertThat(main.resolve(BASE + "client/LedgerClient.java")).doesNotExist();
        assertThat(main.resolve("openapi/ledger-api.yaml")).doesNotExist();
        assertThat(tests.resolve(BASE + "service/LedgerServiceTest.java")).exists();
        assertThat(tests.resolve(BASE + "handler/LedgerHandlerTest.java")).doesNotExist();
    }

    @Test
    @DisplayName("the integration tests of Account call no route of Ledger")
    void integrationTestsCallNoRouteOfLedger() throws IOException {
        Path accountIt = integrationTests.resolve(BASE + "domain/AccountCrudIT.java");
        if (!Files.exists(accountIt)) {
            try (Stream<Path> tree = Files.walk(integrationTests)) {
                accountIt = tree.filter(p -> p.getFileName().toString().equals("AccountCrudIT.java"))
                        .findFirst().orElseThrow();
            }
        }
        assertThat(Files.readString(accountIt)).contains("/accounts").doesNotContain("/ledgers", "createLedger");
    }

    @Test
    @DisplayName("Account has its handler and its client, and the application routes only Account")
    void accountHasTheSurface() throws IOException {
        assertThat(main.resolve(BASE + "handler/AccountHandler.java")).exists();
        assertThat(main.resolve("openapi/account-api.yaml")).exists();
        assertThat(main.resolve(BASE + "client/AccountClient.java")).exists();
        assertThat(tests.resolve(BASE + "handler/AccountHandlerTest.java")).exists();
        String lifecycle = Files.readString(main.resolve(BASE + "RuntimeLifecycle.java"));
        assertThat(lifecycle).contains("\"/accounts\"").doesNotContain("\"/ledgers");
        assertThat(Files.readString(main.resolve(BASE + "RuntimeComponents.java")))
                .contains("ledgerService()", "ledgerRepository()", "accountHandler()")
                .doesNotContain("LedgerHandler");
    }

    @Test
    @DisplayName("the main and test trees compile without a warning")
    void treesCompileClean() throws IOException {
        List<String> files = new ArrayList<>();
        for (Path root : List.of(main, tests)) {
            try (Stream<Path> tree = Files.walk(root)) {
                tree.filter(p -> p.toString().endsWith(".java")).map(Path::toString).sorted().forEach(files::add);
            }
        }
        EmittedJavac.Result result = EmittedJavac.compile(files, workspace.resolve("target/app-classes"),
                System.getProperty("java.class.path") + File.pathSeparator + workspace.resolve("target/classes"));
        assertThat(result.clean()).as("javac output:%n%s", result.render()).isTrue();
    }

    private static JsonNode resource(String name) throws IOException {
        try (InputStream in = RestSurfaceContractE2ETest.class.getResourceAsStream(RESOURCE + name)) {
            assertThat(in).as("%s%s on the test classpath", RESOURCE, name).isNotNull();
            return json.readTree(in);
        }
    }
}
