/**
 * The shapes of the `@Block(props)` of the built-in view blocks HERO, CARD, IMAGE, RICH_TEXT and NAV
 * (ADR-111 obligations 11 to 13), written once as Zod schemas.
 *
 * The generator validates with them, and `schemas/block-props.schema.json` is derived from them by
 * {@link blockPropsJsonSchema}, so the published file and the generator state the same rules.
 * `scripts/generate-block-props-schema.mjs` writes the file; `block-props-schema.spec.ts` fails when
 * the checked-in file differs from what this module produces.
 */

import { z } from 'zod';

// eslint-disable-next-line no-control-regex -- the control characters are what the pattern refuses
const URL_PATTERN = /^(\/(?!\/)|#|https?:|mailto:|tel:)[^\\\u0000-\u001f]*$/;

/** A link or image url: an app route, an anchor, or an http:, https:, mailto: or tel: url. */
export const UrlSchema = z
  .string()
  .regex(URL_PATTERN, 'is not an app route (/…), an anchor (#…) or an http:, https:, mailto: or tel: url, or it holds a backslash or a control character')
  .meta({
    id: 'Url',
    description:
      'A link or image url: an app route (/…), an anchor (#…), or an http:, https:, mailto: or tel: url. ' +
      'A backslash or a control character is refused: a browser reads a backslash after a slash, and a ' +
      'tab or newline inside //, as a protocol-relative url.',
  });

export const LinkSchema = z
  .strictObject({
    label: z.string(),
    href: UrlSchema,
    variant: z.enum(['primary', 'secondary', 'link']).optional(),
  })
  .meta({ id: 'Link' });

const imageShape = {
  src: UrlSchema,
  alt: z.string(),
  width: z.number().int().optional(),
  height: z.number().int().optional(),
};

const WIDTH_HEIGHT = { dependentRequired: { width: ['height'], height: ['width'] } };

/** Width and height come both or neither. The published file states it as `dependentRequired`. */
function bothOrNeither(value: { width?: number; height?: number }, ctx: z.RefinementCtx): void {
  if (value.width !== undefined && value.height === undefined) {
    ctx.addIssue({ code: 'custom', path: ['height'], message: "is required when 'width' is set" });
  }
  if (value.height !== undefined && value.width === undefined) {
    ctx.addIssue({ code: 'custom', path: ['width'], message: "is required when 'height' is set" });
  }
}

export const ImageSchema = z
  .strictObject(imageShape)
  .superRefine(bothOrNeither)
  .meta({ id: 'Image', description: 'The image members shared by HERO and CARD, and by IMAGE.', ...WIDTH_HEIGHT });

export const HeroSchema = z
  .strictObject({
    title: z.string(),
    eyebrow: z.string().optional(),
    lede: z.string().optional(),
    image: ImageSchema.optional(),
    links: z.array(LinkSchema).optional(),
  })
  .meta({ id: 'HERO' });

export const CardSchema = z
  .strictObject({
    title: z.string().optional(),
    eyebrow: z.string().optional(),
    body: z.string().optional(),
    href: UrlSchema.optional(),
    image: ImageSchema.optional(),
  })
  .meta({ id: 'CARD' });

/** The keys of Image and `caption` and `loading`, in one flat object. */
export const ImageBlockSchema = z
  .strictObject({
    ...imageShape,
    caption: z.string().optional(),
    loading: z.enum(['lazy', 'eager']).optional(),
  })
  .superRefine(bothOrNeither)
  .meta({ id: 'IMAGE', ...WIDTH_HEIGHT });

export const RichTextSchema = z.strictObject({ markdown: z.string() }).meta({ id: 'RICH_TEXT' });

export const NavSchema = z
  .strictObject({
    label: z.string().optional(),
    links: z.array(LinkSchema),
  })
  .meta({ id: 'NAV' });

/** The definition of each typed block. */
export const BLOCK_PROPS_SCHEMAS = {
  HERO: HeroSchema,
  CARD: CardSchema,
  IMAGE: ImageBlockSchema,
  RICH_TEXT: RichTextSchema,
  NAV: NavSchema,
} as const;

/**
 * The published JSON Schema (draft 2020-12): the shared `Link`, `Image` and `Url` and one definition
 * per typed block under `$defs`, each a flat object that refuses unknown keys. It carries no version
 * and no date.
 */
export function blockPropsJsonSchema(): Record<string, unknown> {
  const all = z.object({
    Link: LinkSchema,
    Image: ImageSchema,
    Url: UrlSchema,
    ...BLOCK_PROPS_SCHEMAS,
  });
  const generated = z.toJSONSchema(all, {
    target: 'draft-2020-12',
    io: 'input',
    override: ({ jsonSchema }) => {
      if (jsonSchema.type === 'integer') {
        delete jsonSchema.minimum;
        delete jsonSchema.maximum;
      }
    },
  });
  const defs = generated.$defs as Record<string, unknown>;
  const ordered: Record<string, unknown> = {};
  for (const name of ['Link', 'Image', 'Url', ...Object.keys(BLOCK_PROPS_SCHEMAS)]) {
    ordered[name] = defs[name];
  }
  return {
    $schema: 'https://json-schema.org/draft/2020-12/schema',
    title: 'Props of the built-in @View blocks',
    description:
      'The JSON object a @Block(props) carries for a HERO, CARD, IMAGE, RICH_TEXT or NAV block. Each block ' +
      'type has a definition under $defs named after it. A url starting with / is an app route, http:, ' +
      'https:, mailto:, tel: and # are links, any other scheme is refused. Link and image urls are checked ' +
      'again at generation time.',
    $defs: ordered,
  };
}

/** The text of `schemas/block-props.schema.json`. */
export function blockPropsJsonSchemaText(): string {
  return `${JSON.stringify(blockPropsJsonSchema(), null, 2)}\n`;
}
