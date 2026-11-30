package eu.exeris.tooling.codegen.java.kernel;

import eu.exeris.tooling.codegen.core.generator.KernelArtifactGenerator;
import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import eu.exeris.tooling.codegen.java.openapi.OpenApiGenerator;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Locale;

/**
 * Kernel OpenAPI Generator.
 *
 * <p>Adapter for {@link OpenApiGenerator} that conforms to the
 * {@link KernelArtifactGenerator} contract. Generates an OpenAPI 3.1
 * specification per domain. The resulting YAML file can be:
 * <ul>
 *   <li>served by the Kernel as {@code /api/docs/openapi.yaml}</li>
 *   <li>consumed by Swagger UI</li>
 *   <li>imported into Postman / Insomnia</li>
 *   <li>the input for client generators in other languages</li>
 * </ul>
 *
 * @see OpenApiGenerator
 */
public class KernelOpenApiGenerator implements KernelArtifactGenerator {

    private final OpenApiGenerator openApiGenerator;

    /**
     * Creates the adapter over a fresh {@link OpenApiGenerator}.
     */
    public KernelOpenApiGenerator() {
        this.openApiGenerator = new OpenApiGenerator();
    }

    /** The document describes the entity's routes, so an entity with {@code restApi = false} has none. */
    @Override
    public boolean supports(DomainMetadata metadata) {
        return metadata != null && metadata.restApi();
    }

    /** The entity as a build of its own: only a reference to itself is a foreign key. */
    @Override
    public GeneratedFile generate(DomainMetadata metadata) {
        return generate(metadata, List.of(metadata));
    }

    @Override
    public List<GeneratedFile> generateMultiple(DomainMetadata metadata, List<DomainMetadata> build) {
        return supports(metadata) ? List.of(generate(metadata, build)) : List.of();
    }

    private GeneratedFile generate(DomainMetadata metadata, List<DomainMetadata> build) {
        // The registry filters through supports(); the single-generator path does not.
        if (!supports(metadata)) {
            return null;
        }
        String packageName = "openapi";
        String fileName = toKebabCase(metadata.entityName()) + "-api";

        try {
            String yamlContent = openApiGenerator.generateYaml(metadata, build);

            return new GeneratedFile(
                packageName,
                fileName,
                yamlContent,
                ArtifactType.OPENAPI_SPEC,
                "yaml"
            );
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to generate OpenAPI spec for " + metadata.entityName(), e);
        }
    }

    private String toKebabCase(String str) {
        return str.replaceAll("([a-z])([A-Z])", "$1-$2").toLowerCase(Locale.ROOT);
    }

    @Override
    public ArtifactType artifactType() {
        return ArtifactType.OPENAPI_SPEC;
    }
}

