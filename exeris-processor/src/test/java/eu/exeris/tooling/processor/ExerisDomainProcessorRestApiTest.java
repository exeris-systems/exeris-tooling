package eu.exeris.tooling.processor;

import com.google.testing.compile.Compilation;
import com.google.testing.compile.JavaFileObjects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.tools.JavaFileObject;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.google.testing.compile.Compiler.javac;

/**
 * An entity that declares {@code restApi = false} has no handler and no routes, so every
 * declaration only that surface honours is refused (EXT-PROC-1035) and every declaration that
 * only shapes routes or navigation is reported as having no effect (EXT-PROC-1110).
 */
@DisplayName("ExerisDomainProcessor — restApi = false")
class ExerisDomainProcessorRestApiTest {

    private static final String METADATA_ONLY = "-Aexeris.metadataOnly=true";
    private static final String DOMAIN = "@ExerisDomain(module = \"sales\", path = \"/ledgers\", restApi = false";

    private static JavaFileObject entity(String imports, String attributes, String body) {
        return JavaFileObjects.forSourceString("com.example.Ledger", """
                package com.example;

                import eu.exeris.sdk.annotation.ExerisDomain;
                %s

                %s
                public class Ledger {
                    private java.util.UUID id;
                    %s
                }
                """.formatted(imports, DOMAIN + attributes + ")", body));
    }

    private static Compilation compile(JavaFileObject source) {
        return javac().withOptions(METADATA_ONLY).withProcessors(new ExerisDomainProcessor()).compile(source);
    }

    @Test
    @DisplayName("an entity with restApi = false and none of the surface declarations compiles clean")
    void plainEntityCompilesClean() {
        assertThat(compile(entity("", "", ""))).succeededWithoutWarnings();
    }

    @Test
    @DisplayName("@Action on a restApi = false entity is refused with EXT-PROC-1035")
    void actionRefused() {
        Compilation compilation = compile(entity("import eu.exeris.sdk.annotation.Action;", "",
                "@Action(name = \"closeBooks\", label = \"Close\") public void closeBooks() {}"));
        assertThat(compilation).failed();
        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1035: @Action 'closeBooks' on Ledger, "
                + "which declares @ExerisDomain(restApi = false)");
        assertThat(compilation).hadErrorContaining("/ledgers/{id}/actions/close-books");
    }

    @Test
    @DisplayName("realTimeApi = true on a restApi = false entity is refused with EXT-PROC-1035")
    void realTimeApiRefused() {
        Compilation compilation = compile(entity("",
                ", realTimeApi = true, dataScope = ExerisDomain.DataScope.GLOBAL", ""));
        assertThat(compilation).failed();
        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1035: @ExerisDomain(realTimeApi = true) "
                + "on Ledger, which declares restApi = false");
    }

    @Test
    @DisplayName("a @Blob field on a restApi = false entity is refused with EXT-PROC-1035")
    void blobRefused() {
        Compilation compilation = compile(entity(
                "import eu.exeris.kernel.spi.storage.blob.BlobRef;\nimport eu.exeris.sdk.annotation.Blob;",
                ", dataScope = ExerisDomain.DataScope.TENANT",
                "@Blob(container = \"docs\") private BlobRef statement;"));
        assertThat(compilation).failed();
        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1035: @Blob field 'statement' on Ledger, "
                + "which declares @ExerisDomain(restApi = false)");
    }

    @Test
    @DisplayName("internalClient = true on a restApi = false entity is refused with EXT-PROC-1035")
    void internalClientRefused() {
        Compilation compilation = compile(entity("", ", internalClient = true", ""));
        assertThat(compilation).failed();
        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1035: @ExerisDomain(internalClient = true) "
                + "on Ledger, which declares @ExerisDomain(restApi = false)");
    }

    @Test
    @DisplayName("an API saga trigger on a restApi = false entity is refused with EXT-PROC-1035")
    void apiSagaTriggerRefused() {
        Compilation compilation = compile(JavaFileObjects.forSourceString("com.example.Ledger", """
                package com.example;

                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.Saga;
                import eu.exeris.sdk.annotation.SagaStep;

                %s)
                @Saga(name = "Closing",
                        trigger = @Saga.SagaTrigger(type = Saga.SagaTrigger.TriggerType.API))
                public class Ledger {
                    private java.util.UUID id;

                    @SagaStep(order = 1, name = "lock", service = "ledger", command = "Lock")
                    public void lock() {}
                }
                """.formatted(DOMAIN)));
        assertThat(compilation).failed();
        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1035: @Saga.SagaTrigger(type = API) on "
                + "Ledger, which declares @ExerisDomain(restApi = false)");
        assertThat(compilation).hadErrorContaining("POST /ledgers/{id}/saga");
    }

    @Test
    @DisplayName("an EVENT saga trigger on a restApi = false entity is accepted")
    void eventSagaTriggerAccepted() {
        Compilation compilation = compile(JavaFileObjects.forSourceString("com.example.Ledger", """
                package com.example;

                import eu.exeris.sdk.annotation.DomainEvent;
                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.Saga;
                import eu.exeris.sdk.annotation.SagaStep;

                %s)
                @DomainEvent(name = "LedgerOpened", trigger = DomainEvent.Trigger.MANUAL, topic = "ledgers.opened")
                @Saga(name = "Opening",
                        trigger = @Saga.SagaTrigger(type = Saga.SagaTrigger.TriggerType.EVENT,
                                topic = "ledgers.opened"))
                public class Ledger {
                    private java.util.UUID id;

                    @SagaStep(order = 1, name = "seed", service = "ledger", command = "Seed")
                    public void seed() {}
                }
                """.formatted(DOMAIN)));
        assertThat(compilation).succeeded();
    }

    @Test
    @DisplayName("a CREATE, UPDATE, DELETE or ACTION @DomainEvent on a restApi = false entity is refused, once each")
    void handlerPublishedEventsRefused() {
        JavaFileObject source = JavaFileObjects.forSourceString("com.example.Ledger", """
                package com.example;

                import eu.exeris.sdk.annotation.DomainEvent;
                import eu.exeris.sdk.annotation.ExerisDomain;

                @ExerisDomain(module = "sales", path = "/ledgers", restApi = false)
                @DomainEvent(name = "LedgerOpened", topic = "t", trigger = DomainEvent.Trigger.CREATE)
                @DomainEvent(name = "LedgerTouched", topic = "t", trigger = DomainEvent.Trigger.UPDATE)
                @DomainEvent(name = "LedgerClosed", topic = "t", trigger = DomainEvent.Trigger.DELETE)
                @DomainEvent(name = "LedgerManual", topic = "t", trigger = DomainEvent.Trigger.MANUAL)
                public class Ledger {
                    private java.util.UUID id;
                }
                """);
        Compilation compilation = compile(source);
        assertThat(compilation).failed();
        assertThat(compilation).hadErrorCount(3);
        assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1035: @DomainEvent 'LedgerOpened' "
                + "(trigger = CREATE) on Ledger");
        assertThat(compilation).hadErrorContaining("@DomainEvent 'LedgerTouched' (trigger = UPDATE)");
        assertThat(compilation).hadErrorContaining("@DomainEvent 'LedgerClosed' (trigger = DELETE)");
    }

    @Test
    @DisplayName("a MANUAL @DomainEvent on a restApi = false entity is accepted")
    void manualEventAccepted() {
        JavaFileObject source = JavaFileObjects.forSourceString("com.example.Ledger", """
                package com.example;

                import eu.exeris.sdk.annotation.DomainEvent;
                import eu.exeris.sdk.annotation.ExerisDomain;

                @ExerisDomain(module = "sales", path = "/ledgers", restApi = false)
                @DomainEvent(name = "LedgerReconciled", topic = "t", trigger = DomainEvent.Trigger.MANUAL)
                public class Ledger {
                    private java.util.UUID id;
                }
                """);
        assertThat(compile(source)).succeededWithoutWarnings();
    }

    @Test
    @DisplayName("two refused declarations on one entity print both")
    void twoRefusalsPrintBoth() {
        Compilation compilation = compile(entity("import eu.exeris.sdk.annotation.Action;",
                ", internalClient = true",
                "@Action(name = \"close\", label = \"Close\") public void close() {}"));
        assertThat(compilation).failed();
        assertThat(compilation).hadErrorCount(2);
    }

    @Test
    @DisplayName("@RouteAccess, permissions and @NavMenu on a restApi = false entity warn with EXT-PROC-1110")
    void routeDeclarationsWarn() {
        JavaFileObject source = JavaFileObjects.forSourceString("com.example.Ledger", """
                package com.example;

                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.NavMenu;
                import eu.exeris.sdk.annotation.RouteAccess;

                @ExerisDomain(module = "sales", path = "/ledgers", restApi = false, permissions = {"ledger:read"})
                @RouteAccess(RouteAccess.Level.AUTHENTICATED)
                @NavMenu(label = "Ledgers")
                public class Ledger {
                    private java.util.UUID id;
                }
                """);
        Compilation compilation = compile(source);
        assertThat(compilation).succeeded();
        assertThat(compilation).hadWarningCount(3);
        assertThat(compilation).hadWarningContaining("[Exeris] EXT-PROC-1110: @RouteAccess on Ledger has no effect");
        assertThat(compilation).hadWarningContaining("@ExerisDomain.permissions on Ledger has no effect");
        assertThat(compilation).hadWarningContaining("@NavMenu on Ledger has no effect");
    }

    @Test
    @DisplayName("the same declarations on a restApi = true entity are not reported")
    void defaultEntityIsNotReported() {
        JavaFileObject source = JavaFileObjects.forSourceString("com.example.Ledger", """
                package com.example;

                import eu.exeris.sdk.annotation.Action;
                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.NavMenu;

                @ExerisDomain(module = "sales", path = "/ledgers", internalClient = true)
                @NavMenu(label = "Ledgers")
                public class Ledger {
                    private java.util.UUID id;

                    @Action(name = "close", label = "Close")
                    public void close() {}
                }
                """);
        assertThat(compile(source)).succeededWithoutWarnings();
    }
}
