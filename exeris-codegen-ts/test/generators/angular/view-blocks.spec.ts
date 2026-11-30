/**
 * Coverage for src/generators/angular/view-blocks.ts — the typed props of the built-in view blocks
 * HERO, CARD, IMAGE, RICH_TEXT and NAV (ADR-111 obligations 11 to 13).
 */

import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import ts from 'typescript';
import { generateView, ViewGenerationError } from '../../../src/generators/angular/view-gen.js';
import { BLOCK_PROPS_SCHEMA_URL, TYPED_BLOCKS, renderMarkdown } from '../../../src/generators/angular/view-blocks.js';
import { ViewMetadataSchema } from '../../../src/models/domain-model.js';
import { DEFAULT_CONFIG } from '../../../src/config.js';

const pkg = JSON.parse(readFileSync(new URL('../../../package.json', import.meta.url), 'utf8')) as {
  exports: Record<string, string>;
  files: string[];
};
const schema = JSON.parse(readFileSync(BLOCK_PROPS_SCHEMA_URL, 'utf8')) as {
  $schema: string;
  $defs: Record<string, unknown>;
};

function render(type: string, props: unknown, children: unknown[] = []): string {
  return generateView(
    ViewMetadataSchema.parse({
      name: 'Page',
      regions: [{ slot: 'main', components: [{ type, props: JSON.stringify(props), children }] }],
    }),
    DEFAULT_CONFIG,
  ).content;
}

const failure = (type: string, props: unknown): string => {
  try {
    render(type, props);
  } catch (e) {
    expect(e).toBeInstanceOf(ViewGenerationError);
    return (e as Error).message;
  }
  throw new Error('generation did not fail');
};

describe('block-props.schema.json — the published schema', () => {
  it('is JSON Schema 2020-12 and defines each typed block', () => {
    expect(schema.$schema).toBe('https://json-schema.org/draft/2020-12/schema');
    for (const type of TYPED_BLOCKS) {
      expect(schema.$defs).toHaveProperty(type);
    }
  });

  it('names no version and no date in its content', () => {
    const content = readFileSync(BLOCK_PROPS_SCHEMA_URL, 'utf8').replace(schema.$schema, '');
    expect(content).not.toMatch(/\d{4}-\d{2}-\d{2}|\b\d+\.\d+\.\d+\b|"version"|"\$id"/);
  });

  it('is exported and shipped by the package', () => {
    expect(pkg.exports['./schemas/block-props.schema.json']).toBe('./schemas/block-props.schema.json');
    expect(pkg.files).toContain('schemas/block-props.schema.json');
  });
});

describe('IMAGE', () => {
  it('emits <figure><img></figure>, with a <figcaption> when captioned', () => {
    const content = render('IMAGE', {
      src: '/img/a.png', alt: 'A', width: 640, height: 480, caption: 'A caption', loading: 'lazy',
    });
    expect(content).toContain('<figure class="exeris-image" data-block="IMAGE">');
    expect(content).toContain('<img src="/img/a.png" alt="A" width="640" height="480" loading="lazy" class="max-w-full h-auto">');
    expect(content).toContain('<figcaption>A caption</figcaption>');
  });

  it('emits no <figcaption> without a caption', () => {
    expect(render('IMAGE', { src: 'https://example.com/a.png', alt: '' })).not.toContain('figcaption');
  });

  it('takes width and height both or neither', () => {
    expect(failure('IMAGE', { src: '/a.png', alt: '', width: 10 })).toContain("key 'height' is required when 'width' is set");
  });

  it('refuses a source that is not an absolute path or an http(s) url', () => {
    expect(failure('IMAGE', { src: 'data:image/png;base64,AAAA', alt: '' })).toContain("key 'src'");
    expect(failure('IMAGE', { src: '//cdn.example.com/a.png', alt: '' })).toContain("key 'src'");
  });
});

describe('NAV', () => {
  it('emits <nav> with a <ul> of links, routes as routerLink and the rest as href', () => {
    const content = render('NAV', {
      label: 'Main',
      links: [
        { label: 'Home', href: '/' },
        { label: 'Docs', href: 'https://example.com/docs', variant: 'primary' },
        { label: 'Top', href: '#top' },
        { label: 'Mail', href: 'mailto:a@example.com' },
        { label: 'Call', href: 'tel:+48123' },
      ],
    });
    expect(content).toContain('<nav class="exeris-nav flex gap-4" data-block="NAV" aria-label="Main">');
    expect(content).toContain('<li><a routerLink="/" class="exeris-link">Home</a></li>');
    expect(content).toContain('<li><a href="https://example.com/docs" class="exeris-link exeris-link-primary">Docs</a></li>');
    expect(content).toContain('<a href="#top" class="exeris-link">Top</a>');
    expect(content).toContain('<a href="mailto:a@example.com" class="exeris-link">Mail</a>');
    expect(content).toContain('<a href="tel:+48123" class="exeris-link">Call</a>');
    expect(content).toContain("import { RouterLink } from '@angular/router';");
    expect(content).toContain('imports: [CommonModule, RouterLink],');
  });

  it('imports RouterLink only when a link is a route', () => {
    const content = render('NAV', { links: [{ label: 'Docs', href: 'https://example.com' }] });
    expect(content).not.toContain('RouterLink');
  });

  it('renders its children after the links', () => {
    const content = render('NAV', { links: [{ label: 'A', href: '/a' }] }, [{ type: 'CONTAINER' }]);
    expect(content.indexOf('</ul>')).toBeLessThan(content.indexOf('data-block="CONTAINER"'));
  });
});

describe('HERO', () => {
  it('emits the typed props', () => {
    const content = render('HERO', {
      title: 'Hello', eyebrow: 'New', lede: 'A lede',
      image: { src: '/h.png', alt: 'H' },
      links: [{ label: 'Start', href: '/start', variant: 'primary' }],
    });
    expect(content).toContain('<section class="exeris-hero bg-exeris-primary text-white p-8 rounded-md" data-block="HERO">');
    expect(content).toContain('>New</p>');
    expect(content).toContain('>Hello</h2>');
    expect(content).toContain('>A lede</p>');
    expect(content).toContain('<img src="/h.png" alt="H"');
    expect(content).toContain('<a routerLink="/start" class="exeris-link exeris-link-primary">Start</a>');
  });

  it('renders its children after the typed content', () => {
    const content = render('HERO', { title: 'T' }, [{ type: 'CONTAINER' }]);
    expect(content.indexOf('>T</h2>')).toBeLessThan(content.indexOf('data-block="CONTAINER"'));
  });
});

describe('CARD', () => {
  it('emits the typed props, and links the title when there is an href', () => {
    const content = render('CARD', { eyebrow: 'E', title: 'T', body: 'B', href: '/t', image: { src: '/c.png', alt: 'C' } });
    expect(content).toContain('<article class="exeris-card p-4" data-block="CARD">');
    expect(content).toContain('<h3 class="exeris-card-title text-lg font-semibold"><a routerLink="/t">T</a></h3>');
    expect(content).toContain('<p class="exeris-card-body">B</p>');
  });

  it('is valid with no props', () => {
    const view = ViewMetadataSchema.parse({ name: 'P', regions: [{ components: [{ type: 'CARD' }] }] });
    expect(generateView(view, DEFAULT_CONFIG).content).toContain('data-block="CARD"></article>');
  });

  it('takes an href with no title and no body', () => {
    expect(render('CARD', { href: '/t' })).toContain('data-block="CARD"></article>');
  });
});

describe('RICH_TEXT', () => {
  const sink = { routerLink: false };

  it('renders the CommonMark subset at generation time', () => {
    const html = renderMarkdown(
      '## Heading\n\nA *soft* and **strong** `code` [link](https://example.com).\n\n- one\n- two\n\n1. first\n2. second\n\n#### Deep',
      sink,
    );
    expect(html).toEqual([
      '<h2>Heading</h2>',
      '<p>A <em>soft</em> and <strong>strong</strong> <code>code</code> <a href="https://example.com">link</a>.</p>',
      '<ul>',
      '  <li>one</li>',
      '  <li>two</li>',
      '</ul>',
      '<ol>',
      '  <li>first</li>',
      '  <li>second</li>',
      '</ol>',
      '<h4>Deep</h4>',
    ]);
  });

  it('writes raw HTML and every other construct as text', () => {
    const html = renderMarkdown('# Not a heading\n\n<script>alert(1)</script>\n\n> quote\n\nsnake_case_name', sink).join('\n');
    expect(html).toContain('<p># Not a heading</p>');
    expect(html).toContain('&lt;script&gt;alert(1)&lt;/script&gt;');
    expect(html).toContain('&gt; quote');
    expect(html).toContain('snake_case_name');
    expect(html).not.toContain('<script');
  });

  it('escapes Angular template syntax', () => {
    const content = render('RICH_TEXT', { markdown: 'Total {{ secret }} @if (x) { y }' });
    expect(content).toContain("Total {{ '{' }}&#123; secret &#125;&#125; &#64;if (x) &#123; y &#125;");
    expect(content).not.toContain('{{ secret }}');
  });

  it('keeps backticks, backslashes and ${ from ending the emitted template literal', () => {
    const content = render('RICH_TEXT', { markdown: 'a \\ b ${c} `d`' });
    const source = ts.createSourceFile('x.ts', content, ts.ScriptTarget.Latest, true);
    const diagnostics = (source as unknown as { parseDiagnostics: unknown[] }).parseDiagnostics;
    expect(diagnostics).toHaveLength(0);
    expect(content).toContain('a \\\\ b $&#123;c&#125; <code>d</code>');
  });

  it('writes no innerHTML binding and no markdown dependency', () => {
    const content = render('RICH_TEXT', { markdown: '**x**' });
    expect(content).not.toContain('innerHTML');
    expect(content).not.toMatch(/import .*(marked|markdown|showdown|remark)/i);
  });

  it('refuses a link with a scheme that is not allowed, javascript: included', () => {
    expect(failure('RICH_TEXT', { markdown: '[x](javascript:alert)' })).toContain("key 'markdown'");
    expect(failure('RICH_TEXT', { markdown: '[x](data:text/html,a)' })).toContain("key 'markdown'");
  });
});

describe('typed props that fail', () => {
  it('name the view, the node and the key', () => {
    expect(failure('HERO', { eyebrow: 'x' })).toBe(
      "view 'Page': the HERO block at regions[0].components[0]: props do not match the HERO definition in " +
        "block-props.schema.json: key 'title' is required",
    );
  });

  it('refuse an unknown key, at the top and inside a nested object', () => {
    expect(failure('HERO', { title: 'T', colour: 'red' })).toContain("key 'colour' is not a key of this block");
    expect(failure('HERO', { title: 'T', image: { src: '/a.png', alt: '', extra: 1 } })).toContain("key 'image.extra'");
    expect(failure('IMAGE', { src: '/a.png', alt: '', extra: 1 })).toContain("key 'extra'");
  });

  it('name the index of a link whose href is refused', () => {
    expect(failure('NAV', { links: [{ label: 'a', href: '/a' }, { label: 'b', href: 'javascript:alert(1)' }] })).toContain(
      "key 'links[1].href'",
    );
  });

  it('refuse text props from a 0.11 app, and props that are not an object', () => {
    const text = generateView.bind(null, ViewMetadataSchema.parse({
      name: 'Old',
      regions: [{ components: [{ type: 'HERO', props: 'Welcome' }] }],
    }), DEFAULT_CONFIG);
    expect(text).toThrow(/view 'Old': the HERO block at regions\[0\]\.components\[0\]: props are not valid JSON/);
    expect(failure('HERO', ['a'])).toContain('props are not a JSON object');
    expect(failure('HERO', 'text')).toContain('props are not a JSON object');
  });

  it('name a key of the wrong type, a value outside an enum and a width without a height', () => {
    expect(failure('HERO', { title: 1 })).toContain("key 'title' must be of type string");
    expect(failure('IMAGE', { src: '/a.png', alt: '', loading: 'x' })).toContain("key 'loading' must be one of \"lazy\", \"eager\"");
    expect(failure('HERO', { title: 'T', image: { src: '/a.png', alt: '', width: 3 } })).toContain(
      "key 'image.height' is required when 'width' is set",
    );
  });

  it('refuse an empty object when the definition requires a key', () => {
    expect(failure('NAV', {})).toContain("key 'links' is required");
  });
});

describe('a typed block with no props', () => {
  const generate = (type: string, props?: string) =>
    generateView(ViewMetadataSchema.parse({
      name: 'P',
      regions: [{ components: [{ type, props, children: [{ type: 'CONTAINER' }] }] }],
    }), DEFAULT_CONFIG).content;

  it.each([...TYPED_BLOCKS])('renders a %s block as its wrapper and its children, validated against nothing', (type) => {
    for (const props of [undefined, '']) {
      const content = generate(type, props);
      expect(content).toContain(`data-block="${type}"`);
      expect(content).toContain('data-block="CONTAINER"');
      expect(content).not.toMatch(/<(h2|h3|img|figcaption|ul|li|p)\b/);
    }
  });

  it('validates props that are present, an empty object included', () => {
    expect(() => generate('HERO', '{}')).toThrow(/key 'title' is required/);
  });
});

describe('a url that a browser reads as protocol-relative', () => {
  it.each(['/\\host/x.png', '/\thost/x.png', '/\n/host/x.png'])('is refused in an image src: %j', (src) => {
    expect(failure('IMAGE', { src, alt: '' })).toContain("key 'src'");
  });

  it.each(['/\\host/x', '/\t/host/x'])('is refused in a link href: %j', (href) => {
    expect(failure('NAV', { links: [{ label: 'a', href }] })).toContain("key 'links[0].href'");
  });

  it('is refused in a markdown link', () => {
    expect(failure('RICH_TEXT', { markdown: '[x](/\\host/x)' })).toContain("key 'markdown'");
  });
});

describe('the other blocks keep their rendering', () => {
  it.each(['CONTAINER', 'LIST'])('prints the props text of a %s', (type) => {
    const content = generateView(ViewMetadataSchema.parse({
      name: 'Plain',
      regions: [{ components: [{ type, binding: { source: 'STATIC' }, props: 'Free text' }] }],
    }), DEFAULT_CONFIG).content;
    expect(content).toContain('Free text');
  });
});

describe('determinism', () => {
  it('yields the same bytes twice', () => {
    const props = { links: [{ label: 'A', href: '/a' }, { label: 'B', href: 'https://example.com' }] };
    expect(render('NAV', props)).toBe(render('NAV', props));
  });
});
