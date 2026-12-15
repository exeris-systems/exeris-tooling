package eu.exeris.tooling.codegen.java.kernel;

import com.palantir.javapoet.ArrayTypeName;
import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.CodeBlock;
import com.palantir.javapoet.FieldSpec;
import com.palantir.javapoet.MethodSpec;
import com.palantir.javapoet.ParameterizedTypeName;
import com.palantir.javapoet.TypeSpec;
import eu.exeris.tooling.codegen.java.support.KernelScaffold;

import javax.lang.model.element.Modifier;
import java.util.List;

import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.APPLICATION_PROPERTY;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.APPLICATION_UNDER_TEST;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.ATOMIC_REFERENCE;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.CONNECTION;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.DO_NOT_EDIT;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.DRIVER_MANAGER;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.DURATION;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.HTTP_SERVER;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.INTEGRATION_TOKENS;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.LOOPBACK;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.POSTGRES_IMAGE;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.POSTGRES_IMAGE_PROPERTY;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.POSTGRES_PASSWORD_PROPERTY;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.POSTGRES_URL_PROPERTY;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.POSTGRES_USERNAME_PROPERTY;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.SQL_EXCEPTION;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.STATEMENT;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.STRING;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.SYSTEM;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.THREAD;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.constant;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.privateConstant;
import static eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator.stringArray;

/**
 * Emits the {@code ApplicationUnderTest} of a build that boots on PostgreSQL (ADR-058
 * Amendment 2): a build with a {@code TENANT} or {@code UNIVERSE} entity.
 *
 * <p>The class starts PostgreSQL once per test JVM, with Testcontainers or on the server
 * {@code exeris.it.postgres.url} names. As the server's administrative login it creates a role
 * that is neither a superuser nor allowed to bypass row-level security, and a database that role
 * owns. As that role it applies every generated migration, each file as one statement, and the
 * kernel then connects as the same role with row-level security on. It never sets the kernel's
 * {@code rlsAllowBypassRole}, so the kernel refuses a bypassing role itself.
 *
 * <p>The class is the only emitted file that imports Testcontainers. Without Docker and without a
 * server URL the first boot fails, and every later call rethrows that failure: a skipped isolation
 * test would report the same green as a passing one.
 *
 * <p>The image digest is a literal. The role's name and password, the database's name and the port
 * are made at test runtime.
 *
 * @since 0.12
 */
final class KernelPostgresApplicationUnderTest {

    private static final String PACKAGE_TESTCONTAINERS = "org.testcontainers";
    private static final ClassName POSTGRES_CONTAINER =
            ClassName.get(PACKAGE_TESTCONTAINERS + ".postgresql", "PostgreSQLContainer");
    private static final ClassName DOCKER_IMAGE_NAME = ClassName.get(PACKAGE_TESTCONTAINERS + ".utility",
            "DockerImageName");
    private static final ClassName DOCKER_CLIENT_FACTORY = ClassName.get(PACKAGE_TESTCONTAINERS,
            "DockerClientFactory");
    private static final String SET_PROPERTY = "$T.setProperty($S, $S)";
    private static final ClassName PROPERTIES = ClassName.get("java.util", "Properties");
    private static final ClassName SECURE_RANDOM = ClassName.get("java.security", "SecureRandom");
    private static final ClassName BIG_INTEGER = ClassName.get("java.math", "BigInteger");

    private KernelPostgresApplicationUnderTest() {
    }

    /**
     * The {@code ApplicationUnderTest} of a build with a tenant-partitioned entity: it boots the
     * application on PostgreSQL after applying {@code migrations} in the order given. The same
     * arguments give the same type.
     *
     * @param packageName the {@code testsupport} package
     * @param basePackage the build's base package, which holds the {@code Application}
     * @param migrations  the classpath resource of every generated migration, in version order
     * @param security    whether some route demands a verified identity, which adds the key server
     * @return the type
     */
    static TypeSpec build(String packageName, String basePackage, List<String> migrations, boolean security) {
        ClassName self = ClassName.get(packageName, APPLICATION_UNDER_TEST);
        TypeSpec.Builder type = KernelScaffold.publicClass(APPLICATION_UNDER_TEST)
                .addModifiers(Modifier.FINAL)
                .addJavadoc("Boots the generated application once per test JVM for the generated integration\n")
                .addJavadoc("tests, on PostgreSQL (ADR-058 Amendment 2).\n")
                .addJavadoc("<p>The first call to {@link #baseUri()} reserves a loopback port and gets a\n")
                .addJavadoc("PostgreSQL server: the one {@code -D$L} names, or a container Testcontainers\n",
                        POSTGRES_URL_PROPERTY)
                .addJavadoc("starts. As the server's administrative login it creates a role that is neither a\n")
                .addJavadoc("superuser nor allowed to bypass row-level security, and a database that role owns.\n")
                .addJavadoc("As that role it applies every generated migration, and the kernel then connects as the\n")
                .addJavadoc("same role with row-level security on. The application runs on a daemon thread until a\n")
                .addJavadoc("request to a path no route serves is answered with anything but {@code 503}. The\n")
                .addJavadoc("properties it set are restored once the kernel has read them. {@code -D$L=<class>}\n",
                        APPLICATION_PROPERTY)
                .addJavadoc("boots another class, such as a subclass of {@code Application} that overrides a hook.\n")
                .addJavadoc("<p>With no server URL and no Docker the first call throws, naming three ways out.\n")
                .addJavadoc("Against a named server, the database and the role are dropped on {@link #stop()} and\n")
                .addJavadoc("when the JVM exits.\n")
                .addJavadoc(DO_NOT_EDIT);

        type.addField(constant(STRING, "DEFAULT_APPLICATION", CodeBlock.of("$S", basePackage + ".Application"),
                "The class booted unless {@code -D" + APPLICATION_PROPERTY + "} names another."));
        type.addField(constant(STRING, "APPLICATION_PROPERTY", CodeBlock.of("$S", APPLICATION_PROPERTY),
                "The system property that names the class to boot."));
        type.addField(constant(STRING, "POSTGRES_URL_PROPERTY", CodeBlock.of("$S", POSTGRES_URL_PROPERTY),
                "The system property that names the server's JDBC URL, which turns Testcontainers off."));
        type.addField(constant(STRING, "POSTGRES_USERNAME_PROPERTY", CodeBlock.of("$S", POSTGRES_USERNAME_PROPERTY),
                "The system property that names the administrative login of the server."));
        type.addField(constant(STRING, "POSTGRES_PASSWORD_PROPERTY", CodeBlock.of("$S", POSTGRES_PASSWORD_PROPERTY),
                "The system property that holds the administrative login's password."));
        type.addField(constant(STRING, "POSTGRES_IMAGE_PROPERTY", CodeBlock.of("$S", POSTGRES_IMAGE_PROPERTY),
                "The system property that names the image Testcontainers starts."));
        type.addField(constant(STRING, "DEFAULT_POSTGRES_IMAGE", CodeBlock.of("$S", POSTGRES_IMAGE),
                "The image Testcontainers starts unless {@code -D" + POSTGRES_IMAGE_PROPERTY + "} names another."));
        type.addField(privateConstant(STRING, "LOOPBACK", CodeBlock.of("$S", LOOPBACK)));
        type.addField(privateConstant(STRING, "READINESS_PATH", CodeBlock.of("$S", "/exeris-it-readiness")));
        type.addField(privateConstant(DURATION, "BOOT_TIMEOUT", CodeBlock.of("$T.ofSeconds(60)", DURATION)));
        type.addField(privateConstant(DURATION, "STOP_TIMEOUT", CodeBlock.of("$T.ofSeconds(75)", DURATION)));
        type.addField(privateConstant(ArrayTypeName.of(STRING), "MIGRATIONS", stringArray(migrations)));
        type.addField(privateConstant(ArrayTypeName.of(STRING), "PROPERTIES",
                stringArray(KernelIntegrationSupportGenerator.properties(security))));
        type.addField(privateConstant(ClassName.get(Object.class), "LOCK", CodeBlock.of("new Object()")));
        type.addField(privateConstant(ParameterizedTypeName.get(ATOMIC_REFERENCE, ClassName.get(Throwable.class)),
                "FAILURE", CodeBlock.of("new $T<>()", ATOMIC_REFERENCE)));
        type.addField(FieldSpec.builder(STRING, "baseUri", Modifier.PRIVATE, Modifier.STATIC).build());
        type.addField(FieldSpec.builder(Throwable.class, "bootFailure", Modifier.PRIVATE, Modifier.STATIC)
                .addJavadoc("Why the boot failed; every later {@link #baseUri()} rethrows it instead of booting\n")
                .addJavadoc("again, so a failed boot costs the run one boot timeout, not one per test.\n")
                .build());
        type.addField(FieldSpec.builder(THREAD, "application", Modifier.PRIVATE, Modifier.STATIC).build());
        type.addField(FieldSpec.builder(POSTGRES_CONTAINER, "container", Modifier.PRIVATE, Modifier.STATIC)
                .addJavadoc("The container this class started, or {@code null} against a named server.\n")
                .build());
        type.addField(FieldSpec.builder(STRING, "serverUrl", Modifier.PRIVATE, Modifier.STATIC)
                .addJavadoc("The server's JDBC URL, as the administrative login connects to it.\n")
                .build());
        type.addField(FieldSpec.builder(STRING, "serverUser", Modifier.PRIVATE, Modifier.STATIC).build());
        type.addField(FieldSpec.builder(STRING, "serverPassword", Modifier.PRIVATE, Modifier.STATIC).build());
        type.addField(FieldSpec.builder(STRING, "databaseName", Modifier.PRIVATE, Modifier.STATIC).build());
        type.addField(FieldSpec.builder(STRING, "roleName", Modifier.PRIVATE, Modifier.STATIC).build());
        type.addField(FieldSpec.builder(STRING, "rolePassword", Modifier.PRIVATE, Modifier.STATIC).build());
        type.addField(FieldSpec.builder(STRING, "databaseUrl", Modifier.PRIVATE, Modifier.STATIC)
                .addJavadoc("The run's database, without a login: the role signs in with its own.\n")
                .build());
        if (security) {
            type.addField(FieldSpec.builder(HTTP_SERVER, "keys", Modifier.PRIVATE, Modifier.STATIC).build());
        }

        type.addMethod(MethodSpec.constructorBuilder().addModifiers(Modifier.PRIVATE).build());
        type.addMethod(KernelIntegrationSupportGenerator.baseUriMethod());
        type.addMethod(connectMethod());
        type.addMethod(stopMethod(security));
        type.addMethod(bootMethod(self, security));
        type.addMethod(KernelIntegrationSupportGenerator.discardMethod(security));
        type.addMethod(KernelIntegrationSupportGenerator.runMethod());
        type.addMethod(KernelIntegrationSupportGenerator.awaitComposedMethod());
        type.addMethod(prepareDatabaseMethod());
        type.addMethod(startContainerMethod());
        type.addMethod(applyMigrationsMethod());
        type.addMethod(KernelIntegrationSupportGenerator.readMethod(self));
        type.addMethod(connectToServerMethod());
        type.addMethod(dropDatabaseMethod());
        type.addMethod(withDatabaseMethod());
        type.addMethod(withoutCredentialsMethod());
        type.addMethod(randomTokenMethod());
        type.addMethod(KernelIntegrationSupportGenerator.reserveLoopbackPortMethod());
        type.addMethod(KernelIntegrationSupportGenerator.snapshotMethod());
        type.addMethod(KernelIntegrationSupportGenerator.restoreMethod());
        if (security) {
            type.addMethod(KernelIntegrationSupportGenerator.serveKeysMethod(
                    ClassName.get(packageName, INTEGRATION_TOKENS)));
        }
        return type.build();
    }

    private static MethodSpec connectMethod() {
        return MethodSpec.methodBuilder("connect")
                .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .returns(CONNECTION)
                .addException(SQL_EXCEPTION)
                .addJavadoc("Opens a new connection to the run's database, as the run's role.\n")
                .addJavadoc("<p>The role is neither a superuser nor allowed to bypass row-level security, so what a\n")
                .addJavadoc("query sees is what the application sees. The first call boots the application.\n")
                .addJavadoc("@return the connection, which the caller closes\n")
                .addJavadoc("@throws SQLException if the connection cannot be opened\n")
                .addJavadoc("@throws AssertionError if the application failed to boot\n")
                .addCode("""
                        baseUri();
                        $T login = new $T();
                        login.setProperty("user", roleName);
                        login.setProperty("password", rolePassword);
                        return $T.getConnection(databaseUrl, login);
                        """, PROPERTIES, PROPERTIES, DRIVER_MANAGER)
                .build();
    }

    private static MethodSpec stopMethod(boolean security) {
        MethodSpec.Builder method = MethodSpec.methodBuilder("stop")
                .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .addException(InterruptedException.class)
                .addJavadoc("Stops the application and releases its database, for a caller that runs the tests\n")
                .addJavadoc("in-process; the next {@link #baseUri()} boots a fresh one.\n")
                .addJavadoc("@throws InterruptedException if interrupted while waiting for it to stop\n")
                .beginControlFlow("synchronized (LOCK)")
                .beginControlFlow("if (application != null)")
                .addStatement("application.interrupt()")
                .addStatement("application.join(STOP_TIMEOUT.toMillis())")
                .addStatement("application = null")
                .endControlFlow();
        if (security) {
            method.beginControlFlow("if (keys != null)")
                    .addStatement("keys.stop(0)")
                    .addStatement("keys = null")
                    .endControlFlow();
        }
        return method.addStatement("baseUri = null")
                .addStatement("bootFailure = null")
                .addStatement("FAILURE.set(null)")
                .beginControlFlow("if (container != null)")
                .addStatement("container.stop()")
                .addStatement("container = null")
                .nextControlFlow("else if (databaseName != null)")
                .addStatement("dropDatabase(serverUrl, serverUser, serverPassword, databaseName, roleName)")
                .endControlFlow()
                .addStatement("databaseName = null")
                .endControlFlow()
                .build();
    }

    private static MethodSpec bootMethod(ClassName self, boolean security) {
        CodeBlock.Builder body = CodeBlock.builder()
                .addStatement("FAILURE.set(null)")
                .addStatement("int port = reserveLoopbackPort()")
                .addStatement("$T applicationClass = $T.getProperty(APPLICATION_PROPERTY, DEFAULT_APPLICATION)",
                        STRING, SYSTEM)
                .addStatement("prepareDatabase()")
                .addStatement("$T<$T, $T> previous = snapshot()", KernelIntegrationSupportGenerator.MAP, STRING,
                        STRING)
                .beginControlFlow("try")
                .addStatement(SET_PROPERTY, SYSTEM, "exeris.http.mode", "SERVER")
                .addStatement("$T.setProperty($S, LOOPBACK)", SYSTEM, "exeris.http.bindHost")
                .addStatement("$T.setProperty($S, $T.toString(port))", SYSTEM, "exeris.http.port", Integer.class)
                .addStatement(SET_PROPERTY, SYSTEM, "http.mode", "SERVER")
                .addStatement("$T.setProperty($S, LOOPBACK)", SYSTEM, "http.bindHost")
                .addStatement("$T.setProperty($S, $T.toString(port))", SYSTEM, "http.port", Integer.class)
                .addStatement("$T.setProperty($S, databaseUrl)", SYSTEM, "exeris.persistence.jdbcUrl")
                .addStatement("$T.setProperty($S, roleName)", SYSTEM, "exeris.persistence.username")
                .addStatement("$T.setProperty($S, rolePassword)", SYSTEM, "exeris.persistence.password")
                .addStatement(SET_PROPERTY, SYSTEM, "exeris.persistence.rlsEnabled", "true")
                .addStatement(SET_PROPERTY, SYSTEM, "exeris.persistence.runMigrations", "true");
        if (security) {
            body.addStatement("keys = serveKeys()")
                    .addStatement("$T.setProperty($S,\n$S + LOOPBACK + $S + keys.getAddress().getPort() + $S)",
                            SYSTEM, "exeris.security.jwks.uri", "http://", ":", "/jwks")
                    .addStatement("$T.setProperty($S, $T.ISSUER)", SYSTEM, "exeris.security.jwt.issuer",
                            ClassName.get(self.packageName(), INTEGRATION_TOKENS))
                    .addStatement("$T.setProperty($S, $T.AUDIENCE)", SYSTEM, "exeris.security.jwt.audience",
                            ClassName.get(self.packageName(), INTEGRATION_TOKENS));
        }
        body.addStatement("$T thread = $T.ofPlatform().daemon().name($S).unstarted(() -> run(applicationClass))",
                        THREAD, THREAD, "exeris-it-application")
                .addStatement("thread.setContextClassLoader($T.class.getClassLoader())", self)
                .addStatement("thread.start()")
                .addStatement("application = thread")
                .addStatement("awaitComposed(thread, port)")
                .nextControlFlow("catch ($T | $T e)", RuntimeException.class, Error.class)
                .addStatement("discard()")
                .addStatement("throw e")
                .nextControlFlow("finally")
                .addStatement("restore(previous)")
                .endControlFlow()
                .addStatement("return \"http://\" + LOOPBACK + \":\" + port");
        return MethodSpec.methodBuilder("boot")
                .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                .returns(STRING)
                .addCode(body.build())
                .build();
    }

    private static MethodSpec prepareDatabaseMethod() {
        return MethodSpec.methodBuilder("prepareDatabase")
                .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                .addJavadoc("Gets the server, creates the run's role and database on it, and applies the\n")
                .addJavadoc("generated migrations as that role.\n")
                .addCode("""
                        String url = $T.getProperty(POSTGRES_URL_PROPERTY, "");
                        boolean named = !url.isBlank();
                        if (named) {
                            serverUrl = url.strip();
                            serverUser = $T.getProperty(POSTGRES_USERNAME_PROPERTY);
                            serverPassword = $T.getProperty(POSTGRES_PASSWORD_PROPERTY);
                        } else {
                            startContainer();
                        }
                        String suffix = $T.toUnsignedString($T.nanoTime(), 36);
                        databaseName = "exeris_it_" + suffix;
                        roleName = "exeris_it_" + suffix;
                        rolePassword = randomToken();
                        databaseUrl = withDatabase(withoutCredentials(serverUrl), databaseName);
                        if (named) {
                            String url0 = serverUrl;
                            String user0 = serverUser;
                            String password0 = serverPassword;
                            String database0 = databaseName;
                            String role0 = roleName;
                            Runtime.getRuntime().addShutdownHook(new $T(() -> {
                                try {
                                    dropDatabase(url0, user0, password0, database0, role0);
                                } catch (RuntimeException e) {
                                    $T.getLogger(ApplicationUnderTest.class.getName())
                                            .log($T.WARNING, "dropping " + database0 + " failed", e);
                                }
                            }, "exeris-it-drop-database"));
                        }
                        try ($T server = connectToServer(serverUrl, serverUser, serverPassword);
                             $T statement = server.createStatement()) {
                            statement.execute("CREATE ROLE " + roleName + " LOGIN NOSUPERUSER NOBYPASSRLS"
                                    + " NOCREATEDB NOCREATEROLE PASSWORD '" + rolePassword + "'");
                            statement.execute("CREATE DATABASE " + databaseName + " OWNER " + roleName);
                            statement.execute("REVOKE CONNECT ON DATABASE " + databaseName + " FROM PUBLIC");
                        } catch ($T e) {
                            throw new IllegalStateException("creating the run's role and database on "
                                    + withoutCredentials(serverUrl) + " failed: " + e.getMessage()
                                    + ". The server must be reachable, and the administrative login must be"
                                    + " a superuser, or hold CREATEROLE and CREATEDB"
                                    + " and be allowed to SET ROLE to the roles it creates", e);
                        }
                        applyMigrations();
                        """, SYSTEM, SYSTEM, SYSTEM, Long.class, SYSTEM, THREAD, SYSTEM,
                        KernelScaffold.LOGGER_LEVEL, CONNECTION, STATEMENT, SQL_EXCEPTION)
                .build();
    }

    private static MethodSpec startContainerMethod() {
        return MethodSpec.methodBuilder("startContainer")
                .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                .addJavadoc("Starts the container. The image is built as a substitute for {@code postgres}: the\n")
                .addJavadoc("pinned reference and a mirror's name are neither, to Testcontainers.\n")
                .addJavadoc("@throws AssertionError if Docker is not available\n")
                .addCode("""
                        if (!$T.instance().isDockerAvailable()) {
                            throw new AssertionError("no PostgreSQL server for the integration tests: Docker is not"
                                    + " available and -D" + POSTGRES_URL_PROPERTY + " is not set. Start Docker, set"
                                    + " -D" + POSTGRES_URL_PROPERTY + "=jdbc:postgresql://host:port/database (with"
                                    + " -D" + POSTGRES_USERNAME_PROPERTY + " and -D" + POSTGRES_PASSWORD_PROPERTY
                                    + "), or skip the integration tests with -DskipITs");
                        }
                        $T image = $T.parse($T.getProperty(POSTGRES_IMAGE_PROPERTY, DEFAULT_POSTGRES_IMAGE))
                                .asCompatibleSubstituteFor("postgres");
                        $T started = new $T(image);
                        started.start();
                        container = started;
                        serverUrl = started.getJdbcUrl();
                        serverUser = started.getUsername();
                        serverPassword = started.getPassword();
                        """, DOCKER_CLIENT_FACTORY, DOCKER_IMAGE_NAME, DOCKER_IMAGE_NAME, SYSTEM, POSTGRES_CONTAINER,
                        POSTGRES_CONTAINER)
                .build();
    }

    private static MethodSpec applyMigrationsMethod() {
        return MethodSpec.methodBuilder("applyMigrations")
                .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                .addJavadoc("Applies each generated migration as the run's role, as one statement, as written.\n")
                .addCode("""
                        $T login = new $T();
                        login.setProperty("user", roleName);
                        login.setProperty("password", rolePassword);
                        try ($T connection = $T.getConnection(databaseUrl, login);
                             $T statement = connection.createStatement()) {
                            for (String migration : MIGRATIONS) {
                                statement.execute(read(migration));
                            }
                        } catch ($T e) {
                            throw new IllegalStateException("applying the generated migrations to " + databaseUrl
                                    + " failed", e);
                        }
                        """, PROPERTIES, PROPERTIES, CONNECTION, DRIVER_MANAGER, STATEMENT, SQL_EXCEPTION)
                .build();
    }

    private static MethodSpec dropDatabaseMethod() {
        return MethodSpec.methodBuilder("dropDatabase")
                .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                .addParameter(STRING, "url")
                .addParameter(STRING, "user")
                .addParameter(STRING, "password")
                .addParameter(STRING, "database")
                .addParameter(STRING, "role")
                .addJavadoc("Drops the run's database, whatever still connects to it, and its role.\n")
                .addJavadoc("@throws IllegalStateException if the server cannot be reached or refuses\n")
                .addCode("""
                        try ($T server = connectToServer(url, user, password);
                             $T statement = server.createStatement()) {
                            statement.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
                            statement.execute("DROP ROLE IF EXISTS " + role);
                        } catch ($T e) {
                            throw new IllegalStateException("dropping " + database + " on "
                                    + withoutCredentials(url) + " failed", e);
                        }
                        """, CONNECTION, STATEMENT, SQL_EXCEPTION)
                .build();
    }

    private static MethodSpec connectToServerMethod() {
        return MethodSpec.methodBuilder("connectToServer")
                .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                .returns(CONNECTION)
                .addException(SQL_EXCEPTION)
                .addParameter(STRING, "url")
                .addParameter(STRING, "user")
                .addParameter(STRING, "password")
                .addJavadoc("Opens a connection to a server as its administrative login: the given login when\n")
                .addJavadoc("one is set, else the login the URL carries.\n")
                .addCode("""
                        $T login = new $T();
                        if (user != null) {
                            login.setProperty("user", user);
                        }
                        if (password != null) {
                            login.setProperty("password", password);
                        }
                        return $T.getConnection(url, login);
                        """, PROPERTIES, PROPERTIES, DRIVER_MANAGER)
                .build();
    }

    private static MethodSpec withDatabaseMethod() {
        return MethodSpec.methodBuilder("withDatabase")
                .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                .returns(STRING)
                .addParameter(STRING, "url")
                .addParameter(STRING, "database")
                .addJavadoc("Returns the JDBC URL with its database replaced.\n")
                .addCode("""
                        int authority = url.indexOf("//") + 2;
                        int slash = url.indexOf('/', authority);
                        int query = url.indexOf('?');
                        String head = slash < 0 ? (query < 0 ? url : url.substring(0, query)) : url.substring(0, slash);
                        String tail = query < 0 ? "" : url.substring(query);
                        return head + "/" + database + tail;
                        """)
                .build();
    }

    private static MethodSpec withoutCredentialsMethod() {
        return MethodSpec.methodBuilder("withoutCredentials")
                .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                .returns(STRING)
                .addParameter(STRING, "url")
                .addJavadoc("Returns the JDBC URL without its {@code user} and {@code password} parameters: the\n")
                .addJavadoc("driver lets a URL parameter override the login it is handed.\n")
                .addCode("""
                        int query = url.indexOf('?');
                        if (query < 0) {
                            return url;
                        }
                        StringBuilder kept = new StringBuilder();
                        for (String parameter : url.substring(query + 1).split("&")) {
                            if (!parameter.isEmpty() && !parameter.startsWith("user=")
                                    && !parameter.startsWith("password=")) {
                                kept.append(kept.isEmpty() ? "?" : "&").append(parameter);
                            }
                        }
                        return url.substring(0, query) + kept;
                        """)
                .build();
    }

    private static MethodSpec randomTokenMethod() {
        return MethodSpec.methodBuilder("randomToken")
                .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                .returns(STRING)
                .addJavadoc("Returns a password made at test runtime, of letters and digits only.\n")
                .addStatement("return new $T(130, new $T()).toString(32)", BIG_INTEGER, SECURE_RANDOM)
                .build();
    }
}
