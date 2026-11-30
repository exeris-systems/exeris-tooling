package eu.exeris.e2e.site.ui;

import eu.exeris.sdk.annotation.Bind;
import eu.exeris.sdk.annotation.Block;
import eu.exeris.sdk.annotation.Region;
import eu.exeris.sdk.annotation.View;

/** The footer of the Site layout: a section rendered in the shell of the pages that declare it, with no page of its own. */
@View(name = "SiteFooter", kind = View.Kind.SECTION, layout = "Site")
public final class SiteFooter {

    @Region(slot = "footer")
    FooterRegion footer;

    static final class FooterRegion {

        @Block(type = Block.BlockType.NAV,
               props = "{\"label\":\"Footer\",\"links\":[{\"label\":\"About\",\"href\":\"/about\"}]}")
        @Bind(source = Bind.Source.STATIC)
        String links;
    }
}
