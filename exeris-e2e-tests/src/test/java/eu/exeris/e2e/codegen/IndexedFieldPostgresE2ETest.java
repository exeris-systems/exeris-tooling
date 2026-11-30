package eu.exeris.e2e.codegen;

import eu.exeris.e2e.codegen.compile.ProcessorCompiler;
import eu.exeris.e2e.postgres.PostgresTarget;
import eu.exeris.tooling.codegen.java.CodegenPipeline;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The create-table migration of an entity with {@code @Field(indexed)} fields, applied to a real
 * PostgreSQL: the indexes it names exist, a re-run changes nothing, and a {@code List} column holds
 * more keys than a B-tree entry could.
 */
@Tag("e2e")
@Tag("postgres")
@DisplayName("@Field(indexed) on PostgreSQL (opt-in): the emitted migration applies and indexes the field")
class IndexedFieldPostgresE2ETest {

    private static final String SCHEMA = "exeris_indexed_field_e2e";

    /** More keys than the 69 an indexed {@code List<UUID>} column holds under a B-tree entry limit. */
    private static final int MANY_KEYS = 200;

    @TempDir
    static Path workspace;

    private static Connection admin;

    @BeforeAll
    static void applyTheEmittedMigration() throws IOException, SQLException {
        Path classes = workspace.resolve("target/classes");
        Path generated = workspace.resolve("src/main/generated/java");
        ProcessorCompiler.compile(workspace.resolve("src"), classes, null, IndexedFieldSqlE2ETest.sources());
        CodegenPipeline.createDefault().run(classes.resolve("exeris-metadata"), generated, "com.shop");
        String create = IndexedFieldSqlE2ETest.migration(generated);

        admin = PostgresTarget.required().adminConnection();
        try (Statement st = admin.createStatement()) {
            st.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
            st.execute("CREATE SCHEMA " + SCHEMA);
            st.execute("SET search_path TO " + SCHEMA);
            st.execute(create);
            st.execute(create);
        }
    }

    @AfterAll
    static void dropEverything() throws SQLException {
        if (admin == null) {
            return;
        }
        try (Statement st = admin.createStatement()) {
            st.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        }
        admin.close();
    }

    @Test
    @DisplayName("the indexed field has its index, the plain field and the List columns have none")
    void indexesExistWhereTheRuleSaysSo() throws SQLException {
        Set<String> names = new HashSet<>();
        try (Statement st = admin.createStatement();
             ResultSet rs = st.executeQuery("SELECT indexname FROM pg_indexes WHERE schemaname = '"
                     + SCHEMA + "' AND tablename = 'catalogs'")) {
            while (rs.next()) {
                names.add(rs.getString(1));
            }
        }
        assertThat(names)
                .contains("idx_catalogs_sku", "idx_catalogs_code")
                .doesNotContain("idx_catalogs_note", "idx_catalogs_related_ids", "idx_catalogs_tags");
    }

    @Test
    @DisplayName("a List column of many UUID keys is stored, with and without @Field")
    void listColumnHoldsManyKeys() throws SQLException {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < MANY_KEYS; i++) {
            json.append(i == 0 ? "" : ",").append('"').append(UUID.randomUUID()).append('"');
        }
        json.append(']');
        try (Statement st = admin.createStatement()) {
            st.execute("INSERT INTO catalogs (id, sku, code, related_ids, tags) VALUES ('"
                    + UUID.randomUUID() + "', 'a', 'b', '" + json + "', '" + json + "')");
        }
    }
}
