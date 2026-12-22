package eu.exeris.tooling.diagnostics;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The {@link DiagnosticId} registry is a contract with every tool that matches on an identifier,
 * {@code exeris-ai-bridge}'s {@code build:explain_diagnostic} first among them. These tests pin
 * each identifier's value, its format, its uniqueness and its presence in
 * {@code docs/diagnostics.md}, so renumbering, reusing or forgetting to document one fails here.
 */
@DisplayName("DiagnosticId — stable diagnostic identifier registry")
class DiagnosticIdTest {

    /** The regular expression ADR-095 and {@code docs/diagnostics.md} give consumers. */
    private static final Pattern CONSUMER = Pattern.compile("\\[Exeris\\] (EXT-[A-Z]+-\\d{4}): ");

    private static final Map<String, Character> AREA_BLOCK = Map.of("PROC", '1', "PLUG", '2', "GEN", '3', "INIT", '5');

    private static final Pattern TABLE_ROW = Pattern.compile("(?m)^\\|\\s*`(EXT-[A-Z]+-\\d{4})`\\s*\\|");

    private static final String RETIRED_HEADING = "## Retired identifiers";

    private static final Pattern FORMAT = Pattern.compile("EXT-(PROC|PLUG|GEN|INIT)-\\d{4}");

    /**
     * Every identifier, pinned by constant. Adding a constant means adding it here; changing a
     * value fails the test, which is the point — a published identifier does not move.
     */
    private static final Map<DiagnosticId, String> PINNED = pinned();

    private static Map<DiagnosticId, String> pinned() {
        Map<DiagnosticId, String> m = new LinkedHashMap<>();
        m.put(DiagnosticId.ANNOTATION_ON_WRONG_ELEMENT, "EXT-PROC-1001");
        m.put(DiagnosticId.PROCESSING_FAILURE, "EXT-PROC-1002");
        m.put(DiagnosticId.DATA_SCOPE_CONTRADICTS_TENANT_SCOPED, "EXT-PROC-1003");
        m.put(DiagnosticId.PUBLIC_ROUTE_WITH_PERMISSIONS, "EXT-PROC-1004");
        m.put(DiagnosticId.ACTION_PERMISSIONS_ON_INHERITED_PUBLIC_ROUTE, "EXT-PROC-1005");
        m.put(DiagnosticId.UNIVERSE_WITHOUT_OWNER_FIELD, "EXT-PROC-1006");
        m.put(DiagnosticId.UNIVERSE_WITHOUT_SHARED_SCOPE, "EXT-PROC-1007");
        m.put(DiagnosticId.SHARED_SCOPE_WRONG_TYPE, "EXT-PROC-1008");
        m.put(DiagnosticId.SHARED_SCOPE_ON_OWNER_FIELD, "EXT-PROC-1009");
        m.put(DiagnosticId.SHARED_SCOPE_REQUIRED, "EXT-PROC-1010");
        m.put(DiagnosticId.SYSTEM_FIELD_ROLE_REPEATED, "EXT-PROC-1011");
        m.put(DiagnosticId.SYSTEM_FIELD_ROLE_CONFLICTS_WITH_OVERRIDE, "EXT-PROC-1012");
        m.put(DiagnosticId.REAL_TIME_API_ON_TENANT_PARTITIONED, "EXT-PROC-1014");
        m.put(DiagnosticId.ENTITY_WITHOUT_ID_FIELD, "EXT-PROC-1015");
        m.put(DiagnosticId.DOMAIN_EVENT_NAME_RESERVED, "EXT-PROC-1016");
        m.put(DiagnosticId.STREAM_EVENT_TYPE_COLLIDES, "EXT-PROC-1017");
        m.put(DiagnosticId.PRIMARY_KEY_NOT_UUID, "EXT-PROC-1018");
        m.put(DiagnosticId.PRIMARY_KEY_RENAMED_BESIDE_ID, "EXT-PROC-1019");
        m.put(DiagnosticId.ACTION_PARAMETER_WITHOUT_ACTION_PARAM, "EXT-PROC-1020");
        m.put(DiagnosticId.PRIMARY_KEY_STRATEGY_REFUSED, "EXT-PROC-1021");
        m.put(DiagnosticId.QUERY_PARAMETER_TYPE_UNSUPPORTED, "EXT-PROC-1022");
        m.put(DiagnosticId.QUERY_PARAMETER_ON_STREAMING_ACTION, "EXT-PROC-1023");
        m.put(DiagnosticId.ACTION_PARAM_NAME_NOT_A_NAME, "EXT-PROC-1024");
        m.put(DiagnosticId.SAGA_STEP_COMPENSATION_METHOD_NOT_FOUND, "EXT-PROC-1025");
        m.put(DiagnosticId.SAGA_STEP_ORDER_DUPLICATE, "EXT-PROC-1026");
        m.put(DiagnosticId.SAGA_STEP_ORDER_GAP, "EXT-PROC-1027");
        m.put(DiagnosticId.SAGA_STEP_ORDER_NOT_STARTING_AT_ONE, "EXT-PROC-1028");
        m.put(DiagnosticId.SAGA_STEP_COMPENSATION_NAMES_A_STEP, "EXT-PROC-1029");
        m.put(DiagnosticId.SCHEDULE_REFUSED, "EXT-PROC-1030");
        m.put(DiagnosticId.BLOB_ON_GLOBAL_ENTITY, "EXT-PROC-1031");
        m.put(DiagnosticId.BLOB_FIELD_NOT_BLOB_REF, "EXT-PROC-1032");
        m.put(DiagnosticId.ENTITY_PACKAGE_NOT_DOMAIN, "EXT-PROC-1033");
        m.put(DiagnosticId.ENTITY_ACCESSOR_MISSING, "EXT-PROC-1034");
        m.put(DiagnosticId.REST_SURFACE_WITHOUT_REST_API, "EXT-PROC-1035");
        m.put(DiagnosticId.SAGA_TRIGGER_SCHEDULED_REFUSED, "EXT-PROC-1036");
        m.put(DiagnosticId.SAGA_TRIGGER_API_ON_STANDALONE_SAGA, "EXT-PROC-1037");
        m.put(DiagnosticId.SAGA_TRIGGER_EVENT_SOURCE_UNRESOLVED, "EXT-PROC-1038");
        m.put(DiagnosticId.WRITE_ONLY_FIELD_ON_REST_ENTITY, "EXT-PROC-1039");
        m.put(DiagnosticId.STATIC_ACTION, "EXT-PROC-1040");
        m.put(DiagnosticId.TENANT_SCOPED_DEPRECATED, "EXT-PROC-1101");
        m.put(DiagnosticId.VALIDATION_ATTRIBUTE_DEPRECATED, "EXT-PROC-1102");
        m.put(DiagnosticId.VALIDATE_ON_UNRECOGNISED, "EXT-PROC-1103");
        m.put(DiagnosticId.SHARED_SCOPE_OUTSIDE_UNIVERSE, "EXT-PROC-1105");
        m.put(DiagnosticId.BIND_WITHOUT_SOURCE_IGNORED, "EXT-PROC-1106");
        m.put(DiagnosticId.FIELD_ON_STATIC_OR_TRANSIENT, "EXT-PROC-1108");
        m.put(DiagnosticId.SAGA_TRIGGER_CONSTANT_DEPRECATED, "EXT-PROC-1109");
        m.put(DiagnosticId.ROUTE_DECLARATION_WITHOUT_REST_API, "EXT-PROC-1110");
        m.put(DiagnosticId.SAGA_TRIGGER_ROUTE_NOT_DECLARABLE, "EXT-PROC-1111");
        m.put(DiagnosticId.STRICT_INERT_ATTRIBUTE, "EXT-PROC-1201");
        m.put(DiagnosticId.STRICT_INERT_ANNOTATION, "EXT-PROC-1202");
        m.put(DiagnosticId.STRICT_UNREAD_ANNOTATION, "EXT-PROC-1203");
        m.put(DiagnosticId.VERBOSE_PROGRESS, "EXT-PROC-1901");
        m.put(DiagnosticId.VERBOSE_SOURCE_UNREADABLE, "EXT-PROC-1902");
        m.put(DiagnosticId.EMPTY_METADATA_REFUSED, "EXT-PLUG-2001");
        m.put(DiagnosticId.GENERATION_FAILED, "EXT-PLUG-2002");
        m.put(DiagnosticId.TEST_GENERATION_FAILED, "EXT-PLUG-2003");
        m.put(DiagnosticId.GENERATED_IMPORT_NOT_ON_CLASSPATH, "EXT-PLUG-2004");
        m.put(DiagnosticId.DETACH_FAILED, "EXT-PLUG-2101");
        m.put(DiagnosticId.DETACH_CONFLICTS, "EXT-PLUG-2102");
        m.put(DiagnosticId.CAPABILITY_GRAPH_UNRESOLVED, "EXT-PLUG-2201");
        m.put(DiagnosticId.CAPABILITY_VERIFICATION_FAILED, "EXT-PLUG-2202");
        m.put(DiagnosticId.CAP_TIER_WALL_VIOLATED, "EXT-PLUG-2203");
        m.put(DiagnosticId.CAP_TIER_WALL_SCAN_FAILED, "EXT-PLUG-2204");
        m.put(DiagnosticId.CAP_TIER_WALL_DISABLED, "EXT-PLUG-2205");
        m.put(DiagnosticId.CAP_TIER_WALL_SCANNED_NOTHING, "EXT-PLUG-2206");
        m.put(DiagnosticId.CAP_KERNEL_REQUIRES_REFUSED, "EXT-PLUG-2207");
        m.put(DiagnosticId.CAP_KERNEL_REQUIRES_UNVERIFIED, "EXT-PLUG-2208");
        m.put(DiagnosticId.INTEGRATION_TEST_GENERATION_FAILED, "EXT-PLUG-2005");
        m.put(DiagnosticId.PEER_CONTRACT_REFUSED, "EXT-PLUG-2006");
        m.put(DiagnosticId.PEER_ENTITY_SCHEMA_SKEW, "EXT-PLUG-2007");
        m.put(DiagnosticId.METADATA_OLDER_THAN_SOURCES, "EXT-PLUG-2008");
        m.put(DiagnosticId.PEER_EVENT_COLLISION, "EXT-PLUG-2009");
        m.put(DiagnosticId.CONTRACT_NOT_BUILT, "EXT-PLUG-2401");
        m.put(DiagnosticId.RUNTIME_METADATA_UNREADABLE, "EXT-PLUG-2301");
        m.put(DiagnosticId.RUNTIME_DRIVER_MISSING, "EXT-PLUG-2302");
        m.put(DiagnosticId.RUNTIME_MAIN_CLASS_MISSING, "EXT-PLUG-2303");
        m.put(DiagnosticId.CLI_GENERATION_FAILED, "EXT-GEN-3001");
        m.put(DiagnosticId.CLI_ARGUMENTS_INVALID, "EXT-GEN-3002");
        m.put(DiagnosticId.FIELD_TYPE_NOT_PERSISTABLE, "EXT-GEN-3003");
        m.put(DiagnosticId.CLI_CATALOGUE_UNREADABLE, "EXT-GEN-3004");
        m.put(DiagnosticId.INITIALIZR_ARGUMENTS_INVALID, "EXT-INIT-5001");
        m.put(DiagnosticId.INITIALIZR_TARGET_NOT_EMPTY, "EXT-INIT-5002");
        m.put(DiagnosticId.INITIALIZR_WRITE_FAILED, "EXT-INIT-5003");
        m.put(DiagnosticId.INITIALIZR_WORKSPACE_UNREADABLE, "EXT-INIT-5004");
        m.put(DiagnosticId.INITIALIZR_SERVICE_CONFLICT, "EXT-INIT-5005");
        m.put(DiagnosticId.INITIALIZR_PEER_UNKNOWN, "EXT-INIT-5006");
        m.put(DiagnosticId.INITIALIZR_SHARED_FILE_EDITED, "EXT-INIT-5101");
        m.put(DiagnosticId.NO_METADATA_FOUND, "EXT-GEN-3101");
        m.put(DiagnosticId.OPTIONAL_REQUIREMENT_UNSATISFIED, "EXT-GEN-3102");
        m.put(DiagnosticId.CAPABILITY_GRAPH_DEFERRED, "EXT-GEN-3103");
        m.put(DiagnosticId.BASE_PACKAGE_INFERRED, "EXT-GEN-3104");
        m.put(DiagnosticId.INTEGRATION_TESTS_WITHHELD, "EXT-GEN-3105");
        return m;
    }

    @Test
    @DisplayName("every constant is pinned, and every pinned value is what the constant carries")
    void everyIdentifierIsPinned() {
        assertThat(PINNED.keySet()).containsExactlyInAnyOrder(DiagnosticId.values());
        PINNED.forEach((id, code) -> assertThat(id.code()).as(id.name()).isEqualTo(code));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(DiagnosticId.class)
    @DisplayName("matches EXT-(PROC|PLUG|GEN|INIT)-dddd, with PROC in 1xxx, PLUG in 2xxx, GEN in 3xxx and INIT in 5xxx")
    void formatAndArea(DiagnosticId id) {
        Matcher m = FORMAT.matcher(id.code());
        assertThat(m.matches()).as(id.code()).isTrue();
        char block = id.code().charAt(id.code().length() - 4);
        assertThat(block).as(id.code()).isEqualTo(AREA_BLOCK.get(m.group(1)));
    }

    @Test
    @DisplayName("the TS area and its 4xxx block are reserved, not allocated")
    void typeScriptAreaIsReserved() {
        assertThat(DiagnosticId.values()).allSatisfy(id -> {
            assertThat(id.code()).doesNotStartWith("EXT-TS-");
            assertThat(id.code().charAt(id.code().length() - 4)).isNotEqualTo('4');
        });
    }

    @Test
    @DisplayName("the consumer regex finds the identifier anywhere in a line, as Maven prints it")
    void consumerRegexFindsIdentifierInsideALine() {
        String line = "[ERROR] Failed to execute goal eu.exeris:exeris-codegen-maven-plugin:"
                + "0.9.0:generate (exeris-generate) on project shop: "
                + DiagnosticId.EMPTY_METADATA_REFUSED.format("Refusing to wipe the committed tree");
        Matcher m = CONSUMER.matcher(line);
        assertThat(m.find()).isTrue();
        assertThat(m.group(1)).isEqualTo("EXT-PLUG-2001");
    }

    @Test
    @DisplayName("no two constants share an identifier")
    void identifiersAreUnique() {
        Set<String> codes = Arrays.stream(DiagnosticId.values())
                .map(DiagnosticId::code)
                .collect(Collectors.toSet());
        assertThat(codes).hasSize(DiagnosticId.values().length);
    }

    @Test
    @DisplayName("is distinct from the kernel's EX- namespace")
    void distinctFromKernelCodes() {
        assertThat(DiagnosticId.values())
                .allSatisfy(id -> assertThat(id.code()).doesNotMatch("EX-[A-Z]+-\\d+"));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(DiagnosticId.class)
    @DisplayName("carries a one-line meaning")
    void meaningIsOneLine(DiagnosticId id) {
        assertThat(id.meaning()).isNotBlank().doesNotContain("\n");
    }

    @Test
    @DisplayName("format puts the prefix and the identifier ahead of the message, unchanged")
    void formatShape() {
        assertThat(DiagnosticId.PROCESSING_FAILURE.format("Failed to process enum: x"))
                .isEqualTo("[Exeris] EXT-PROC-1002: Failed to process enum: x");
        assertThat(DiagnosticId.RUNTIME_DRIVER_MISSING.format("line one\nline two"))
                .startsWith(DiagnosticId.PREFIX + "EXT-PLUG-2302: line one");
    }

    @Test
    @DisplayName("docs/diagnostics.md lists exactly the registry's identifiers, and retires none of them")
    void referenceTableMatchesRegistry() throws IOException {
        Path doc = Path.of("..", "docs", "diagnostics.md");
        assertThat(doc).as("the diagnostics reference, relative to the module directory").exists();
        String text = Files.readString(doc, StandardCharsets.UTF_8);
        int retiredAt = text.indexOf(RETIRED_HEADING);
        assertThat(retiredAt).as("the reference keeps a '" + RETIRED_HEADING + "' section").isNotNegative();

        Set<String> documented = rows(text.substring(0, retiredAt));
        Set<String> retired = rows(text.substring(retiredAt));
        Set<String> registered = Arrays.stream(DiagnosticId.values())
                .map(DiagnosticId::code)
                .collect(Collectors.toCollection(TreeSet::new));

        assertThat(documented).isEqualTo(registered);
        Set<String> reallocated = new TreeSet<>(retired);
        reallocated.retainAll(registered);
        assertThat(reallocated).as("a retired identifier is never allocated again").isEmpty();
        assertThat(text).as("the consumer regex, verbatim").contains("`" + CONSUMER.pattern() + "`");
    }

    private static Set<String> rows(String markdown) {
        Set<String> codes = new TreeSet<>();
        Matcher row = TABLE_ROW.matcher(markdown);
        while (row.find()) {
            assertThat(codes.add(row.group(1))).as("listed twice: " + row.group(1)).isTrue();
        }
        return codes;
    }
}
