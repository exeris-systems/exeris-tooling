package eu.exeris.tooling.initializr.engine;

import java.util.Map;

/** Reads and renders the initializr's bundled templates. */
final class Templates {

    private static final String ROOT = "/eu/exeris/tooling/initializr/templates/";

    private Templates() {
    }

    /** Renders the template {@code <name>.tmpl} under the templates root against a context. */
    static String render(String name, Map<String, ?> context) {
        return TemplateRenderer.render(TemplateRenderer.readResource(ROOT + name + ".tmpl"), context);
    }
}
