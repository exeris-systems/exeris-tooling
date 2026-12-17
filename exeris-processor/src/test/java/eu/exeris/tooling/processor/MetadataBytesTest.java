package eu.exeris.tooling.processor;

import com.google.testing.compile.Compilation;
import com.google.testing.compile.JavaFileObjects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.google.testing.compile.Compiler.javac;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Metadata files are UTF-8 with LF lines and are written in one order")
class MetadataBytesTest {

    @TempDir
    Path tmp;

    @Test
    @DisplayName("the compiler's -encoding does not change the bytes of the JSON")
    void utf8UnderAnyEncoding() throws IOException {
        String source = """
                package com.example;

                import eu.exeris.sdk.annotation.ExerisDomain;

                @ExerisDomain(module = "sales", path = "/orders")
                public class Order {
                    private java.util.UUID id;
                    private Status status;
                }
                """;
        String status = """
                package com.example;

                /** Stan zamówienia - łódź. */
                public enum Status { OPEN, CLOSED }
                """;
        byte[] latin2 = compileWithEncoding("ISO-8859-2", source, status);
        byte[] utf8 = compileWithEncoding("UTF-8", source, status);

        assertThat(latin2).isEqualTo(utf8);
        assertThat(new String(latin2, StandardCharsets.UTF_8))
                .contains("Stan zamówienia - łódź.");
    }

    private byte[] compileWithEncoding(String encoding, String order, String status) throws IOException {
        Charset charset = Charset.forName(encoding);
        Path src = Files.createDirectories(tmp.resolve("src-" + encoding).resolve("com/example"));
        Files.writeString(src.resolve("Order.java"), order, charset);
        Files.writeString(src.resolve("Status.java"), status, charset);
        Path out = Files.createDirectories(tmp.resolve("out-" + encoding));
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        StringWriter log = new StringWriter();
        List<String> options = List.of("-encoding", encoding, "-proc:only", "-Aexeris.metadataOnly=true",
                "-cp", System.getProperty("java.class.path"), "-d", out.toString());
        StandardJavaFileManager files = compiler.getStandardFileManager(null, null, charset);
        JavaCompiler.CompilationTask task = compiler.getTask(log, files, null, options, null,
                files.getJavaFileObjects(src.resolve("Order.java"), src.resolve("Status.java")));
        task.setProcessors(List.of(new ExerisDomainProcessor()));
        assertThat(task.call()).as(log.toString()).isTrue();
        return Files.readAllBytes(out.resolve("exeris-metadata/enum_Status.json"));
    }

    @Test
    @DisplayName("the mapper writes no CR when line.separator is CRLF")
    void objectIndenterIsLf() throws Exception {
        Process process = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dline.separator=\r\n", "-cp", System.getProperty("java.class.path"),
                Emit.class.getName()).redirectErrorStream(true).start();
        byte[] bytes = process.getInputStream().readAllBytes();

        assertThat(process.waitFor()).isZero();
        assertThat(new String(bytes, StandardCharsets.UTF_8))
                .isEqualTo("{\n  \"a\" : {\n    \"b\" : [ 1, 2 ]\n  }\n}");
    }

    /** Writes one nested value through the processor's mapper to standard output. */
    public static final class Emit {

        private Emit() {
        }

        public static void main(String[] args) throws IOException {
            ExerisDomainProcessor.createObjectMapper()
                    .writeValue(System.out, Map.of("a", Map.of("b", List.of(1, 2))));
        }
    }

    @Test
    @DisplayName("enum metadata is written in the order of the qualified names")
    void enumsInQualifiedNameOrder() {
        List<JavaFileObject> sources = new ArrayList<>();
        StringBuilder fields = new StringBuilder();
        List<String> expected = new ArrayList<>();
        for (int i = 11; i >= 0; i--) {
            String name = String.format("Kind%02d", i);
            sources.add(JavaFileObjects.forSourceString("com.example." + name,
                    "package com.example; public enum " + name + " { A, B }"));
            fields.append("private ").append(name).append(" f").append(i).append(";\n");
            expected.add(name);
        }
        expected.sort(null);
        sources.add(JavaFileObjects.forSourceString("com.example.Order", """
                package com.example;
                import eu.exeris.sdk.annotation.ExerisDomain;
                @ExerisDomain(module = "sales", path = "/orders")
                public class Order {
                    private java.util.UUID id;
                """ + fields + "}"));

        Compilation compilation = javac()
                .withOptions("-Aexeris.metadataOnly=true", "-Aexeris.verbose=true")
                .withProcessors(new ExerisDomainProcessor())
                .compile(sources);

        List<String> written = compilation.notes().stream()
                .map(d -> d.getMessage(null))
                .filter(m -> m.contains("Generated enum metadata: "))
                .map(m -> m.substring(m.indexOf("Generated enum metadata: ") + "Generated enum metadata: ".length()).trim())
                .toList();
        assertThat(written).containsExactlyElementsOf(expected);
    }
}
