package eu.exeris.e2e.site.ui;

import eu.exeris.sdk.annotation.Bind;
import eu.exeris.sdk.annotation.Block;
import eu.exeris.sdk.annotation.Region;
import eu.exeris.sdk.annotation.View;

/** A page of authored blocks that reads no entity, so a static build prerenders it. */
@View(name = "About", kind = View.Kind.PAGE, route = "/about", title = "About", layout = "Site")
public final class About {

    @Region
    BodyRegion body;

    static final class BodyRegion {

        @Block(type = Block.BlockType.HERO,
               props = "{\"title\":\"About the site\",\"lede\":\"Built from Java sources\","
                       + "\"links\":[{\"label\":\"Storefront\",\"href\":\"/storefront\",\"variant\":\"primary\"}]}")
        @Bind(source = Bind.Source.STATIC)
        String banner;

        @Block(type = Block.BlockType.CARD,
               props = "{\"title\":\"The team\",\"body\":\"Two people\",\"href\":\"/storefront\"}")
        @Bind(source = Bind.Source.STATIC)
        String team;

        @Block(type = Block.BlockType.IMAGE,
               props = "{\"src\":\"/assets/team.png\",\"alt\":\"The team\",\"caption\":\"Our team\"}")
        @Bind(source = Bind.Source.STATIC)
        String photo;

        @Block(type = Block.BlockType.RICH_TEXT,
               props = "{\"markdown\":\"## Story\\n\\nA **processor** wrote this page.\"}")
        @Bind(source = Bind.Source.STATIC)
        String story;

        @Block(type = Block.BlockType.NAV,
               props = "{\"links\":[{\"label\":\"Storefront\",\"href\":\"/storefront\"}]}")
        @Bind(source = Bind.Source.STATIC)
        String links;
    }
}
