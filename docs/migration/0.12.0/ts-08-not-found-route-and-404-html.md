---
title: "0.12.0 migration step: `exeris-codegen-ts`: a `**` route to a not-found page, and `404.html` under `render: 'ssg'`"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### `exeris-codegen-ts`: a `**` route to a not-found page, and `404.html` under `render: 'ssg'`

An address the app has no page for now resolves to a not-found page, and a static build writes `404.html`.

The not-found page is the `PAGE` view whose `route` is `404`. Two such views fail generation:

```text
Views About, Missing all declare the route "404". The not-found page is the one PAGE view whose route is "404": give all but one another route.
```

With `scaffold: true`, `notFoundRoutes` in the owned `src/app/app.routes.generated.ts` holds the route. With a view routed at `404` (here a view `NotFound`, from `node scripts/gen-sample-app.mjs <dir> --ssg`), it routes `**` to the view's component inside `AppShellComponent`; the view is also routed at `404` with the other pages:

```ts
export const notFoundRoutes: Routes = [
  {
    path: '',
    component: AppShellComponent,
    children: [
      {
        path: '**',
        loadComponent: () => import('./pages/not-found.component').then((m) => m.NotFoundPageComponent),
        title: 'Not found',
        data: { view: 'NotFound' },
      },
    ],
  },
];
```

With no such view, the generator writes the owned `src/app/shell/not-found.component.ts` (`NotFoundComponent`, a heading and a link to `/`) and `notFoundRoutes` routes it at `404` and as `**`:

```ts
export const notFoundRoutes: Routes = [
  {
    path: '',
    component: AppShellComponent,
    children: [
      {
        path: '404',
        loadComponent: () => import('./shell/not-found.component').then((m) => m.NotFoundComponent),
        title: 'Page not found',
      },
      {
        path: '**',
        loadComponent: () => import('./shell/not-found.component').then((m) => m.NotFoundComponent),
        title: 'Page not found',
      },
    ],
  },
];
```

The not-found view is left out of the sidebar and is never the target of the `''` redirect. A view named `NotFound` exports its route const as `notFoundPageRoutes`, because `notFoundRoutes` is the name of the aggregate in the module that imports it; the same holds for a view named `Generated` or `View`, whose consts would be `generatedPageRoutes` and `viewPageRoutes`.

Under `render: 'ssg'` the generated server routes prerender `404`, whether a view or the default page serves it, and the generator writes the owned `exeris-postbuild.mjs` at the project root. It reads `outputPath` from `angular.json` and copies `<browser>/404/index.html` to `<browser>/404.html`; it imports nothing outside `node:`. The scaffold's `package.json` runs it after the build:

```json
"build": "ng build && node exeris-postbuild.mjs",
```

`sitemap.xml` lists every prerendered `PAGE` view, so a view routed at `404` is listed. The default page is not a view and is not listed.

An app generated earlier keeps its seeds, and what each needs depends on how far it has taken ts-07:

- An app whose `app.routes.ts` spreads `...notFoundRoutes` (the seed ts-07 writes) needs nothing: `notFoundRoutes` was an empty array and now holds the routes, the default page is written, `404` is added to `app.routes.server.generated.ts`, and `app.routes.server.ts` is unchanged.
- An app whose `app.routes.ts` still lists its routes itself (before ts-07) gets no `**` route until it takes ts-07; the generator keeps the file and prints the warning that step describes.
- Under `render: 'ssg'`, a kept `package.json` still reads `"build": "ng build"` and writes no `404.html`: the build step does not run `exeris-postbuild.mjs`, which the run now writes. Change the script by hand:

  ```json
  "build": "ng build",
  ```

  becomes

  ```json
  "build": "ng build && node exeris-postbuild.mjs",
  ```

  With `package.json` left as it is, the host's own rule for an unknown address applies, as before. The run prints a warning that names this step when it keeps a `package.json` whose build script does not run `exeris-postbuild.mjs`.
- Under `render: 'csr'`, `exeris-postbuild.mjs` is not generated and an existing one is pruned. A kept `package.json` whose build script still runs it fails `npm run build`: remove `&& node exeris-postbuild.mjs` from the script. The run prints a warning that names the step.

With `scaffold: false`, `view.routes.ts` also exports `notFoundRoutes`: `[]` with no view routed at `404`, and otherwise the `**` route to the view's component, with no shell around it in this release:

```ts
export const notFoundRoutes: Routes = [
  {
    path: '**',
    loadComponent: () => import('./pages/not-found.component').then((m) => m.NotFoundPageComponent),
    title: 'Not found',
    data: { view: 'NotFound' },
  },
];
```

Spread it after the app's own routes, as the last entry of the routes file: `...viewRoutes, ...ownRoutes, ...notFoundRoutes`. With the scaffold off the generator writes no default page, no `exeris-postbuild.mjs` and no `404.html`; the app's build produces `404.html` from the prerendered `404` page, which `view.routes.server.ts` lists when the view reads no entity data.

A view routed at `404` that reads entity data is not prerendered. Under `render: 'ssg'` the run prints a warning that names the view, and emits the same files; `exeris-postbuild.mjs` then stops the build with `exeris-postbuild: <browser>/404/index.html does not exist, so 404.html cannot be written.`
