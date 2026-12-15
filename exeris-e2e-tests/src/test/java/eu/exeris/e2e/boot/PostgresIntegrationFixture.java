package eu.exeris.e2e.boot;

import eu.exeris.e2e.codegen.compile.EmittedJavac;
import eu.exeris.e2e.codegen.compile.ProcessorCompiler;
import eu.exeris.kernel.community.testkit.FixtureBootLock;
import eu.exeris.tooling.codegen.java.CodegenPipeline;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import org.junit.platform.launcher.listeners.TestExecutionSummary;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The build of ADR-058 Amendment 2 the PostgreSQL gates share: annotated source with a {@code TENANT},
 * a {@code UNIVERSE} and a {@code GLOBAL} entity, each with routes that demand an identity, taken
 * through the processor, {@code CodegenPipeline.run} and {@code runIntegrationTests}, and compiled.
 *
 * <p>The trees compile against a named classpath: JUnit 5, AssertJ, the kernel and Testcontainers'
 * PostgreSQL module with what it needs to load, and nothing else. The PostgreSQL driver and H2 are
 * runtime needs and must not be importable.
 */
final class PostgresIntegrationFixture {

    static final String BASE_PACKAGE = "eu.exeris.e2e.itpg";

    private static final String DOMAIN = "eu/exeris/e2e/itpg/domain/";
    private static final String ENTITY_SOURCE_HEADER = """
            package eu.exeris.e2e.itpg.domain;

            import eu.exeris.sdk.annotation.ExerisDomain;
            import eu.exeris.sdk.annotation.Field;
            import eu.exeris.sdk.annotation.Relationship;
            import eu.exeris.sdk.annotation.RouteAccess;
            import eu.exeris.sdk.annotation.Validation;
            import eu.exeris.sdk.annotation.system.SharedScope;
            import eu.exeris.sdk.annotation.system.TenantId;

            import java.util.UUID;

            """;

    private final Path entityClasses;
    private final Path generatedMain;
    private final Path generatedIt;
    private final Path compiled;
    private final CodegenPipeline.IntegrationTestRun run;

    private PostgresIntegrationFixture(Path entityClasses, Path generatedMain, Path generatedIt, Path compiled,
                                       CodegenPipeline.IntegrationTestRun run) {
        this.entityClasses = entityClasses;
        this.generatedMain = generatedMain;
        this.generatedIt = generatedIt;
        this.compiled = compiled;
        this.run = run;
    }

    /** Generates and compiles the build under {@code workspace}. */
    static PostgresIntegrationFixture build(Path workspace) throws IOException {
        Path entityClasses = workspace.resolve("target/classes");
        Path generatedMain = workspace.resolve("src/main/generated/java");
        Path generatedIt = workspace.resolve("src/test/generated-it/java");
        Path compiled = workspace.resolve("target/test-classes");

        ProcessorCompiler.compile(workspace.resolve("src/main/java"), entityClasses, null, sources());
        Path metadata = entityClasses.resolve("exeris-metadata");
        CodegenPipeline pipeline = CodegenPipeline.createDefault();
        pipeline.run(metadata, generatedMain, BASE_PACKAGE);
        CodegenPipeline.IntegrationTestRun run = pipeline.runIntegrationTests(metadata, generatedIt, BASE_PACKAGE);

        List<String> files = new ArrayList<>(javaSourcesUnder(generatedMain));
        files.addAll(javaSourcesUnder(generatedIt));
        EmittedJavac.Result result = EmittedJavac.compile(files, compiled, contractClasspath(entityClasses));
        assertThat(result.clean()).as("the generated trees must compile without errors or warnings:%n%s",
                result.render()).isTrue();
        return new PostgresIntegrationFixture(entityClasses, generatedMain, generatedIt, compiled, run);
    }

    Path entityClasses() {
        return entityClasses;
    }

    Path generatedMain() {
        return generatedMain;
    }

    Path generatedIt() {
        return generatedIt;
    }

    CodegenPipeline.IntegrationTestRun run() {
        return run;
    }

    /** The relative path of every file under the integration-test root, with its content. */
    Map<String, String> integrationTree() throws IOException {
        return contents(generatedIt);
    }

    /** The class names of the emitted {@code *IT} classes the filter accepts, sorted. */
    List<String> integrationTestClasses(Predicate<String> filter) throws IOException {
        try (Stream<Path> tree = Files.walk(generatedIt)) {
            return tree.filter(p -> p.getFileName().toString().endsWith("IT.java"))
                    .map(p -> generatedIt.relativize(p).toString().replace(File.separatorChar, '.')
                            .replaceAll("\\.java$", ""))
                    .filter(filter)
                    .sorted()
                    .toList();
        }
    }

    /**
     * Runs the named {@code *IT} classes on the JUnit Platform with the generated main tree's
     * migrations replaced by those under {@code migrations} when it is not {@code null}, and returns
     * each case's outcome by class and method. The application is stopped before the lock is released.
     */
    Map<String, String> run(List<String> classNames, Path migrations, AtomicReference<TestExecutionSummary> summary)
            throws Exception {
        Map<String, String> outcomes = new TreeMap<>();
        List<URL> urls = new ArrayList<>();
        if (migrations != null) {
            urls.add(migrations.toUri().toURL());
        }
        urls.add(compiled.toUri().toURL());
        urls.add(entityClasses.toUri().toURL());
        urls.add(generatedMain.toUri().toURL());
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(URL[]::new),
                PostgresIntegrationFixture.class.getClassLoader())) {
            LauncherDiscoveryRequestBuilder request = LauncherDiscoveryRequestBuilder.request();
            for (String className : classNames) {
                request.selectors(DiscoverySelectors.selectClass(Class.forName(className, true, loader)));
            }
            LauncherDiscoveryRequest discovery = request.build();
            AtomicReference<Exception> failure = new AtomicReference<>();
            FixtureBootLock.bootExclusively(() -> {
                ClassLoader previous = Thread.currentThread().getContextClassLoader();
                Thread.currentThread().setContextClassLoader(loader);
                try {
                    Launcher launcher = LauncherFactory.create();
                    SummaryGeneratingListener listener = new SummaryGeneratingListener();
                    launcher.execute(discovery, listener, outcomeRecorder(outcomes));
                    summary.set(listener.getSummary());
                    loader.loadClass(BASE_PACKAGE + ".testsupport.ApplicationUnderTest")
                            .getMethod("stop").invoke(null);
                } catch (ReflectiveOperationException e) {
                    failure.set(e);
                } finally {
                    Thread.currentThread().setContextClassLoader(previous);
                }
            });
            if (failure.get() != null) {
                throw failure.get();
            }
        }
        return outcomes;
    }

    static String render(TestExecutionSummary summary) {
        StringWriter out = new StringWriter();
        summary.printFailuresTo(new PrintWriter(out), 20);
        return out.toString();
    }

    private static TestExecutionListener outcomeRecorder(Map<String, String> outcomes) {
        return new TestExecutionListener() {
            @Override
            public void executionFinished(TestIdentifier identifier, TestExecutionResult result) {
                if (identifier.getSource().orElse(null) instanceof MethodSource method) {
                    String className = method.getClassName();
                    outcomes.put(className.substring(className.lastIndexOf('.') + 1) + "." + method.getMethodName(),
                            result.getStatus().name());
                }
            }
        };
    }

    /**
     * What the generated trees may compile against: the kernel the main code targets, the two
     * libraries ADR-058 lets a generated test import, Testcontainers' PostgreSQL module with the
     * jars its types are declared against, and the entities. Neither H2 nor the PostgreSQL driver is
     * a compile-time need.
     */
    private static String contractClasspath(Path entityClasses) {
        return String.join(File.pathSeparator, List.of(
                codeSourceOf("eu.exeris.kernel.spi.http.HttpExchange"),
                codeSourceOf("eu.exeris.kernel.core.bootstrap.KernelBootstrap"),
                codeSourceOf("org.junit.jupiter.api.Test"),
                codeSourceOf("org.assertj.core.api.Assertions"),
                codeSourceOf("org.apiguardian.api.API"),
                codeSourceOf("org.testcontainers.postgresql.PostgreSQLContainer"),
                codeSourceOf("org.testcontainers.containers.JdbcDatabaseContainer"),
                codeSourceOf("org.testcontainers.containers.GenericContainer"),
                codeSourceOf("org.testcontainers.utility.DockerImageName"),
                codeSourceOf("com.github.dockerjava.api.DockerClient"),
                codeSourceOf("org.slf4j.Logger"),
                codeSourceOf("org.jetbrains.annotations.NotNull"),
                entityClasses.toString()));
    }

    private static String codeSourceOf(String className) {
        try {
            CodeSource source = Class.forName(className).getProtectionDomain().getCodeSource();
            assertThat(source).as("no code source for contract anchor %s", className).isNotNull();
            return Path.of(source.getLocation().toURI()).toString();
        } catch (ClassNotFoundException | URISyntaxException e) {
            throw new IllegalStateException("contract-classpath anchor is missing: " + className, e);
        }
    }

    private static List<String> javaSourcesUnder(Path root) throws IOException {
        try (Stream<Path> tree = Files.walk(root)) {
            return tree.filter(p -> p.toString().endsWith(".java")).map(Path::toString).sorted().toList();
        }
    }

    static Map<String, String> contents(Path root) throws IOException {
        Map<String, String> files = new TreeMap<>();
        try (Stream<Path> tree = Files.walk(root)) {
            for (Path file : tree.filter(Files::isRegularFile).toList()) {
                files.put(root.relativize(file).toString(), Files.readString(file));
            }
        }
        return files;
    }

    // ------------------------------------------------------------------ fixture

    private static Map<String, String> sources() {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put(DOMAIN + "Account.java", ENTITY_SOURCE_HEADER + """
                @ExerisDomain(module = "billing", path = "/accounts", dataScope = ExerisDomain.DataScope.TENANT,
                        permissions = {"account:read", "account:write"})
                public class Account {
                    private UUID id;
                    @Field(label = "Name", required = true)
                    @Validation(minLength = 2, maxLength = 40)
                    private String name;
                    @Field(label = "Balance")
                    @Validation(min = 0, max = 1000)
                    private int balance;
                    @Field(label = "Tenant")
                    @TenantId
                    private UUID tenantId;
                    public UUID getId() { return id; }
                    public void setId(UUID id) { this.id = id; }
                    public String getName() { return name; }
                    public void setName(String name) { this.name = name; }
                    public int getBalance() { return balance; }
                    public void setBalance(int balance) { this.balance = balance; }
                    public UUID getTenantId() { return tenantId; }
                    public void setTenantId(UUID tenantId) { this.tenantId = tenantId; }
                }
                """);
        sources.put(DOMAIN + "Line.java", ENTITY_SOURCE_HEADER + """
                @ExerisDomain(module = "billing", path = "/lines", dataScope = ExerisDomain.DataScope.TENANT)
                @RouteAccess(RouteAccess.Level.AUTHENTICATED)
                public class Line {
                    private UUID id;
                    @Field(label = "Account", required = true)
                    @Relationship(targetEntity = Account.class, displayField = "name")
                    private UUID accountId;
                    @Field(label = "Memo")
                    private String memo;
                    @Field(label = "Tenant")
                    @TenantId
                    private UUID tenantId;
                    public UUID getId() { return id; }
                    public void setId(UUID id) { this.id = id; }
                    public UUID getAccountId() { return accountId; }
                    public void setAccountId(UUID accountId) { this.accountId = accountId; }
                    public String getMemo() { return memo; }
                    public void setMemo(String memo) { this.memo = memo; }
                    public UUID getTenantId() { return tenantId; }
                    public void setTenantId(UUID tenantId) { this.tenantId = tenantId; }
                }
                """);
        sources.put(DOMAIN + "Ledger.java", ENTITY_SOURCE_HEADER + """
                @ExerisDomain(module = "billing", path = "/ledgers", dataScope = ExerisDomain.DataScope.TENANT,
                        versioned = true)
                @RouteAccess(RouteAccess.Level.AUTHENTICATED)
                public class Ledger {
                    private UUID id;
                    @Field(label = "Name", required = true)
                    private String name;
                    private Integer version;
                    @Field(label = "Tenant")
                    @TenantId
                    private UUID tenantId;
                    public UUID getId() { return id; }
                    public void setId(UUID id) { this.id = id; }
                    public String getName() { return name; }
                    public void setName(String name) { this.name = name; }
                    public Integer getVersion() { return version; }
                    public void setVersion(Integer version) { this.version = version; }
                    public UUID getTenantId() { return tenantId; }
                    public void setTenantId(UUID tenantId) { this.tenantId = tenantId; }
                }
                """);
        sources.put(DOMAIN + "Outpost.java", ENTITY_SOURCE_HEADER + """
                @ExerisDomain(module = "world", path = "/outposts", dataScope = ExerisDomain.DataScope.UNIVERSE)
                @RouteAccess(RouteAccess.Level.AUTHENTICATED)
                public class Outpost {
                    private UUID id;
                    @Field(label = "Label", required = true)
                    private String label;
                    @Field(label = "Owner")
                    @TenantId
                    private UUID ownerTenantId;
                    @Field(label = "Universe")
                    @SharedScope
                    private UUID universeId;
                    public UUID getId() { return id; }
                    public void setId(UUID id) { this.id = id; }
                    public String getLabel() { return label; }
                    public void setLabel(String label) { this.label = label; }
                    public UUID getOwnerTenantId() { return ownerTenantId; }
                    public void setOwnerTenantId(UUID ownerTenantId) { this.ownerTenantId = ownerTenantId; }
                    public UUID getUniverseId() { return universeId; }
                    public void setUniverseId(UUID universeId) { this.universeId = universeId; }
                }
                """);
        sources.put(DOMAIN + "Memo.java", ENTITY_SOURCE_HEADER + """
                @ExerisDomain(module = "memos", path = "/memos")
                @RouteAccess(RouteAccess.Level.AUTHENTICATED)
                public class Memo {
                    private UUID id;
                    @Field(label = "Title", required = true)
                    private String title;
                    public UUID getId() { return id; }
                    public void setId(UUID id) { this.id = id; }
                    public String getTitle() { return title; }
                    public void setTitle(String title) { this.title = title; }
                }
                """);
        return sources;
    }
}
