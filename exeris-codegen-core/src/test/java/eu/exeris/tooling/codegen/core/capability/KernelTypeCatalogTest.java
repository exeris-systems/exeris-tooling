package eu.exeris.tooling.codegen.core.capability;

import eu.exeris.tooling.codegen.core.capability.KernelTypeCatalog.Classpath;
import eu.exeris.tooling.codegen.core.capability.KernelTypeCatalog.Presence;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("KernelTypeCatalog")
class KernelTypeCatalogTest {

    private static final String TYPE = "eu.exeris.kernel.spi.persistence.TransactionalExecutor";
    private static final String CLASS_FILE = "eu/exeris/kernel/spi/persistence/TransactionalExecutor.class";

    @TempDir
    Path dir;

    private Path jarWith(String entry) throws IOException {
        Path jar = dir.resolve("kernel-spi.jar");
        try (OutputStream out = Files.newOutputStream(jar); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry(entry));
            zip.write(new byte[] {1});
            zip.closeEntry();
        }
        return jar;
    }

    @Test
    @DisplayName("only the kernel SPI package and its subpackages are the kernel namespace")
    void namespace() {
        assertThat(KernelTypeCatalog.isKernelType(TYPE)).isTrue();
        assertThat(KernelTypeCatalog.isKernelType("eu.exeris.kernel.spi.Sub")).isTrue();
        assertThat(KernelTypeCatalog.isKernelType("eu.exeris.kernel.core.Thing")).isFalse();
        assertThat(KernelTypeCatalog.isKernelType("eu.exeris.kernel.spix.Thing")).isFalse();
        assertThat(KernelTypeCatalog.isKernelType("eu.exeris.kernel.spi")).isFalse();
        assertThat(KernelTypeCatalog.isKernelType(null)).isFalse();
    }

    @Test
    @DisplayName("a class file in a jar is present, a missing one is absent")
    void jar() throws IOException {
        Path jar = jarWith(CLASS_FILE);
        KernelTypeCatalog catalog = KernelTypeCatalog.ofClasspath(() -> List.of(jar));

        assertThat(catalog.presence(TYPE)).isEqualTo(Presence.PRESENT);
        assertThat(catalog.presence("eu.exeris.kernel.spi.persistence.Missing")).isEqualTo(Presence.ABSENT);
    }

    @Test
    @DisplayName("a class file under a directory entry is present")
    void directory() throws IOException {
        Path file = dir.resolve(CLASS_FILE);
        Files.createDirectories(file.getParent());
        Files.write(file, new byte[] {1});

        assertThat(KernelTypeCatalog.ofClasspath(() -> List.of(dir)).presence(TYPE)).isEqualTo(Presence.PRESENT);
    }

    @Test
    @DisplayName("a member type is found by its canonical name")
    void memberType() throws IOException {
        Path jar = jarWith("eu/exeris/kernel/spi/persistence/TransactionalExecutor$ReadSession.class");

        assertThat(KernelTypeCatalog.ofClasspath(() -> List.of(jar)).presence(TYPE + ".ReadSession"))
                .isEqualTo(Presence.PRESENT);
    }

    @Test
    @DisplayName("an empty classpath is unverifiable, not absent")
    void emptyClasspath() {
        assertThat(KernelTypeCatalog.ofClasspath(List::of).presence(TYPE)).isEqualTo(Presence.UNVERIFIABLE);
        assertThat(KernelTypeCatalog.UNAVAILABLE.presence(TYPE)).isEqualTo(Presence.UNVERIFIABLE);
    }

    @Test
    @DisplayName("the classpath is read once")
    void readOnce() throws IOException {
        Path jar = jarWith(CLASS_FILE);
        AtomicInteger reads = new AtomicInteger();
        KernelTypeCatalog catalog = KernelTypeCatalog.ofClasspath(() -> {
            reads.incrementAndGet();
            return List.of(jar);
        });

        assertThat(reads).hasValue(0);
        assertThat(catalog.presence(TYPE)).isEqualTo(Presence.PRESENT);
        assertThat(catalog.presence(TYPE)).isEqualTo(Presence.PRESENT);
        assertThat(reads).hasValue(1);
    }

    @Test
    @DisplayName("a complete classpath without the type answers absent")
    void completeAndAbsent() throws IOException {
        Path jar = jarWith("eu/exeris/kernel/spi/Other.class");

        assertThat(KernelTypeCatalog.ofResolution(() -> new Classpath(List.of(jar), List.of())).presence(TYPE))
                .isEqualTo(Presence.ABSENT);
    }

    @Test
    @DisplayName("an incomplete classpath without the type is unverifiable, never absent")
    void incompleteAndAbsent() throws IOException {
        Path jar = jarWith("eu/exeris/kernel/spi/Other.class");
        KernelTypeCatalog catalog = KernelTypeCatalog.ofResolution(
                () -> new Classpath(List.of(jar), List.of("eu.exeris:exeris-kernel-spi:1.0")));

        assertThat(catalog.presence(TYPE)).isEqualTo(Presence.UNVERIFIABLE);
    }

    @Test
    @DisplayName("an incomplete classpath still reports a type found on the entries that resolved")
    void incompleteAndPresent() throws IOException {
        Path jar = jarWith(CLASS_FILE);
        KernelTypeCatalog catalog = KernelTypeCatalog.ofResolution(
                () -> new Classpath(List.of(jar), List.of("com.acme:other:1.0")));

        assertThat(catalog.presence(TYPE)).isEqualTo(Presence.PRESENT);
    }

    @Test
    @DisplayName("an incomplete classpath with nothing resolved is unverifiable")
    void incompleteAndEmpty() {
        assertThat(KernelTypeCatalog.ofResolution(() -> new Classpath(List.of(), List.of("a:b:1"))).presence(TYPE))
                .isEqualTo(Presence.UNVERIFIABLE);
    }

    @Test
    @DisplayName("an unreadable entry makes the answer unverifiable, not absent")
    void unreadableEntry() throws IOException {
        Path notAJar = dir.resolve("broken.jar");
        Files.writeString(notAJar, "not a zip");

        assertThat(KernelTypeCatalog.ofClasspath(() -> List.of(notAJar)).presence(TYPE))
                .isEqualTo(Presence.UNVERIFIABLE);
    }

    @Test
    @DisplayName("a missing entry makes the answer unverifiable, not absent")
    void missingEntry() throws IOException {
        Path jar = jarWith("eu/exeris/kernel/spi/Other.class");

        assertThat(KernelTypeCatalog.ofClasspath(() -> List.of(dir.resolve("gone.jar"), jar)).presence(TYPE))
                .isEqualTo(Presence.UNVERIFIABLE);
    }

    @Test
    @DisplayName("the type found beside an unreadable entry is present")
    void presentBesideUnreadableEntry() throws IOException {
        Path notAJar = dir.resolve("broken.jar");
        Files.writeString(notAJar, "not a zip");
        Path jar = jarWith(CLASS_FILE);

        assertThat(KernelTypeCatalog.ofClasspath(() -> List.of(notAJar, jar)).presence(TYPE))
                .isEqualTo(Presence.PRESENT);
    }
}
