# @exeris/codegen-ts

> Exeris front-end code generator: emits an Angular 22 application

Generates TypeScript interfaces, Angular services, form components, and list components from Exeris domain metadata.

## Features

- 🎯 **Angular 22** - Standalone components, Signals, Control Flow, Resource API
- 📝 **TypeScript Types** - Interfaces and Zod schemas from Java domain models
- 🔧 **Services** - HttpClient-based services with full CRUD support
- 📋 **Form Components** - Angular Signal Forms with validation (ADR-093)
- 📊 **List Components** - Data tables with pagination, sorting, filtering
- 🎨 **Tailwind CSS** - Modern utility-first styling out of the box
- ✅ **Zod Validation** - Runtime validation schemas for type safety
- 🔒 **Security First** - Minimal dependencies (picocolors instead of chalk) to reduce supply chain risk

## Installation

Published to npmjs under the `@exeris` scope, at the same version as the `eu.exeris` Maven
artefacts it releases with. Pin it to the tooling version your build uses.

```bash
npm install --save-dev @exeris/codegen-ts@<tooling-version>
npx exeris-gen --help
```

The package is the `exeris-gen` command line; it exports no library API. Its one export besides
`package.json` is `@exeris/codegen-ts/schemas/block-props.schema.json`, the schema of the built-in
blocks' `@Block(props)` (see [Built-in blocks](#built-in-blocks-typed-props)).

## Quick Start

### 1. Generate domain metadata (Java)

Run Maven compile to generate metadata from `@ExerisDomain` annotated classes:

```bash
mvn clean compile
```

This creates JSON metadata files in `target/classes/exeris-metadata/`.

### 2. Run code generator

```bash
exeris-gen generate --input target/classes/exeris-metadata --output src/app/generated
```

### 3. Use generated code

```typescript
import { ProductService } from './generated/services/product.service';
import { ProductFormComponent } from './generated/components/product-form.component';
import { ProductListComponent } from './generated/components/product-list.component';
```

## CLI Reference

### `exeris-gen generate`

Generate frontend code from domain metadata.

```bash
exeris-gen generate [options]

Options:
  -i, --input <path>     Input path for metadata JSON files (default: "target/classes/exeris-metadata")
  -o, --output <path>    Output directory for generated code (default: "src/app/generated")
  --api-base <path>      Prefix in front of every generated service URL (default: "" —
                         the emitted client requests exactly what the emitted
                         kernel router serves)
  --app-name <name>      Application name: the app title, route titles and the scaffold's
                         package name (default: "Exeris Foundation")
  --framework <name>     Target framework: angular only; any other value is refused (default: "angular")
  --styling <name>       Accepted and printed; no generator reads it (default: "tailwind")
  --backend <name>       Backend target: KERNEL only (default: "KERNEL")
  --no-zod               Skip Zod schema generation
  --no-services          Skip service generation
  --no-forms             Skip form component generation
  --no-lists             Skip list component generation
  --no-details           Skip detail component generation
  --no-stores            Skip Signal store generation
  --no-sagas             Skip saga state-machine generation
  --no-events            Skip domain-event handler and event bus generation
  --no-scaffold          Emit no Angular project or app-shell file; write the generated
                         tree at the output root, for an app you already own (see below)
  --render <mode>        How the scaffolded app renders: csr (default, browser only) or
                         ssg (static prerender of the @View pages; see below)
  --tests                Emit specs for the generated surface plus the Vitest runner that
                         executes them (adds a test target, tsconfig.spec.json and the
                         vitest + jsdom devDependencies). Opt-in; off by default.
  --peer <name=ref>      Import a peer's DTOs. <name> is the name YOU give the peer — it
                         becomes the directory and import path its types are reached by.
                         <ref> is the peer's contract: a directory, a .jar, or
                         mvn:<groupId>:<artifactId>:<version>. Repeatable.
  --overwrite            Also replace the files the generator would keep: an existing file
                         no previous run generated, and a file written once for you to edit
                         (see "Regenerating" below)
  --dry-run              Show what would be generated without writing files
  -v, --verbose          Verbose output
```

### `exeris-gen init`

Create a configuration file.

```bash
exeris-gen init [options]

Options:
  -f, --force          Overwrite existing config file
  --views-only         Preset for @View pages generated into an app you own: every entity
                       generator off and "scaffold": false
  --app-name <name>    Application name to write into the config (either preset;
                       default: "Exeris Foundation")
```

Without `--views-only` the file holds every configuration key that has a default, at its default. With it, the entity
generators (services, forms, lists, details, stores, sagas, events, Zod schemas and tests) are off,
so for metadata that declares no entity or enum a run emits the `@View` pages, their routes and
`view.routes.ts`, and nothing else. An entity or enum still gets its types, the enum module and the
barrel `index.ts`:

```bash
exeris-gen init --views-only --app-name "Exeris Web"
exeris-gen generate
```

## Configuration File

Create `exeris-codegen.json` in your project root. A key that has a CLI flag, such as
`inputPath` for `--input`, takes the flag's value only when you actually type the flag, so the
file is the place to put settings you want to keep. A key marked file-only below has no flag.


```json
{
  "inputPath": "target/classes/exeris-metadata",
  "outputPath": "src/app/generated",
  "framework": "angular",
  "styling": "tailwind",
  "standalone": true,
  "signals": true,
  "lazyRoutes": true,
  "generateZod": true,
  "generateServices": true,
  "generateForms": true,
  "generateLists": true,
  "apiBasePath": "",
  "peers": [
    { "name": "billing", "path": "../billing-service/target/contract" },
    { "name": "shipping", "coordinate": "eu.acme:shipping:1.4.0" }
  ],
  "mavenLocalRepository": "~/.m2/repository",
  "mavenRepositories": ["https://repo.maven.apache.org/maven2"],
  "customBlocks": {
    "StarRating": { "import": "../blocks/star-rating.component", "symbol": "StarRatingComponent" }
  },
  "viewHeading": "title",
  "eventBusEndpoint": "/orders/events",
  "render": "ssg",
  "siteUrl": "https://example.com",
  "sitemap": true
}
```

### `customBlocks`: the components behind `@View` CUSTOM blocks

A CUSTOM block renders the element its `customType` names, kebab-cased (`StarRating` →
`<star-rating>`). The emitted page imports the component behind it, from the `customBlocks` entry keyed by that
`customType` exactly as the IR writes it or, when there is no entry, from the component in
`customBlocksDir` whose selector matches (below), and lists the class in its `imports`.
`import` is written verbatim into the page, which is emitted at `src/app/pages/<view>.component.ts`,
so a relative specifier resolves from there. The component's selector must be the kebab-cased
`customType`.

A block's `@Block(props)` is JSON. It becomes a field of the page (`blockProps1`, `blockProps2`, …
in template order) holding the JSON literal `as const`, bound as `[props]="blockProps<N>"`, so the
component declares an input named `props`. Emitting `as const` preserves literal types so
union-typed inputs type-check under strict templates. A block without props gets no binding.

Generation fails when a view uses a CUSTOM block that declares no `customType`, whose `customType`
has no entry and no single component in `customBlocksDir` declaring its selector, or whose props are
not valid JSON. A missing `customType` or invalid props fail with a message that names the view and
the block's place in it. A `customType` that no component in `customBlocksDir` resolves fails with a
message that names the `customType`, the expected selector and the directory read. Generation also fails when `customBlocks` maps one class name (`symbol`) from two different modules;
that message names the view, the class and both modules. This option is file-only; it has no CLI
flag.

### `customBlocksDir`: CUSTOM blocks found by their selector

A CUSTOM block needs no `customBlocks` entry. The CLI reads `customBlocksDir` before it
composes the run and resolves each `customType` without an entry from a component in it. `customBlocks`
stays as an override: an entry wins, and its `customType` is not looked up.

| Key | Default | Meaning |
|---|---|---|
| `customBlocksDir` | `src/app/blocks` | The directory of the block components, relative to the app root: `outputPath` with the scaffold on (the pages are written to `src/app/pages/`, so the default is a sibling of them), the working directory with `scaffold: false` |

For a `customType` `T`, the component is the one `*.ts` file directly in the directory (not
`*.spec.ts`, not a sub-directory) that contains a `selector` string literal equal to the kebab-cased
`T`, the element the page emits. Its class is the first `export class` after that literal, and the
import is the relative path from the emitted `pages/` directory to the file, without `.ts`. The
file's name does not matter. A `customType` written with a package (`com.shop.PriceTag`) matches the
selector of its simple name (`price-tag`).

Generation fails when no file declares the selector, or more than one does. The message names the
`customType`, the expected selector, the directory it read, and the files that matched. A run whose
working directory has no block directory, a preview in a scratch directory for one, fails on every
CUSTOM block without an entry.

The lookup is a text search over the code of each file: a `selector: '…'` literal inside a comment
or inside another string does not count, and a regular-expression literal is not recognised as
such. It is case-exact: a selector `Stat-Tile` is not `stat-tile`. A symbolic link in the directory
counts when it resolves to a regular file inside the app root; any other link is ignored. Files are read in code-unit order of name, so the same
metadata, config and directory give the same output. On a case-insensitive file system two names that
differ only by case cannot both exist; where they do (a case-sensitive one), each is read and two
matches fail the run. `customBlocksDir` must stay inside the app root: an absolute path, a `..` that
climbs out and a symbolic link that resolves outside are refused. The directory is only read; nothing
is written into it. The key is file-only; it has no CLI flag.

### Built-in blocks: typed props

The `@Block(props)` of a HERO, CARD, IMAGE, RICH_TEXT or NAV block is a JSON object that must match
its definition in `block-props.schema.json`, the file the package exports. The generator validates
with the Zod schemas that file is derived from (`npm run generate:schema` rewrites it), so a tool that
validates with the file gets the same answers:

| Block | Props | Emitted |
|---|---|---|
| HERO | `title`, `eyebrow`, `lede`, `image`, `links` | `<section>` with an `<h2>`, the lede, the image and the links |
| CARD | `title`, `eyebrow`, `body`, `href`, `image` | `<article>`; `href` links the title, or the body when there is no title |
| IMAGE | `src`, `alt`, `width`, `height` (both or neither), `caption`, `loading` | `<figure><img></figure>`, and a `<figcaption>` when captioned |
| RICH_TEXT | `markdown` | HTML rendered at generation time from paragraphs, headings `##` to `####`, emphasis, strong, inline code, links and flat lists; every other construct, raw HTML included, is text |
| NAV | `label`, `links` | `<nav>` with a `<ul>` of links |

A link is `{ "label": …, "href": …, "variant": "primary" | "secondary" | "link" }`. An `href` that
starts with `/` is a `routerLink`; `http:`, `https:`, `mailto:`, `tel:` and `#` are an `href`; any
other scheme fails generation. Text is escaped for HTML and for Angular template syntax. The emitted
app takes no markdown dependency and no `innerHTML` binding. A key the definition does not list, props
that are not a JSON object, or a missing required key fail generation with the view, the block's
place in it and the key. A block with no props renders its wrapper and its children with no typed content and is not validated; props that are present are validated. GRID, CONTAINER,
LIST, SLOT and FORM print their props as text.

### `viewHeading`: the heading of a `@View` page

`"title"`, the default, heads every emitted `@View` page with an `<h1>` holding the view's `title`,
or its name when it declares none. `"none"` emits no `<h1>`, for pages whose own blocks carry the
headline, such as a HERO with one; the rest of the page is unchanged. Either way the page's route
keeps the view's `title`, which sets the document title, and the navigation label stays the same.
The option applies to every `@View` page of the run. It is file-only; it has no CLI flag.

`viewHeadings` sets it for one view, keyed by the view's name; a view without an entry takes
`viewHeading`. A landing page whose HERO block carries the headline goes without the `<h1>` while
the other pages keep it:

```json
{
  "viewHeading": "title",
  "viewHeadings": { "Landing": "none" }
}
```

### `eventBusEndpoint`: the feed behind `EventBusService`

`EventBusService` opens one `EventSource` on the URL `eventBusEndpoint` names and hands every
frame to the entity event handlers (`events/<entity>.events.ts`). No generated server route serves
a feed across every entity, since it would cross every entity and every tenant, so there is no
default: the consumer names the endpoint of the feed it runs.

With no `eventBusEndpoint`, the event surface is not emitted: no `events/event-bus.service.ts`, no
`events/<entity>.events.ts` (each handler injects the bus), and none of their exports in the app
barrel. `--no-events` still turns the surface off when the key is set. The value is written into
the service as its endpoint. This option is file-only; it has no CLI flag.

## The dev server (`npm start`)

An app with a backend starts with `ng serve --proxy-config proxy.conf.js`. The kernel application
serves each entity's API on the path its pages use: `/orders` is the list endpoint and the list
page. `proxy.conf.js` has one rule per entity path (`apiBasePath` followed by the path, the URLs the
emitted services call), and every rule forwards to `http://localhost:8443` except a request whose
`Accept` header includes `text/html`. That request is a browser navigation, such as a deep link or a
refresh, and the dev server answers it with `index.html`. An `HttpClient` call or an `EventSource`
does not ask for HTML, so it reaches the kernel application.

`proxy.conf.js` is a seed: change the target port there. Because a regeneration keeps it, an entity
added after the file was written has no rule until you add one, copying an existing line; delete
the file, or run with `--overwrite`, to have it written again with every entity. An app without a
backend has no proxy and starts with `ng serve`.

## Regenerating

The generator records every file it owns in `.exeris-codegen-manifest` at the output root. On the
next run, the previous manifest decides what it may replace and delete.

**Seed files** are written once for you to edit: `package.json`, `angular.json`, `tsconfig.json`,
`tsconfig.app.json`, `tsconfig.spec.json`, `.postcssrc.json`, `proxy.conf.js`, `src/main.ts`,
`src/index.html`, `src/styles.css`, `src/environments/environment.ts`,
`src/environments/environment.development.ts`, `src/app/app.config.ts`, `src/app/app.component.ts`,
`src/app/app.routes.ts`, under `render: 'ssg'` also `src/main.server.ts`,
`src/app/app.config.server.ts` and `src/app/app.routes.server.ts`, and the auth service template
`core/auth.service.ts`. `proxy.conf.json`, which the scaffold does not write, is treated as
a seed: an app that has one keeps it, and the run drops it from the manifest.

**Owned scaffold files** are rewritten on every run from the metadata: `src/app/app.routes.generated.ts`
(every route, with its guards), `src/app/shell/app-shell.component.ts` (the navigation),
`src/app/layouts/<layout>.layout.ts` for each distinct `@View.layout`, kebab-cased, `src/app/shell/not-found.component.ts`
when no view is routed at `404`, `src/favicon.ico` and, under `render: 'ssg'`, `src/app/app.routes.server.generated.ts`,
`exeris-postbuild.mjs` and, with `sitemap`, `src/robots.txt` and `src/sitemap.xml`. The seeds `app.routes.ts` and
`app.component.ts` only compose them.

| On disk | Without `--overwrite` | With `--overwrite` |
|---|---|---|
| absent | written, then owned | written, then owned |
| owned, content differs | rewritten | rewritten |
| owned seed file | kept | rewritten |
| present, not in the manifest (hand-written, or a first run into a populated directory) | kept, and not owned | rewritten, then owned |
| a symbolic link, or reached through one below the output root | kept, and not owned | a link at the path is replaced, never written through; nothing is written through a linked directory |
| owned, no longer generated | deleted | deleted |
| owned seed file or link, no longer generated | kept, and no longer owned | kept, and no longer owned |

A regenerated page whose metadata changed is therefore rewritten without any flag, and a removed
`@View` or entity takes its files with it. A file you write beside the generated ones is never
touched, because it is not in the manifest. To take a generated file over, move it out of the output
directory and stop generating it (remove the view or turn its generator off); a file the generator
still produces is created again at its old path.

**Line endings** are not a change. A file is compared with CRLF folded to LF, so a tree you keep as
CRLF (for example under `core.autocrlf=true`) is reported unchanged and left untouched. When a
differing file is replaced and is CRLF on disk (it holds a line ending and every `\n` is preceded by
`\r`), the new content is written as CRLF; a file with any bare `\n`, and every new file, is written
as LF.

**A manifest written by 0.9.x or earlier** carries no `# ownership: written` line. Those releases
recorded every file they produced, including files they skipped because they already existed, so
on the first run with such a manifest an entry is owned only when the file already holds what this
run generates, starts with the header the generator writes (its provenance line or its do-not-edit
notice, within the first 10 lines), or is a seed file. A generated file whose content changed is
therefore rewritten as usual, and deleted when no longer generated; a hand-written file at a
generated path, which has no such header, is kept and dropped from the manifest, generated or not.
A file copied from generated output keeps the header and is treated as generated. The run writes
the manifest in the current format.

**A missing or empty metadata directory** generates and deletes nothing: a wrong `--input`, or a
`mvn clean` without a compile after it, must not empty the output tree. A missing directory fails
the run. This differs from the Java `OutputWriter`, for which a run with no entities is a valid
state that prunes the tree. To remove everything after deleting the last entity and view, delete
the generated files yourself.

`--dry-run` lists what each file would get (create, rewrite, unchanged, keep, skip) and every file
the run would prune or release, and changes nothing.

Commit the output directory, manifest included: the manifest is what tells the next run, on any
machine, which files are the generator's.

## Generating into an existing Angular app (`scaffold: false`)

By default the output is a complete Angular application: `package.json`, `angular.json`, the
`tsconfig` files, `src/main.ts`, `src/index.html`, the styles and environments, and the app shell
(`app.config.ts`, `app.component.ts`, `app.routes.ts`), with the generated tree under `src/app/`.

With `"scaffold": false` (or `--no-scaffold`) the output directory is a folder inside an app you
already own, such as `src/app/generated`. No project or app-shell file is emitted, and the
generated tree is written at the output root:

```
src/app/generated/
├── pages/
│   ├── about.component.ts
│   └── about.route.ts
├── view.routes.ts            # every @View route, as one array
├── view.routes.server.ts     # prerenderable view routes, under render: 'ssg'
└── index.ts                  # the barrel, when the metadata declares an entity or an enum
```

Spread the view routes into your own routes file; which page `''` redirects to is yours to decide:

```typescript
import { Routes } from '@angular/router';
import { viewRoutes } from './generated/view.routes';

export const routes: Routes = [...viewRoutes];
```

Each view route carries the view's name in its `data`, as `data: { view: '<ViewName>' }`, so an app
shell, a navigation highlight or analytics can read the active view from
`route.snapshot.data['view']` without parsing the path, which follows `@View.route` and changes with
it.

Under `render: 'ssg'`, spread `viewServerRoutes` into your `app.routes.server.ts`:

```typescript
import { RenderMode, ServerRoute } from '@angular/ssr';
import { viewServerRoutes } from './generated/view.routes.server';

export const serverRoutes: ServerRoute[] = [
  ...viewServerRoutes,
  { path: '**', renderMode: RenderMode.Client },
];
```

What the scaffold would otherwise provide is then your app's to provide: `provideHttpClient()` when
an emitted service or store calls the API, the `@exeris/ui-kit` styles and Tailwind, and the npm
dependencies the emitted files import (`zod`, `@angular/cdk`, `@angular/forms`, as the enabled
generators require). A page bound to an entity (`binding.source = ENTITY`) injects that entity's
store, which needs the store, service and type generators on.

Switching an existing output directory from the scaffold to no scaffold deletes the generated files
under `src/app/` that the previous run wrote, because the tree moves to the output root. The seed
files (`package.json`, `angular.json`, `app.routes.ts`, …) are kept and are no longer the
generator's; delete them yourself if the directory is no longer an app.

## Static prerender (`render: 'ssg'`)

With `"render": "ssg"` (or `--render ssg`) the scaffold is a static site: `ng build` writes an HTML
file for each page it can render at build time, and a static file host serves them. The default,
`"csr"`, is a browser-only app.

`ssg` adds four files, three of them seeds and one owned, besides the post-build step:

- `src/main.server.ts`, the server entry the build bootstraps for each prerendered route;
- `src/app/app.config.server.ts`, the browser configuration plus
  `provideServerRendering(withRoutes(serverRoutes))`;
- `src/app/app.routes.server.ts`, which spreads the owned file below and ends with the `**` client
  fallback;
- `src/app/app.routes.server.generated.ts`, owned: rewritten on every run, it holds the render mode of
  every route derived from the metadata.

It also writes the owned `exeris-postbuild.mjs` (see [the not-found page](#the-not-found-page-and-404html)),
and changes four: `angular.json` (`"server": "src/main.server.ts"`, `"outputMode": "static"`),
`package.json` (`@angular/ssr`, `@angular/platform-server`), `tsconfig.app.json` (the server entry)
and `app.config.ts` (`provideClientHydration(withEventReplay())`, so the browser takes over the
prerendered DOM and replays clicks made before hydration finished).

The server routes decide what is prerendered:

| Route | Render mode | Why |
|---|---|---|
| a `@View` page whose path has no `:param` or wildcard and that binds no entity | `Prerender` | its content is authored, so the HTML the build writes is the page |
| `''`, when the app redirects it | `Prerender` | written as the root `index.html`, a page that sends the browser on to the redirect target |
| a page with a `:param` in its path | `Client` (through `**`) | the metadata does not list the parameter's values; add `getPrerenderParams` to its entry to prerender it |
| a page bound to an entity (`binding.source = ENTITY`), and every entity list, detail and form route | `Client` (through `**`) | it loads its data from the kernel API on init, which no build reaches |
| anything else, including routes you add | `Client` (`**`) | |

`ng build` writes `dist/<app>/browser/<route>/index.html` for each prerendered route and
`index.csr.html`, the browser shell, for the rest; configure the host to serve `index.csr.html` for a
path with no file of its own. No server bundle is produced.

The render modes are in the owned `app.routes.server.generated.ts`, so a page added to the metadata
is routed, listed and prerendered by the next run, with no edit to a seed. Switching an existing app
from `csr` to `ssg` writes the four new files, but keeps the four changed seeds as they are; merge their `ssg` form
(regenerate into an empty directory to see it) or rerun with `--overwrite`. Until `@angular/ssr`
is installed the build fails on the new files, and until `angular.json` names the server entry it
prerenders nothing. A run under `ssg` that keeps an existing `angular.json`, as a seed or as a file
no previous run generated, prints a warning naming the four files; `--dry-run` prints it too.

With `scaffold: false` there is no `angular.json` or app configuration to change: the server entry and
builder options belong to the app that owns them. Under `render: 'ssg'`, the generator emits
`view.routes.server.ts` next to `view.routes.ts`, exporting `viewServerRoutes: ServerRoute[]` for your
`app.routes.server.ts` to spread.

### The not-found page and `404.html`

The `PAGE` view whose `route` is `404` is the not-found page, and `notFoundRoutes` in the owned
`app.routes.generated.ts` routes `**` to it. With no such view the scaffold writes the owned
`shell/not-found.component.ts` and routes it at `404` and as `**`. Two views routed at `404` fail
generation. Under `render: 'ssg'`, `404` is prerendered, the owned `exeris-postbuild.mjs` copies it
to `404.html`, and the scaffold's `package.json` builds with `ng build && node exeris-postbuild.mjs`;
a kept `package.json` whose build script lacks the step makes the run print a warning. Under
`csr` the post-build step is not generated, and a kept `package.json` that still runs it makes the
run print a warning. A not-found view that reads entity data is not
prerendered, so the post-build step fails until it reads none.

### `sitemap` and `siteUrl`: `sitemap.xml` and `robots.txt`

Under `render: 'ssg'` with the scaffold on, `"sitemap": true` writes the owned `src/sitemap.xml`
and `src/robots.txt`, and the generated `angular.json` copies both to the build output. The sitemap
lists the prerendered `@View` pages, sorted, with no `lastmod`; `robots.txt` allows every agent and
names the sitemap. With no prerendered page there is no `sitemap.xml`, and `robots.txt` names none.
`siteUrl` is an absolute `http(s)` URL, with an optional path prefix and no query or fragment, that
the `<loc>` entries are built from. `sitemap` without `siteUrl` stops generation with
`SitemapConfigError`. Both keys are file-only. `angular.json` is a seed, so an app that already
has one adds the two asset entries itself.

## Peer contracts (mesh)

An app that talks to a peer service can generate that peer's DTOs instead of retyping them
([ADR-048](https://github.com/exeris-systems/exeris-tooling/blob/main/docs/adr/ADR-048-cross-app-contract-mesh.md)).
A peer's **contract artifact** is
a directory holding its `cap-manifest.json` and the metadata of the entities it provides:

```
billing-contract/
├── cap-manifest.json          # required — schemaVersion >= 2
└── exeris-metadata/
    ├── Order.json
    └── enum_OrderStatus.json
```

```bash
exeris-gen generate --peer billing=../billing-contract --peer shipping=../shipping-contract
```

A peer is declared by exactly one of a path (`peers[].path`: a contract directory, a directory holding
`META-INF/exeris/contract/`, or the backend's `.jar`) or a Maven coordinate (`peers[].coordinate`, or
`--peer billing=mvn:eu.acme:billing:1.2.0`). A jar is read in memory: only the entries under
`META-INF/exeris/contract/` are looked at and nothing is extracted. A coordinate is looked up in the local
Maven repository (`mavenLocalRepository`, default `~/.m2/repository`), then downloaded over HTTPS from
`mavenRepositories` (default Maven Central). A download is a release version only, is checked against the
repository's `.sha1` before use, and is not cached; a SNAPSHOT resolves from the local repository only; no
credential is read.

A run with peers and no local entity, enum, view or standalone saga emits only the contracts, at the output root
(`<output>/peers/<name>/`), with no Angular app scaffold — for a consumer that is not an Angular app.

Three things to know:

- **You name the peer.** Nothing in an Exeris artifact carries an application identity, and the
  name lands in *your* import paths, where it has to survive the producer renaming itself.
- **Each peer gets its own namespace**, its own enum module and its own barrel, and is never
  re-exported from your app's `types/` barrel. Two peers may both call an entity `Order`; that
  compiles only because neither is merged into anyone else's namespace.
- **The manifest is required.** A directory of metadata alone is not a contract — the build
  fails, naming the peer, rather than importing something it cannot check.

Peers in one build are the same shape supplied from a local path — the degenerate case, not a
second mode. What is emitted is the peer's DTOs and, for each entity that serves an HTTP API
(`restApi`, which defaults to true), a **client**: `new OrderClient(http, origin)`, with the app's
`HttpClient` and the peer's scheme and authority, requesting the path your own `OrderService` would
and exported from that peer's barrel only. An entity with `restApi = false` keeps its types and has
no client. A run with no local entity, enum, view or standalone saga writes no client, since its consumer need not be
an Angular app, and neither does a run with `--no-services`. The capability registry is the next slice.

## Generated Structure

```
src/app/generated/
├── types/                    # TypeScript interfaces
│   ├── product.types.ts
│   └── customer.types.ts
├── schemas/                  # Zod validation schemas
│   ├── product.schema.ts
│   └── customer.schema.ts
├── services/                 # Angular services
│   ├── product.service.ts
│   └── customer.service.ts
├── components/               # Angular components
│   ├── product-form.component.ts
│   ├── product-list.component.ts
│   ├── customer-form.component.ts
│   └── customer-list.component.ts
├── events/                   # domain-event handlers + the shared bus (only with eventBusEndpoint)
│   ├── event-bus.service.ts
│   └── order.events.ts
├── sagas/                    # one state machine per entity declaring @Saga
│   └── order.saga.ts
├── peers/                    # one self-contained tree per --peer, never merged above
    └── billing/
        ├── types/
        │   ├── enums.ts
        │   └── order.types.ts
        ├── schemas/
        │   └── order.schema.ts
        ├── client/           # one client per entity that serves an HTTP API
        │   ├── page.ts
        │   └── order.client.ts
        └── index.ts          # the peer's own barrel
```

Under `--tests`, each entity also gets `schemas/<entity>.schema.spec.ts` (with Zod schemas on),
`services/<entity>.service.spec.ts` (with services on), `stores/<entity>.store.spec.ts` (with
stores and services on) and `components/<entity>-form.component.spec.ts` (with forms and services
on, for an entity with a form page), run by `npm test`. An app whose routes demand an identity
also gets `core/route-guards.spec.ts` and `core/auth.interceptor.spec.ts` beside the guards and
the interceptor. `docs/generators.md` lists the conditions.

## Generated tests (`--tests`)

Off by default, because turning it on adds to *your* `package.json`. It emits, each where the generator it tests is on:

- `*.schema.spec.ts` — a fixture built from your metadata, asserting the schema accepts it and
  rejects each declared required field's absence;
- `*.service.spec.ts` — the real service driven through Angular's own
  `provideHttpClientTesting()`, asserting the URL and verb of each call. **No mocking library** is
  needed: the double ships with `@angular/common`, which the app already depends on;
- `*.store.spec.ts` — state transitions for load/create/update/delete success and error mapping
  (409 conflict on update vs delete, 422 unprocessable);
- `*-form.component.spec.ts` — Signal Forms controls on create vs edit (`inCreate` / `inUpdate`),
  read-only field exclusion, and a required field that starts blank (no default) blocking submit;
- `route-guards.spec.ts` and `auth.interceptor.spec.ts`, when the guards and the interceptor are
  emitted — `requireAuthenticated` and `requireAnyPermission(...)` against an `AuthService` double,
  and the bearer token sent under `apiBasePath` and withheld from every other URL. The double
  stands in for the auth service seed you complete, so the specs keep passing once you do;
- a `test` target on `@angular/build:unit-test` (Vitest), a `tsconfig.spec.json`, and the two
  devDependencies the runner cannot start without — `vitest` (an *optional* peer of
  `@angular/build`) and `jsdom` (the builder refuses to run without a DOM implementation).

Specs are excluded from `tsconfig.app.json`, so a production `ng build` never requires the test
dependencies.

## Saga state machines

An entity declaring `@Saga` gets `sagas/<entity>.saga.ts`: a `providedIn: 'root'` signal machine
holding the declared steps in order, their status, progress, an estimated time remaining, and
screen-reader announcements — everything a progress UI needs, derived from the metadata you
already wrote.

**It tracks a run; it does not perform one.** No transport for observing a run is emitted: the
kernel flow SPI exposes no per-execution handle to build one from. Saga *orchestration* is
generated on the Java side (the flow definition `saga/<Flow>.java`, run by the kernel flow engine); how a browser
observes it is your application's decision. A saga and each of its steps carry their `description`
into the machine as TSDoc.

A saga whose trigger is `API` has one route, `POST {base}/{id}/saga` ([ADR-113](https://github.com/exeris-systems/exeris-tooling/blob/main/docs/adr/ADR-113-saga-trigger-reaches-the-generated-application.md)),
and the entity's service gets `startSaga(id)`, answering `<Entity>SagaStart` with the instance and
correlation ids. The detail view renders a start button (`data-testid="saga-start"`) beside the
entity's action buttons. A `@Saga` declared without `@ExerisDomain` is a standalone saga: it gets
`sagas/<name>.saga.ts` and an export from the barrel, and nothing else.

So you drive it:

```typescript
const { executionId } = await this.myBackend.startFulfilment(orderId);
this.saga.begin(orderId, executionId);

// then on every update you receive — poll, SSE frame, websocket message, in-process call:
this.saga.applyStatus(snapshot);   // SagaStatusSnapshot
```

`begin` / `failToStart` / `cancelling` / `retrying` / `reset` are the remaining transitions. The
machine, and the `SagaStatusSnapshot` shape it folds, are exported from the app barrel.

## Stream clients

An entity with `@ExerisDomain(realTimeApi = true)` and the `GLOBAL` data scope gets
`services/<entity>.stream.ts`, an `<Entity>StreamClient` over a native `EventSource` (cookie
credentials, no custom headers) with two streams. A stream route that demands identity (see
[Bearer token](#bearer-token)) is opened with `fetch` instead, sending
`Authorization: Bearer <AuthService.token()>`, which an `EventSource` cannot send; the members, the
frames they emit and the reconnect below are the same.

- `stream()` opens `GET {base}/stream`, the live view of the collection, and emits each domain-event
  frame as a `MessageEvent<string>`.
- `spectate(id)` opens `GET {base}/{id}/stream`, the events of one row, and emits
  `<Entity>SpectateFrame`: `{ event, data }` where `event` is the `@DomainEvent` name and `data` the
  payload parsed from the frame's JSON, typed by the event that names it.

```typescript
this.orders.spectate(id).subscribe({
  next: (frame) => {
    if (frame.event === 'OrderPlaced') show(frame.data.total);
  },
  error: (e) => {
    if (e instanceof OrderSpectateError) console.warn(e.status, e.detail);
  },
});
```

The `keep-alive` heartbeat is not emitted. A `stream-error` frame, the server's refusal or failure
after the response head (a problem object with `status`, `title` and `detail`), closes the source and
errors the Observable with `<Entity>SpectateError`; `EventSource` would otherwise reconnect into the
same refusal. A source the browser has given up on errors the Observable too, and unsubscribing
closes it. The stream has no end of its own.

`message`, `open` and `error` are the event types `EventSource` dispatches itself, so no
`@DomainEvent` may carry those names or `keep-alive` or `stream-error`. An entity in a
tenant-partitioned scope (`TENANT`, `UNIVERSE`, or the deprecated `tenantScoped`) gets neither
stream: the events they forward carry no isolation key.

Each `@Action(streaming = true)` gets `services/<entity>.action-streams.ts`, an
`<Entity><Action>StreamClient` whose `stream(id)` opens `POST {base}/{id}/actions/{action}` with
`fetch` and emits `StreamFrame`s (`services/stream-types.ts`), whatever the data scope of the
entity. A tenant-partitioned entity's action stream answers `stream-error` until the route policy
binds the storage context, so its client is generated in its final shape and is unusable until
then; a `GLOBAL` entity's client is not affected. All of these are emitted with services
(`generateServices`, the default).

## Bearer token

The kernel application reads a caller's identity from an `Authorization: Bearer` header only. When
some route of the application demands identity (its access requirement is `authenticated` or
`anyScope`, as in `contract/route-policy.json`, ADR-105), the generator emits
`core/auth.interceptor.ts`, a functional `HttpInterceptorFn` that sets
`Authorization: Bearer <AuthService.token()>` on every `HttpClient` request under `apiBasePath`
while a token is held, together with the `core/auth.service.ts` seed it reads the token from, and
`app.config.ts` registers it with `provideHttpClient(withInterceptors([authInterceptor]))`. The
token is whatever your sign-in passes to `AuthService.setUser`; the interceptor reads no storage of
its own. With `scaffold: false`, add `withInterceptors([authInterceptor])` to your own
`provideHttpClient(...)`.

Route requirements come from declared route access (`@RouteAccess`, `permissions`). With none
declared, or only `PUBLIC`, every route is public, neither file is emitted and `app.config.ts`
registers no interceptor.

The same condition emits `core/route-guards.ts`, two functional `CanActivateFn` guards over
`AuthService`: `requireAuthenticated` and `requireAnyPermission(...permissions)`, any-of. In
the owned `app.routes.generated.ts` each entity page is guarded by the requirement of the backend route it calls first
(list `GET {base}`, detail `GET {base}/{id}`, create `POST {base}`, edit `PUT {base}/{id}`); a
public or undeclared route's page has no guard. A refused navigation returns `false`; no sign-in
route is generated. The guards are rewritten with the file on every run, so a change to the
declared access reaches them without an edit to `app.routes.ts`, the seed that spreads it.

The stream clients use `fetch` or `EventSource`, not `HttpClient`, so the interceptor does not reach
them. A live-view client whose stream routes demand identity sends the token itself (see
[Stream clients](#stream-clients)), and so does a per-action stream client whose action route
demands it: its `POST` carries `Authorization: Bearer <AuthService.token()>` while a token is held.
A stream client on a public or undeclared route sends no token.

## What the entity pages show

- **An entity with `restApi = false`** has no route on the kernel application, so it gets its types,
  Zod schema, event handler and saga machine, and no service, store, list, form or detail component,
  stream client, route, navigation entry, proxy rule or route requirement.
- **A list search box** (`data-testid="list-search"`) appears when the entity's `uiMetadata.searchable`
  is `true` and a `@Field(searchable)` String field exists; it sends the list route's `search`
  parameter, trimmed and cut to 100 characters, when the text is committed.
- **Action buttons** read `@Action(label)`; the title-cased method name is the fallback for a blank label.
  An action parameter that is not required may be left `undefined` in the service method.
- **Event interfaces** declare the fields the publisher sends: the event's `payloadFields` without its
  `sensitiveFields`, and no `occurredAt`, `userId` or `correlationId`.

## Grouped forms and detail views (@UIGroup)

When an entity's metadata declares `@UIGroup` sections (`uiMetadata.groups` is non-empty), the generated
create/edit form and detail view components organise fields into their declared group sections.

- **Ordering**: Groups are rendered in `order` (ascending, defaulting to 999), with ties broken by declaration order.
- **Headings and descriptions**: Each group renders with its `label` (or `name` if `label` is omitted) as the heading, and its `description` underneath when present.
- **Collapsible groups**: A group declared with `collapsible: true` renders as a native `<details>` element with `<summary>` (open by default unless `collapsed: true`). Non-collapsible groups render as `<section>`.
- **Test attributes**: Each group `<section>` or `<details>` element carries `data-testid="group-<name>"`.
- **Field layout**: Fields listed in a group render inside it in the group's declared field order. Fields listed in a group but not rendered by that view (for example, `inCreate = false` in a create form, or hidden fields in a detail view) are skipped.
- **Ungrouped fields**: Fields not assigned to any group continue to render after all group sections, exactly as in ungrouped forms and detail views.
- **Entities without groups**: An entity without `@UIGroup` sections renders its fields with no group section.

## Type Mapping

| Java Type | TypeScript Type | Form Control |
|-----------|-----------------|--------------|
| `String` | `string` | `<input type="text">` |
| `int`, `long`, `double`, `Integer`, `Long`, `Double`, `Float` | `number` (boxed: `number \| null`) | `<input type="number">` |
| `boolean`, `Boolean` | `boolean` (boxed: `boolean \| null`) | `<input type="checkbox">` |
| `BigDecimal`, `BigInteger` | `string` (exact digits) | `<input type="text">` with `inputmode` `decimal` / `numeric` |
| `LocalDate` | `string` | `<input type="date">` |
| `LocalDateTime` | `string` | `<input type="datetime-local">` |
| `Instant`, `OffsetDateTime`, `ZonedDateTime` | `string` | `<input type="text">` holding the ISO-8601 value, zone included |
| `UUID` | `string` | `<input type="text">` |
| `UUID` holding a `MANY_TO_ONE` foreign key, the target generated with its service | `string` | `<select>` of the target's records (`findAll()`), valued by the target's primary key (`id`, or the field `primaryKeyField` names) and labelled by `@Relationship.displayField` (the key when that is empty) |
| an `enum` the processor emitted | the enum's string union | `<select>` |
| another `@ExerisDomain` entity, or a `List` / `Set` / array / `Map` value / `Optional` of one | the entity's type (`Customer`, `Customer[]`, `Record<string, Customer>`, `Customer \| null`), the nested record the server sends | none |
| any other type of the application's own (`Money`) | `unknown` | none |

A type is an enum only when the processor emitted it: a type named like one (`PaymentMode`) that
the enum module does not declare is `unknown`. The Zod schema of a field of another entity is a
lazy reference to that entity's schema, so two entities may reference each other. A field the form
has no control for is left out of the create body, and the edit sends it back as loaded.

A field with `@Field(inUpdate = false)` is disabled while the form edits, and is sent back as loaded.

### The relationship picker

The picker requests one page of the target's list route at size 100, the largest size that route
serves (ADR-096). What it can reach depends on the target:

- **A target with a searchable property** (a `String` field `@Field(searchable = true)` marks, or
  one without `@Field`) gets a search box in front of the select (`data-testid="field-<field>-search"`,
  `maxlength="100"`). Once typing pauses for 250 ms the picker asks
  `findAll({ size: 100, search })`, and the route matches the term case-insensitively as a
  substring of the searchable properties (ADR-096 Amendment 4). While the next term loads the
  select keeps the options it holds, and a chosen record a later term no longer matches keeps its
  label. When rows remain beyond the page, the hint reads "Showing the first 100 matches; type to
  narrow."
- **A target with nothing searchable** keeps the first-page picker, `findAll({ size: 100 })`: a
  target with more rows offers its first 100, and the hint reads "Showing the first 100 options
  only."

The hint appears when the list response reports rows beyond the page it holds (`last` is `false`),
as `data-testid="options-truncated-<field>"`, referenced by the select's `aria-describedby`. The
value a record already holds stays an option whether or not the page lists it. A combobox in place
of the select waits until `@angular/aria` is stable.

## License

Apache-2.0

