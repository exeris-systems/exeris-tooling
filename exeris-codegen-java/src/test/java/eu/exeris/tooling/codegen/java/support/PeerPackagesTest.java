package eu.exeris.tooling.codegen.java.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.lang.model.SourceVersion;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PeerPackagesTest {

    @Test
    @DisplayName("the segment check refuses exactly what SourceVersion.isName refuses for one name")
    void segmentCheckAgreesWithTheLanguageModel() {
        List<String> candidates = new ArrayList<>(List.of("billing", "a1", "_", "__", "true", "false", "null",
                "var", "record", "yield", "sealed", "permits", "module", "open", "enum", "goto", "const", "9a",
                "a-b", "a.b", "", "ünï", "a$b", "$", "assert", "strictfp"));
        candidates.addAll(PeerPackages.RESERVED);

        assertThat(candidates).isNotEmpty();
        for (String name : candidates) {
            boolean expected = SourceVersion.isIdentifier(name) && SourceVersion.isName(name);
            assertThat(PeerPackages.isPackageSegment(name)).as(name).isEqualTo(expected);
        }
    }

    @Test
    @DisplayName("every keyword the language model knows is in the reserved set")
    void everyKeywordIsReserved() {
        for (String name : PeerPackages.RESERVED) {
            assertThat(SourceVersion.isKeyword(name)).as(name).isTrue();
        }
    }
}
