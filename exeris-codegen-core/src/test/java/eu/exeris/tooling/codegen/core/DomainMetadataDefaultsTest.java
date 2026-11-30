package eu.exeris.tooling.codegen.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("DomainMetadataDefaults — standaloneSaga")
class DomainMetadataDefaultsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode tree(String json) throws Exception {
        return MAPPER.readTree(json);
    }

    @Test
    @DisplayName("an absent key reads as false")
    void absentKeyIsFalse() throws Exception {
        assertThat(DomainMetadataDefaults.isStandaloneSaga(tree("{\"entityName\":\"Order\"}"))).isFalse();
    }

    @Test
    @DisplayName("the boolean true reads as true and the boolean false as false")
    void booleanValuesRead() throws Exception {
        assertThat(DomainMetadataDefaults.isStandaloneSaga(tree("{\"standaloneSaga\":true}"))).isTrue();
        assertThat(DomainMetadataDefaults.isStandaloneSaga(tree("{\"standaloneSaga\":false}"))).isFalse();
    }

    @Test
    @DisplayName("a value that is not a boolean reads as false")
    void otherValuesAreFalse() throws Exception {
        assertThat(DomainMetadataDefaults.isStandaloneSaga(tree("{\"standaloneSaga\":\"true\"}"))).isFalse();
        assertThat(DomainMetadataDefaults.isStandaloneSaga(null)).isFalse();
    }
}
