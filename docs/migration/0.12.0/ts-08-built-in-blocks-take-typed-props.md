---
title: "0.12.0 migration step: `exeris-codegen-ts`: HERO, CARD, IMAGE, RICH_TEXT and NAV take typed props"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### `exeris-codegen-ts`: HERO, CARD, IMAGE, RICH_TEXT and NAV take typed props

The `props` of a HERO, CARD, IMAGE, RICH_TEXT or NAV block is a JSON object checked against that block's definition in `block-props.schema.json`. In 0.11 the same attribute was free text that the generator printed inside the element. The generator now writes the values into the template as HTML, so the prerendered page carries them, and it fails the run when the props do not hold.

An author of 0.11 text props changes each of the five blocks:

| Block | 0.11 `@Block(props)` | 0.12 `@Block(props)` |
|:--|:--|:--|
| HERO | `Welcome` | `{"title":"Welcome"}`, with optional `eyebrow`, `lede`, `image` and `links` |
| CARD | `Authored content` | `{"title":"Authored content"}`, with optional `eyebrow`, `body`, `href` and `image` |
| IMAGE | `Team photo` | `{"src":"/assets/team.png","alt":"Team photo"}`, with optional `width` and `height` (both or neither), `caption` and `loading` |
| RICH_TEXT | `About this site` | `{"markdown":"About this site"}` |
| NAV | `Links` | `{"links":[{"label":"Home","href":"/home"}]}`, with an optional `label` |

A key the definition does not list is refused. Text that is not a JSON object fails generation, naming the view, the node and the key:

```text
view 'Home': the HERO block at regions[0].components[0]: props are not valid JSON (SyntaxError: Unexpected token 'W', "Welcome" is not valid JSON); a HERO block takes a JSON object (see block-props.schema.json): Welcome
view 'Home': the HERO block at regions[0].components[0]: props do not match the HERO definition in block-props.schema.json: key 'colour' is not a key of this block
```

A block with no props renders its wrapper and its children with no typed content and is not validated. Props that are present are validated, an empty object `{}` included, so give a block either no props or the props its definition requires.

#### What each block emits

The values below are the output of the sample app the generator's CI builds. Text is escaped for HTML and for Angular template syntax (`{`, `}` and `@` become entities, and `{{` is written so that it does not open an interpolation).

HERO, with a link to a route:

```html
<section class="exeris-hero bg-exeris-primary text-white p-8 rounded-md" data-block="HERO">
  <p class="exeris-hero-eyebrow text-sm uppercase tracking-wide">Static site</p>
  <h2 class="exeris-hero-title text-3xl font-bold">A front with no backend</h2>
  <p class="exeris-hero-lede mt-2 text-lg">Pages {{ '{' }}&#123; authored &#125;&#125; at build time</p>
  <div class="exeris-hero-links mt-4 flex gap-4">
    <a routerLink="/about-us" class="exeris-link exeris-link-primary">Read more</a>
  </div>
</section>
```

CARD, whose `href` links its title:

```html
<article class="exeris-card p-4" data-block="CARD">
  <h3 class="exeris-card-title text-lg font-semibold"><a routerLink="/about-us">Authored content</a></h3>
  <p class="exeris-card-body">Typed props</p>
</article>
```

IMAGE, with a caption:

```html
<figure class="exeris-image" data-block="IMAGE">
  <img src="/assets/diagram.svg" alt="How a page is built" width="640" height="360" loading="lazy" class="max-w-full h-auto">
  <figcaption>From metadata to HTML</figcaption>
</figure>
```

RICH_TEXT, from the markdown `## About this site`, a paragraph with `**metadata**` and `` `no` ``, and a list:

```html
<div class="exeris-rich-text prose dark:prose-invert max-w-none" data-block="RICH_TEXT">
  <h2>About this site</h2>
  <p>Built from <strong>metadata</strong>, with <code>no</code> runtime parser.</p>
  <ul>
    <li>typed props</li>
    <li><a href="https://example.com/docs">the docs</a></li>
  </ul>
</div>
```

NAV:

```html
<nav class="exeris-nav flex gap-4" data-block="NAV" aria-label="Footer">
  <ul class="flex gap-4">
    <li><a routerLink="/home" class="exeris-link">Home</a></li>
    <li><a href="https://example.com/docs" class="exeris-link">Docs</a></li>
  </ul>
</nav>
```

RICH_TEXT renders paragraphs, headings `##` to `####`, emphasis, strong, inline code, links and flat lists at generation time; raw HTML and every other construct is written as text. The emitted app gains no markdown dependency and no `innerHTML` binding.

#### Links and image sources

A url that starts with `/` is a `routerLink`; `http:`, `https:`, `mailto:`, `tel:` and `#` are an `href`. Any other scheme, `javascript:` included, fails generation naming the key. An image `src` is an absolute path or an `http(s):` url. A page that has a `routerLink` imports `RouterLink` from `@angular/router`.

#### The schema

`block-props.schema.json` (JSON Schema 2020-12) ships in the package and is exported as `@exeris/codegen-ts/schemas/block-props.schema.json`; the generator validates with the Zod schemas the file is derived from, so a third party that validates with the file gets the same answers. Removing or narrowing a key of it is breaking, and adding an optional key is additive.

GRID, CONTAINER, LIST, SLOT and FORM are not affected: their `props` print as before. `exeris-codegen-ts` gains no runtime dependency: its dependencies stay `commander`, `picocolors` and `zod`.
