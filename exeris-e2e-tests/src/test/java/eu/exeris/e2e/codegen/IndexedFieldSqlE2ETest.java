package eu.exeris.e2e.codegen;

import eu.exeris.e2e.codegen.compile.ProcessorCompiler;
import eu.exeris.tooling.codegen.java.CodegenPipeline;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Annotation to SQL for {@code @Field(indexed)}: the create-table migration indexes a field that
 * sets it, once per column, and indexes no {@code List} column.
 *
 * <p>Sibling of {@link SystemFieldSqlE2ETest}: processor tests assert the metadata JSON and
 * generator tests run on hand-built metadata, so this seam is covered by neither.
 */
@Tag("e2e")
@Tag("codegen")
@DisplayName("@Field(indexed) -> SQL e2e: the migration indexes the field, and no List column")
class IndexedFieldSqlE2ETest {

    @TempDir
    static Path workspace;

    private static String createCatalogs;

    @BeforeAll
    static void generateTheSchema() throws IOException {
        Path classes = workspace.resolve("target/classes");
        Path generated = workspace.resolve("src/main/generated/java");
        ProcessorCompiler.compile(workspace.resolve("src"), classes, null, sources());
        CodegenPipeline.createDefault().run(classes.resolve("exeris-metadata"), generated, "com.shop");
        createCatalogs = migration(generated);
    }

    @Test
    @DisplayName("an indexed field is indexed, and a field that is also unique is indexed once")
    void indexedFieldIsIndexed() {
        assertThat(createCatalogs)
                .contains("CREATE INDEX IF NOT EXISTS idx_catalogs_sku ON catalogs(sku);")
                .containsOnlyOnce("idx_catalogs_code");
    }

    @Test
    @DisplayName("a field that sets no index flag is not indexed")
    void plainFieldIsNotIndexed() {
        assertThat(createCatalogs).doesNotContain("idx_catalogs_note");
    }

    @Test
    @DisplayName("a List column is not indexed, with or without indexed = true")
    void listColumnIsNotIndexed() {
        assertThat(createCatalogs)
                .contains("related_ids TEXT")
                .contains("tags TEXT")
                .doesNotContain("idx_catalogs_related_ids")
                .doesNotContain("idx_catalogs_tags");
    }

    /** The one emitted create-table migration of the fixture. */
    static String migration(Path generated) throws IOException {
        try (Stream<Path> files = Files.walk(generated.resolve("db/migration"))) {
            Path file = files.filter(p -> p.getFileName().toString().contains("__create_catalogs"))
                    .filter(p -> p.toString().endsWith(".sql"))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("no create_catalogs migration"));
            return Files.readString(file);
        }
    }

    static Map<String, String> sources() {
        return Map.of("com/shop/domain/Catalog.java",
                """
                package com.shop.domain;

                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.Field;

                @ExerisDomain(module = "shop", path = "/catalogs")
                public class Catalog {

                    private java.util.UUID id;
                    public java.util.UUID getId() { return id; }
                    public void setId(java.util.UUID id) { this.id = id; }

                    @Field(label = "Sku", indexed = true)
                    private String sku;
                    public String getSku() { return sku; }
                    public void setSku(String sku) { this.sku = sku; }

                    @Field(label = "Code", unique = true, indexed = true)
                    private String code;
                    public String getCode() { return code; }
                    public void setCode(String code) { this.code = code; }

                    @Field(label = "Note")
                    private String note;
                    public String getNote() { return note; }
                    public void setNote(String note) { this.note = note; }

                    @Field(label = "Related", indexed = true)
                    private java.util.List<java.util.UUID> relatedIds;
                    public java.util.List<java.util.UUID> getRelatedIds() { return relatedIds; }
                    public void setRelatedIds(java.util.List<java.util.UUID> relatedIds) { this.relatedIds = relatedIds; }

                    private java.util.List<String> tags;
                    public java.util.List<String> getTags() { return tags; }
                    public void setTags(java.util.List<String> tags) { this.tags = tags; }
                }
                """);
    }
}
