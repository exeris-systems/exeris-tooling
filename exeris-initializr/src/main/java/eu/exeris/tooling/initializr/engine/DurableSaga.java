package eu.exeris.tooling.initializr.engine;

import eu.exeris.tooling.initializr.model.ProjectScaffoldRequest;
import eu.exeris.tooling.initializr.model.ScaffoldFile;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What a service written with {@code --durable-saga} holds in addition to the plain example: the
 * entity that declares the saga, the two classes that carry the saga's steps and its recovery, the
 * script that kills the service and starts it again, and the README section that explains them.
 *
 * <p>The class that starts the service is the plain {@code Application} unless the example saga is
 * written, and the saga's own subclass of it then.
 */
final class DurableSaga {

    /** The script beside the compose file that shows the saga outliving its process. */
    static final String SCRIPT = "durable-demo.sh";

    private static final String PLAIN_APPLICATION = "Application";

    private DurableSaga() {
    }

    /** The simple name of the class that starts the service. */
    static String applicationClass(boolean durableSaga, String artifactId) {
        return durableSaga ? ProjectScaffoldRequest.applicationClassName(artifactId) : PLAIN_APPLICATION;
    }

    /**
     * The Java sources of the example saga for one service.
     *
     * @param sourceRoot  the service's {@code src/main/java/<package>/} directory, ending in a slash
     * @param packageName the service's base package
     * @param artifactId  the service's artifactId, which is its compose service
     * @param entityName  the entity that declares the saga
     * @return the entity, {@code <Entity>Fulfilment} and the application class, in that order
     */
    static List<ScaffoldFile> sources(String sourceRoot, String packageName, String artifactId, String entityName) {
        Map<String, Object> context = context(packageName, artifactId, entityName);
        return List.of(
                ScaffoldFile.text(sourceRoot + "domain/" + entityName + ".java",
                        Templates.render("durable/Entity.java", context)),
                ScaffoldFile.text(sourceRoot + entityName + "Fulfilment.java",
                        Templates.render("durable/Fulfilment.java", context)),
                ScaffoldFile.text(sourceRoot + context.get("applicationClass") + ".java",
                        Templates.render("durable/Application.java", context)));
    }

    /**
     * The demonstration script of one service.
     *
     * @param path       the path of the script
     * @param artifactId the service's artifactId, which is its compose service
     * @param entityName the entity that declares the saga
     * @param port       the port the service publishes
     * @return the executable script
     */
    static ScaffoldFile demoScript(String path, String artifactId, String entityName, int port) {
        Map<String, Object> context = context("", artifactId, entityName);
        context.put("httpPort", port);
        return ScaffoldFile.script(path, Templates.render("durable/durable-demo.sh", context));
    }

    /**
     * The README section for one service.
     *
     * @param demoScript the path of the script from the directory of the compose file
     * @param frontend   whether the service carries a frontend
     */
    static String section(String packageName, String artifactId, String entityName, String demoScript,
                          boolean frontend) {
        Map<String, Object> context = context(packageName, artifactId, entityName);
        context.put("demoScript", demoScript);
        context.put("frontend", frontend);
        return Templates.render("readme/durable.md", context);
    }

    private static Map<String, Object> context(String packageName, String artifactId, String entityName) {
        Map<String, Object> context = new HashMap<>();
        String module = Names.plural(Names.kebab(entityName));
        context.put("packageName", packageName);
        context.put("artifactId", artifactId);
        context.put("entityName", entityName);
        context.put("entityModule", module);
        context.put("entityPath", "/" + module);
        context.put("entityVariable", Character.toLowerCase(entityName.charAt(0)) + entityName.substring(1));
        context.put("applicationClass", applicationClass(true, artifactId));
        return context;
    }
}
