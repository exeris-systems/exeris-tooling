package eu.exeris.tooling.processor;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("The key order of a metadata file does not depend on the JVM")
class RecordPropertyOrderTest {

    private final ObjectMapper mapper = ExerisDomainProcessor.createObjectMapper();

    @Test
    @DisplayName("components come in declaration order, then derived properties by name")
    void componentsThenDerivedByName() {
        assertThat(keys(mapper.valueToTree(new Sample("z", "a", 1))))
                .containsExactly("zulu", "renamed", "mike", "alpha", "bravo", "yankee");
    }

    @Test
    @DisplayName("the keys of an entity that no component gives are sorted and come last")
    void domainMetadata() {
        List<String> keys = keys(mapper.valueToTree(DomainMetadata.builder("Order", "com.example.domain").build()));
        List<String> components = Arrays.stream(DomainMetadata.class.getRecordComponents())
                .map(RecordComponent::getName).toList();
        List<String> derived = keys.stream().filter(key -> !components.contains(key)).toList();

        assertThat(derived).hasSizeGreaterThan(1).isSorted();
        assertThat(keys).endsWith(derived.toArray(String[]::new));
        assertThat(keys.subList(0, keys.size() - derived.size()))
                .containsExactlyElementsOf(components.stream().filter(keys::contains).toList());
    }

    private static List<String> keys(JsonNode node) {
        List<String> keys = new ArrayList<>();
        node.fieldNames().forEachRemaining(keys::add);
        return keys;
    }

    record Sample(String zulu, @JsonProperty("renamed") String november, int mike) {

        public boolean isYankee() {
            return true;
        }

        public boolean isAlpha() {
            return true;
        }

        public String getBravo() {
            return "b";
        }
    }
}
