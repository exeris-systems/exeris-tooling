/**
 * The built-in view blocks that take typed props: HERO, CARD, IMAGE, RICH_TEXT and NAV (ADR-111
 * obligations 11 to 13).
 *
 * `@Block(props)` is a JSON object, validated against the Zod schema of the block type in
 * `block-props-schema.ts`, the source of `schemas/block-props.schema.json` that the package publishes,
 * so the generator and the published contract state the same rules. The content is written into the template
 * as HTML, escaped for HTML and for Angular template syntax. RICH_TEXT is rendered from a CommonMark
 * subset by the functions below; the emitted app gets no markdown dependency.
 *
 * Pure and deterministic: the same props always yield the same lines.
 */

import type { z } from 'zod';
import { BLOCK_PROPS_SCHEMAS } from './block-props-schema.js';
import type { BlockType } from '../../models/domain-model.js';

/** The block types whose `props` are typed. Each has a definition of the same name in the schema. */
export const TYPED_BLOCKS = ['HERO', 'CARD', 'IMAGE', 'RICH_TEXT', 'NAV'] as const;
export type TypedBlock = (typeof TYPED_BLOCKS)[number];

/** Whether a block type takes typed props. */
export function isTypedBlock(type: BlockType): type is TypedBlock {
  return (TYPED_BLOCKS as readonly string[]).includes(type);
}

/** Props that do not hold: the message names the key. The caller adds the view and the node. */
export class BlockPropsError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'BlockPropsError';
  }
}

/** What rendering a block needs from the component around it. */
export interface BlockSink {
  /** Set when the output holds a `routerLink`, so the component imports `RouterLink`. */
  routerLink: boolean;
}

/** The lines a typed block puts inside its wrapper element, and the attributes it adds to it. */
export interface TypedContent {
  readonly attrs: string;
  readonly lines: readonly string[];
}

/** Where the published schema lives, relative to this file in `src/` and in `dist/` alike. */
export const BLOCK_PROPS_SCHEMA_URL = new URL('../../../schemas/block-props.schema.json', import.meta.url);

/** `['links', 0, 'href']` as `links[0].href`. */
function keyPath(path: readonly PropertyKey[]): string {
  let out = '';
  for (const s of path) {
    out += typeof s === 'number' ? `[${s}]` : out ? `.${String(s)}` : String(s);
  }
  return out;
}

function describeIssue(issue: z.core.$ZodIssue): string[] {
  const at = keyPath(issue.path);
  const within = (key: string): string => (at ? `${at}.${key}` : key);
  switch (issue.code) {
    case 'unrecognized_keys':
      return issue.keys.map((k) => `key '${within(k)}' is not a key of this block`);
    case 'invalid_type':
      return [
        issue.message.endsWith('received undefined')
          ? `key '${at}' is required`
          : `key '${at || '(props)'}' must be of type ${issue.expected}`,
      ];
    case 'invalid_value':
      return [`key '${at}' must be one of ${issue.values.map((v) => JSON.stringify(v)).join(', ')}`];
    default:
      return [`key '${at || '(props)'}' ${issue.message}`];
  }
}

/**
 * Parse and validate the `props` of a typed block. Throws a {@link BlockPropsError} naming the keys that fail.
 */
export function parseBlockProps(type: TypedBlock, props: string): Record<string, unknown> {
  let parsed: unknown;
  try {
    parsed = JSON.parse(props);
  } catch (e) {
    throw new BlockPropsError(
      `props are not valid JSON (${String(e)}); a ${type} block takes a JSON object (see block-props.schema.json): ${props}`,
    );
  }
  if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) {
    throw new BlockPropsError(
      `props are not a JSON object; a ${type} block takes one (see block-props.schema.json): ${props}`,
    );
  }
  const result = BLOCK_PROPS_SCHEMAS[type].safeParse(parsed);
  if (!result.success) {
    const messages = [...new Set(result.error.issues.flatMap(describeIssue))];
    throw new BlockPropsError(`props do not match the ${type} definition in block-props.schema.json: ${messages.join('; ')}`);
  }
  return parsed as Record<string, unknown>;
}

// --- escaping ---------------------------------------------------------------------------------

/**
 * Escape for HTML text and for Angular template syntax. `{`, `}` and `@` are entities. Angular reads
 * an interpolation from the decoded text, so an entity does not stop `{{` from opening one: a `{`
 * that another `{` follows is an interpolation of the string `'{'`.
 */
export function escapeContent(value: string): string {
  return value
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/\}/g, '&#125;')
    .replace(/@/g, '&#64;')
    .replace(/\{/g, (_open, at: number, whole: string) => (whole[at + 1] === '{' ? "{{ '{' }}" : '&#123;'));
}

/** Escape for a double-quoted HTML attribute inside an Angular template, where `@` is no syntax. */
export function escapeAttribute(value: string): string {
  return escapeContent(value).replace(/&#64;/g, '@').replace(/"/g, '&quot;');
}

// --- urls -------------------------------------------------------------------------------------

const holdsRefused = (url: string): boolean =>
  url.includes('\\') || [...url].some((c) => c.charCodeAt(0) <= 0x1f);

/**
 * Where a link or image url points: `route` is an app route, written as `routerLink` on a link;
 * `href` is anything else allowed. A backslash or a control character is refused, since a browser
 * reads `/\` and a tab inside `//` as a protocol-relative url.
 */
function urlKind(url: string, key: string): 'route' | 'href' {
  if (!holdsRefused(url)) {
    if (url.startsWith('/') && !url.startsWith('//')) return 'route';
    if (url.startsWith('#') || /^(https?|mailto|tel):/.test(url)) return 'href';
  }
  throw new BlockPropsError(
    `key '${key}': '${url}' is not an app route (/…), an anchor (#…) or an http:, https:, mailto: or tel: url, ` +
      'or it holds a backslash or a control character',
  );
}

function imageSource(url: string, key: string): string {
  urlKind(url, key);
  return url;
}

function anchor(url: string, key: string, inner: string, cls: string | undefined, sink: BlockSink): string {
  const target = urlKind(url, key) === 'route' ? 'routerLink' : 'href';
  if (target === 'routerLink') sink.routerLink = true;
  const classAttr = cls ? ` class="${cls}"` : '';
  return `<a ${target}="${escapeAttribute(url)}"${classAttr}>${inner}</a>`;
}

// --- props access -----------------------------------------------------------------------------

type Props = Record<string, unknown>;

function text(props: Props, key: string): string | undefined {
  const v = props[key];
  return typeof v === 'string' ? v : undefined;
}

function member(props: Props, key: string): Props | undefined {
  const v = props[key];
  return v !== null && typeof v === 'object' && !Array.isArray(v) ? (v as Props) : undefined;
}

function list(props: Props, key: string): Props[] {
  const v = props[key];
  return Array.isArray(v) ? (v as Props[]) : [];
}

function linkElement(link: Props, key: string, sink: BlockSink): string {
  const variant = text(link, 'variant');
  const cls = variant ? `exeris-link exeris-link-${variant}` : 'exeris-link';
  return anchor(text(link, 'href') as string, `${key}.href`, escapeContent(text(link, 'label') as string), cls, sink);
}

function imageElement(image: Props, key: string, cls: string, extra: string): string {
  const src = imageSource(text(image, 'src') as string, key ? `${key}.src` : 'src');
  let attrs = ` src="${escapeAttribute(src)}" alt="${escapeAttribute(text(image, 'alt') as string)}"`;
  if (typeof image.width === 'number') attrs += ` width="${image.width}" height="${String(image.height)}"`;
  return `<img${attrs}${extra} class="${cls}">`;
}

// --- markdown ---------------------------------------------------------------------------------

const isSpace = (c: string | undefined): boolean => c === undefined || /\s/.test(c);
const isWord = (c: string | undefined): boolean => c !== undefined && /[\p{L}\p{N}]/u.test(c);

function closingMarker(src: string, from: number, marker: string): number {
  const single = marker.length === 1;
  for (let j = from + 1; j < src.length; j++) {
    if (!src.startsWith(marker, j) || isSpace(src[j - 1])) continue;
    if (single && (src[j + 1] === marker || src[j - 1] === marker)) continue;
    if (marker[0] === '_' && isWord(src[j + marker.length])) continue;
    return j;
  }
  return -1;
}

function inline(src: string, sink: BlockSink, links: boolean): string {
  const link = /\[([^\]]*)\]\(([^()\s]*)\)/y;
  let out = '';
  // Text is escaped in runs, so `{{` reaches escapeContent as one piece.
  let run = '';
  const emit = (html: string): void => {
    out += escapeContent(run) + html;
    run = '';
  };
  let i = 0;
  while (i < src.length) {
    const c = src[i];
    if (c === '`') {
      const end = src.indexOf('`', i + 1);
      if (end > i + 1) {
        emit(`<code>${escapeContent(src.slice(i + 1, end))}</code>`);
        i = end + 1;
        continue;
      }
    } else if (c === '[' && links) {
      link.lastIndex = i;
      const m = link.exec(src);
      if (m && m[1].length > 0 && m[2].length > 0) {
        emit(anchor(m[2], 'markdown', inline(m[1], sink, false), undefined, sink));
        i += m[0].length;
        continue;
      }
    } else if (c === '*' || c === '_') {
      const marker = src[i + 1] === c ? c + c : c;
      const opens = !isSpace(src[i + marker.length]) && !(c === '_' && isWord(src[i - 1]));
      const end = opens ? closingMarker(src, i + marker.length, marker) : -1;
      if (end > i + marker.length) {
        const tag = marker.length === 2 ? 'strong' : 'em';
        emit(`<${tag}>${inline(src.slice(i + marker.length, end), sink, links)}</${tag}>`);
        i = end + marker.length;
        continue;
      }
    }
    run += c;
    i++;
  }
  return out + escapeContent(run);
}

/**
 * Render the CommonMark subset ADR-111 names as HTML lines: paragraphs, headings h2 to h4 (`##` to
 * `####`), emphasis, strong, inline code, links, and flat bulleted and numbered lists. Every other
 * construct, raw HTML included, is text.
 */
export function renderMarkdown(markdown: string, sink: BlockSink): string[] {
  const source = markdown.replace(/\r\n?/g, '\n').split('\n');
  const out: string[] = [];
  let paragraph: string[] = [];
  const flush = (): void => {
    if (paragraph.length > 0) {
      out.push(`<p>${inline(paragraph.join(' '), sink, true)}</p>`);
      paragraph = [];
    }
  };
  const bullet = /^[-*+][ \t]+(\S.*)$/;
  const numbered = /^\d{1,9}[.)][ \t]+(\S.*)$/;
  let i = 0;
  while (i < source.length) {
    const line = source[i].trim();
    const heading = /^(#{2,4})[ \t]+(\S.*)$/.exec(line);
    const marker = bullet.test(line) ? bullet : numbered.test(line) ? numbered : null;
    if (line === '') {
      flush();
      i++;
    } else if (heading) {
      flush();
      out.push(`<h${heading[1].length}>${inline(heading[2], sink, true)}</h${heading[1].length}>`);
      i++;
    } else if (marker) {
      flush();
      const tag = marker === bullet ? 'ul' : 'ol';
      out.push(`<${tag}>`);
      for (let m = marker.exec(source[i].trim()); m; m = i < source.length ? marker.exec(source[i].trim()) : null) {
        out.push(`  <li>${inline(m[1], sink, true)}</li>`);
        i++;
      }
      out.push(`</${tag}>`);
    } else {
      paragraph.push(line);
      i++;
    }
  }
  flush();
  return out;
}

// --- blocks -----------------------------------------------------------------------------------

function heroContent(props: Props, sink: BlockSink): string[] {
  const lines: string[] = [];
  const eyebrow = text(props, 'eyebrow');
  if (eyebrow) lines.push(`<p class="exeris-hero-eyebrow text-sm uppercase tracking-wide">${escapeContent(eyebrow)}</p>`);
  lines.push(`<h2 class="exeris-hero-title text-3xl font-bold">${escapeContent(text(props, 'title') as string)}</h2>`);
  const lede = text(props, 'lede');
  if (lede) lines.push(`<p class="exeris-hero-lede mt-2 text-lg">${escapeContent(lede)}</p>`);
  const image = member(props, 'image');
  if (image) lines.push(imageElement(image, 'image', 'exeris-hero-image mt-4 max-w-full h-auto rounded-md', ''));
  const links = list(props, 'links');
  if (links.length > 0) {
    lines.push('<div class="exeris-hero-links mt-4 flex gap-4">');
    links.forEach((l, i) => lines.push(`  ${linkElement(l, `links[${i}]`, sink)}`));
    lines.push('</div>');
  }
  return lines;
}

function cardContent(props: Props, sink: BlockSink): string[] {
  const lines: string[] = [];
  const href = text(props, 'href');
  const title = text(props, 'title');
  const body = text(props, 'body');
  const linked = (value: string): string => (href ? anchor(href, 'href', escapeContent(value), undefined, sink) : escapeContent(value));
  const image = member(props, 'image');
  if (image) lines.push(imageElement(image, 'image', 'exeris-card-image mb-3 max-w-full h-auto rounded-md', ''));
  const eyebrow = text(props, 'eyebrow');
  if (eyebrow) lines.push(`<p class="exeris-card-eyebrow text-xs uppercase tracking-wide">${escapeContent(eyebrow)}</p>`);
  if (title) lines.push(`<h3 class="exeris-card-title text-lg font-semibold">${linked(title)}</h3>`);
  if (body) lines.push(`<p class="exeris-card-body">${title ? escapeContent(body) : linked(body)}</p>`);
  return lines;
}

function imageContent(props: Props): string[] {
  const loading = text(props, 'loading');
  const lines = [imageElement(props, '', 'max-w-full h-auto', loading ? ` loading="${loading}"` : '')];
  const caption = text(props, 'caption');
  if (caption) lines.push(`<figcaption>${escapeContent(caption)}</figcaption>`);
  return lines;
}

function navContent(props: Props, sink: BlockSink): TypedContent {
  const label = text(props, 'label');
  const lines = ['<ul class="flex gap-4">'];
  list(props, 'links').forEach((l, i) => lines.push(`  <li>${linkElement(l, `links[${i}]`, sink)}</li>`));
  lines.push('</ul>');
  return { attrs: label ? ` aria-label="${escapeAttribute(label)}"` : '', lines };
}

/**
 * Validate a typed block's `props` and render what goes inside its wrapper element. A block with no
 * props (undefined or empty, which is what the processor writes for a blank `@Block(props)`) has no
 * typed content and is not validated: its wrapper and its children render alone. Props that are
 * present are validated against the definition of the block. Children are not part of the typed
 * content: they follow it. Throws a {@link BlockPropsError} naming the key that fails.
 */
export function renderTypedBlock(type: TypedBlock, rawProps: string | undefined, sink: BlockSink): TypedContent {
  if (!rawProps) {
    return { attrs: '', lines: [] };
  }
  const props = parseBlockProps(type, rawProps);
  switch (type) {
    case 'HERO':
      return { attrs: '', lines: heroContent(props, sink) };
    case 'CARD':
      return { attrs: '', lines: cardContent(props, sink) };
    case 'IMAGE':
      return { attrs: '', lines: imageContent(props) };
    case 'RICH_TEXT':
      return { attrs: '', lines: renderMarkdown(text(props, 'markdown') as string, sink) };
    case 'NAV':
      return navContent(props, sink);
  }
}
