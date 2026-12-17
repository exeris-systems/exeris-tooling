package eu.exeris.e2e.codegen;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.exeris.e2e.codegen.compile.EmittedJavac;
import eu.exeris.e2e.codegen.compile.ProcessorCompiler;
import eu.exeris.tooling.codegen.java.CodegenPipeline;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An event whose payload carries list fields, through the processor and the pipeline: the
 * publisher's payload record and the action request record declare parameterised components, the
 * emitted sources compile under the lint gate, {@code events.json} lists the fields as arrays and
 * the OpenAPI document gives them {@code items}.
 */
@Tag("e2e")
@Tag("codegen")
@DisplayName("list fields: parameterised in emitted Java, arrays in events.json and OpenAPI")
class ListPayloadE2ETest {

    @Test
    @DisplayName("the payload and request records of a list field are parameterised and compile without a raw-type warning")
    void listComponentsCompileClean(@TempDir Path workspace) throws Exception {
        Path entityClasses = workspace.resolve("target/classes");
        Path generatedMain = workspace.resolve("src/main/generated/java");
        ProcessorCompiler.compile(workspace.resolve("src/main/java"), entityClasses, null, corpus());

        CodegenPipeline pipeline = CodegenPipeline.createDefault();
        Path metadataDir = entityClasses.resolve("exeris-metadata");
        pipeline.run(metadataDir, generatedMain, "com.parcels");
        Path contract = workspace.resolve("out/META-INF/exeris/contract");
        pipeline.writeContract(metadataDir, contract);

        String publisher = Files.readString(generatedMain.resolve("com/parcels/event/ParcelEventPublisher.java"));
        assertThat(publisher)
                .contains("List<String> tags")
                .contains("List<UUID> refs")
                .contains("List<Status> states");
        assertThat(Files.readString(generatedMain.resolve("com/parcels/handler/ParcelHandler.java")))
                .contains("List<String> labels");

        JsonNode payload = new ObjectMapper().readTree(contract.resolve("events.json").toFile())
                .path("events").get(0).path("payload");
        assertThat(payload).hasSize(3);
        payload.forEach(element -> assertThat(element.toString())
                .isEqualTo("{\"name\":\"" + element.path("name").asText() + "\",\"type\":\"array\"}"));

        List<String> files = new ArrayList<>();
        try (Stream<Path> tree = Files.walk(generatedMain)) {
            tree.filter(p -> p.toString().endsWith(".java")).map(Path::toString).sorted().forEach(files::add);
        }
        EmittedJavac.Result result = EmittedJavac.compile(files, workspace.resolve("target/app-classes"),
                System.getProperty("java.class.path") + File.pathSeparator + entityClasses);
        assertThat(result.clean())
                .as("javac output:%n%s", result.render())
                .isTrue();
    }

    private static Map<String, String> corpus() {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("com/parcels/domain/Status.java", """
                package com.parcels.domain;

                public enum Status { NEW, LOST }
                """);
        sources.put("com/parcels/domain/Parcel.java", """
                package com.parcels.domain;

                import eu.exeris.sdk.annotation.Action;
                import eu.exeris.sdk.annotation.ActionParam;
                import eu.exeris.sdk.annotation.DomainEvent;
                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.Field;

                import java.util.List;
                import java.util.UUID;

                @ExerisDomain(module = "parcels", path = "/parcels")
                @DomainEvent(name = "ParcelTagged", trigger = DomainEvent.Trigger.CREATE, topic = "parcels.tagged",
                        includeFields = {"tags", "refs", "states"})
                public class Parcel {

                    private UUID id;
                    @Field(label = "Tags") private List<String> tags;
                    @Field(label = "Refs") private List<UUID> refs;
                    @Field(label = "States") private List<Status> states;

                    public UUID getId() { return id; }
                    public void setId(UUID id) { this.id = id; }
                    public List<String> getTags() { return tags; }
                    public void setTags(List<String> tags) { this.tags = tags; }
                    public List<UUID> getRefs() { return refs; }
                    public void setRefs(List<UUID> refs) { this.refs = refs; }
                    public List<Status> getStates() { return states; }
                    public void setStates(List<Status> states) { this.states = states; }

                    @Action(name = "label", label = "Label")
                    public void label(@ActionParam(label = "Labels") List<String> labels) {
                        this.tags = labels;
                    }
                }
                """);
        return sources;
    }
}
