package eu.exeris.tooling.codegen.maven;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.exeris.sdk.sourcemodel.mutation.SchemaVersion;
import eu.exeris.sdk.sourcemodel.mutation.SourceDigest;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.stream.Stream;

/**
 * Finds the entities whose metadata was written from a source that has since changed.
 *
 * <p>Each metadata file the annotation processor writes carries a {@code sourceDigest}: the
 * {@link SourceDigest#of} of the entity's compilation-unit text. The digest is a pure function of
 * that text, so it is recomputed here from the source file, without the compiler, and compared.
 *
 * <p>A file counts as stale only when every link of the comparison is certain. The file carries a
 * digest and the {@code schemaVersion} this plugin reads; exactly one source root holds
 * {@code <package>/<entity>.java}; the file decodes in the build's source encoding. Any other case
 * is not a verdict, and the entity is left out.
 */
final class StaleMetadata {

    private static final String SOURCE_DIGEST = "sourceDigest";

    private static final String SCHEMA_VERSION = "schemaVersion";

    private static final String JSON_SUFFIX = ".json";

    private static final String JAVA_SUFFIX = ".java";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private StaleMetadata() {
    }

    /**
     * Lists the entities whose recorded digest differs from their source's.
     *
     * @param metadataDir the directory the processor wrote {@code *.json} to; absent is empty
     * @param sourceRoots the roots hand-written entity sources live under; the generated tree is
     *                    not among them
     * @param encoding    the charset the compiler read the sources with
     * @return the fully-qualified entity names, sorted; empty when nothing is certainly stale
     * @throws IOException when the metadata directory cannot be listed
     */
    static List<String> staleEntities(Path metadataDir, Collection<Path> sourceRoots, Charset encoding)
            throws IOException {
        if (!Files.isDirectory(metadataDir)) {
            return List.of();
        }
        List<Path> files;
        try (Stream<Path> listing = Files.list(metadataDir)) {
            files = listing.filter(p -> p.getFileName().toString().endsWith(JSON_SUFFIX)).sorted().toList();
        }
        List<String> stale = new ArrayList<>();
        for (Path file : files) {
            String entity = staleEntity(file, sourceRoots, encoding);
            if (entity != null) {
                stale.add(entity);
            }
        }
        return stale;
    }

    /** The entity's qualified name when {@code file} is certainly stale, else {@code null}. */
    private static String staleEntity(Path file, Collection<Path> sourceRoots, Charset encoding) {
        JsonNode node;
        try {
            node = MAPPER.readTree(file.toFile());
        } catch (IOException e) {
            return null;
        }
        if (node == null || !node.path(SOURCE_DIGEST).isTextual()
                || !SchemaVersion.isCurrent(node.path(SCHEMA_VERSION).asText(null))) {
            return null;
        }
        String entityName = node.path("entityName").asText("");
        if (entityName.isEmpty()) {
            return null;
        }
        String packageName = node.path("packageName").asText("");
        Path source = locate(sourceRoots, packageName, entityName);
        if (source == null) {
            return null;
        }
        String text;
        try {
            text = encoding.newDecoder().decode(ByteBuffer.wrap(Files.readAllBytes(source))).toString();
        } catch (IOException e) {
            return null;
        }
        if (SourceDigest.of(text).equals(node.get(SOURCE_DIGEST).asText())) {
            return null;
        }
        return packageName.isEmpty() ? entityName : packageName + "." + entityName;
    }

    /** The one source file for the entity across the roots; {@code null} when none or several. */
    private static Path locate(Collection<Path> sourceRoots, String packageName, String entityName) {
        Path relative = Path.of(packageName.replace('.', '/'), entityName + JAVA_SUFFIX);
        Path found = null;
        for (Path root : sourceRoots) {
            Path candidate = root.resolve(relative);
            if (Files.isRegularFile(candidate)) {
                if (found != null) {
                    return null;
                }
                found = candidate;
            }
        }
        return found;
    }
}
