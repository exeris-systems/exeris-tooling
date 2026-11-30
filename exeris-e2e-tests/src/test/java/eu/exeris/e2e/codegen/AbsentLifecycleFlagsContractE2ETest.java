package eu.exeris.e2e.codegen;

import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.FieldMetadata;
import eu.exeris.tooling.codegen.core.MetadataLoader;
import eu.exeris.tooling.codegen.java.CodegenPipeline;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A field file that omits {@code inCreate} and {@code inUpdate}, one that names both {@code true}
 * and one that names each {@code false}, read by both Java loaders and held against
 * {@code contract/absent-flags/offered-fields.json}. {@code absent-lifecycle-flags.spec.ts} in
 * {@code exeris-codegen-ts} reads the same files and asserts the same create and update sets, so a
 * metadata file means the same on either side.
 */
@Tag("e2e")
@Tag("codegen")
@DisplayName("Absent lifecycle flags: an absent inCreate / inUpdate key reads as false in both loaders")
class AbsentLifecycleFlagsContractE2ETest {

    private static final String CONTRACT_DIR = "/contract/absent-flags";
    private static final String OFFERED_FILE = "offered-fields.json";
    private static final String CREATE = "create";
    private static final String UPDATE = "update";

    @Test
    @DisplayName("MetadataLoader offers the fields the contract file lists in each body")
    void metadataLoaderOffersTheContractFields() throws IOException, URISyntaxException {
        Path classes = metadataDir().getParent();

        List<DomainMetadata> domains = new MetadataLoader(classes).loadAll(DomainMetadata.class);

        assertThat(offered(domains)).isEqualTo(contract());
    }

    @Test
    @DisplayName("CodegenPipeline offers the fields the contract file lists in each body")
    void pipelineOffersTheContractFields() throws IOException, URISyntaxException {
        List<DomainMetadata> domains = CodegenPipeline.createDefault().loadMetadata(metadataDir());

        assertThat(offered(domains)).isEqualTo(contract());
    }

    @Test
    @DisplayName("the contract holds a file with both keys absent, one with both true and one with each false")
    void contractCoversEachWayOfNamingTheFlags() throws IOException {
        Map<String, Map<String, List<String>>> contract = contract();

        assertThat(contract).containsOnlyKeys("AbsentBoth", "BothTrue", "EachFalse");
        assertThat(contract.get("AbsentBoth").get(CREATE)).isEmpty();
        assertThat(contract.get("AbsentBoth").get(UPDATE)).isEmpty();
        assertThat(contract.get("BothTrue").get(CREATE)).isNotEmpty();
        assertThat(contract.get("EachFalse").get(CREATE)).isNotEmpty().isNotEqualTo(contract.get("EachFalse").get(UPDATE));
    }

    private static Map<String, Map<String, List<String>>> offered(List<DomainMetadata> domains) {
        Map<String, Map<String, List<String>>> offered = new TreeMap<>();
        for (DomainMetadata domain : domains) {
            offered.put(domain.entityName(), Map.of(
                    CREATE, names(domain, FieldMetadata::inCreate),
                    UPDATE, names(domain, FieldMetadata::inUpdate)));
        }
        return offered;
    }

    private static List<String> names(DomainMetadata domain, Predicate<FieldMetadata> flag) {
        return domain.fields().stream().filter(flag).map(FieldMetadata::name).sorted().toList();
    }

    private static Path metadataDir() throws URISyntaxException {
        URL dir = AbsentLifecycleFlagsContractE2ETest.class
                .getResource(CONTRACT_DIR + "/" + MetadataLoader.METADATA_DIR);
        assertThat(dir).as(CONTRACT_DIR + "/" + MetadataLoader.METADATA_DIR + " on the test classpath").isNotNull();
        return Path.of(dir.toURI());
    }

    private static Map<String, Map<String, List<String>>> contract() throws IOException {
        try (InputStream in = AbsentLifecycleFlagsContractE2ETest.class
                .getResourceAsStream(CONTRACT_DIR + "/" + OFFERED_FILE)) {
            assertThat(in).as(CONTRACT_DIR + "/" + OFFERED_FILE + " on the test classpath").isNotNull();
            return JsonMapper.builder().build().readValue(in, new TypeReference<TreeMap<String, Map<String, List<String>>>>() { });
        }
    }
}
