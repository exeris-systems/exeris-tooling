package eu.exeris.tooling.processor;

import com.google.testing.compile.Compilation;
import com.google.testing.compile.JavaFileObjects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.tools.Diagnostic;
import javax.tools.JavaFileObject;
import java.util.List;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.google.testing.compile.Compiler.javac;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Two declarations the generated application cannot honour are refused: a {@code writeOnly}
 * field on an entity with generated routes (EXT-PROC-1039) and an {@code @Action} on a static
 * method (EXT-PROC-1040). Both matter only to a generated application, so
 * {@code -Aexeris.metadataOnly=true} skips them.
 */
@DisplayName("ExerisDomainProcessor — writeOnly fields and static actions")
class ExerisDomainProcessorInertRefusalTest {

    private static final String WRITE_ONLY = "EXT-PROC-1039";
    private static final String STATIC_ACTION = "EXT-PROC-1040";
    private static final String METADATA_ONLY = "-A" + ExerisDomainProcessor.OPTION_METADATA_ONLY + "=true";
    private static final String STRICT = "-Aexeris.strict=true";

    private static JavaFileObject entity(String domainAttributes, String fieldAttributes, String methods) {
        return JavaFileObjects.forSourceString("com.shop.account.domain.Account", """
                package com.shop.account.domain;

                import eu.exeris.sdk.annotation.Action;
                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.Field;
                import java.util.UUID;

                @ExerisDomain(module = "shop", path = "/accounts"%s)
                public class Account {
                    private UUID id;
                    @Field(label = "Secret"%s)
                    private String secret;
                    public UUID getId() { return id; }
                    public void setId(UUID id) { this.id = id; }
                    public String getSecret() { return secret; }
                    public void setSecret(String secret) { this.secret = secret; }
                    %s
                }
                """.formatted(domainAttributes, fieldAttributes, methods));
    }

    private static Compilation compile(JavaFileObject source, String... options) {
        return javac().withOptions(options).withProcessors(new ExerisDomainProcessor()).compile(source);
    }

    private static List<String> messages(Compilation compilation, Diagnostic.Kind kind, String id) {
        return compilation.diagnostics().stream()
                .filter(d -> d.getKind() == kind)
                .map(d -> d.getMessage(null))
                .filter(m -> m.contains(id))
                .toList();
    }

    @Test
    @DisplayName("writeOnly = true on a field of an entity with generated routes is refused on the field")
    void writeOnlyRefused() {
        Compilation compilation = compile(entity("", ", writeOnly = true", ""));

        assertThat(compilation).failed();
        assertThat(compilation).hadErrorCount(1);
        assertThat(messages(compilation, Diagnostic.Kind.ERROR, WRITE_ONLY)).singleElement()
                .satisfies(m -> assertThat(m)
                        .contains("'secret' of Account")
                        .contains("the generated routes of Account would return it")
                        .contains("Remove writeOnly")
                        .contains("or declare restApi = false"));
        assertThat(compilation).hadErrorContaining(WRITE_ONLY).inFile(compilation.sourceFiles().get(0))
                .onLineContaining("@Field(label = \"Secret\"");
    }

    @Test
    @DisplayName("writeOnly = true on an entity that declares restApi = false is accepted")
    void writeOnlyAcceptedWithoutRestApi() {
        assertThat(compile(entity(", restApi = false", ", writeOnly = true", ""))).succeeded();
    }

    @Test
    @DisplayName("writeOnly = false, and a field that does not write writeOnly, are accepted")
    void writeOnlyFalseAccepted() {
        assertThat(compile(entity("", ", writeOnly = false", ""))).succeeded();
        assertThat(compile(entity("", "", ""))).succeeded();
    }

    @Test
    @DisplayName("-Aexeris.metadataOnly=true skips the writeOnly refusal")
    void writeOnlyMetadataOnly() {
        assertThat(compile(entity("", ", writeOnly = true", ""), METADATA_ONLY)).succeeded();
    }

    @Test
    @DisplayName("strict mode reports a refused writeOnly once, as the refusal, and an accepted one as inert")
    void writeOnlyStrictReportsOnce() {
        Compilation refused = compile(entity("", ", writeOnly = true", ""), STRICT);
        assertThat(messages(refused, Diagnostic.Kind.ERROR, WRITE_ONLY)).hasSize(1);
        assertThat(messages(refused, Diagnostic.Kind.WARNING, "@Field.writeOnly")).isEmpty();

        Compilation accepted = compile(entity(", restApi = false", ", writeOnly = true", ""), STRICT);
        assertThat(messages(accepted, Diagnostic.Kind.WARNING, "@Field.writeOnly")).hasSize(1);
    }

    @Test
    @DisplayName("strict mode reports a refused static bulk @Action once, as the refusal, and an instance one as inert")
    void staticBulkActionStrictReportsOnce() {
        Compilation refused = compile(entity("", "", """
                @Action(name = "sweep", label = "Sweep", bulk = true) public static void sweep() {}"""), STRICT);
        assertThat(messages(refused, Diagnostic.Kind.ERROR, STATIC_ACTION)).hasSize(1);
        assertThat(messages(refused, Diagnostic.Kind.WARNING, "@Action.bulk")).isEmpty();

        Compilation accepted = compile(entity("", "", """
                @Action(name = "sweep", label = "Sweep", bulk = true) public void sweep() {}"""), STRICT);
        assertThat(messages(accepted, Diagnostic.Kind.WARNING, "@Action.bulk")).hasSize(1);
    }

    @Test
    @DisplayName("@Action on a static method is refused on the method, naming the fix")
    void staticActionRefused() {
        Compilation compilation = compile(entity("", "", """
                @Action(name = "purge", label = "Purge") public static void purge() {}"""));

        assertThat(compilation).failed();
        assertThat(compilation).hadErrorCount(1);
        assertThat(messages(compilation, Diagnostic.Kind.ERROR, STATIC_ACTION)).singleElement()
                .satisfies(m -> assertThat(m)
                        .contains("@Action 'purge' is on the static method purge(...)")
                        .contains("Make purge an instance method")
                        .contains("method of the application's own service"));
        assertThat(compilation).hadErrorContaining(STATIC_ACTION).inFile(compilation.sourceFiles().get(0))
                .onLineContaining("public static void purge()");
    }

    @Test
    @DisplayName("an instance @Action, a bulk instance @Action and a static method without @Action are accepted")
    void instanceActionAccepted() {
        assertThat(compile(entity("", "", """
                @Action(name = "close", label = "Close") public void close() {}
                @Action(name = "sweep", label = "Sweep", bulk = true) public void sweep() {}
                public static void helper() {}"""))).succeeded();
    }

    @Test
    @DisplayName("-Aexeris.metadataOnly=true skips the static @Action refusal")
    void staticActionMetadataOnly() {
        assertThat(compile(entity("", "", """
                @Action(name = "purge", label = "Purge") public static void purge() {}"""), METADATA_ONLY))
                .succeeded();
    }

    @Test
    @DisplayName("a static @Action on a restApi = false entity is reported by EXT-PROC-1035 alone")
    void staticActionWithoutRestApiReportedOnce() {
        Compilation compilation = compile(entity(", restApi = false", "", """
                @Action(name = "purge", label = "Purge") public static void purge() {}"""));

        assertThat(compilation).hadErrorCount(1);
        assertThat(messages(compilation, Diagnostic.Kind.ERROR, "EXT-PROC-1035")).hasSize(1);
        assertThat(messages(compilation, Diagnostic.Kind.ERROR, STATIC_ACTION)).isEmpty();
    }
}
