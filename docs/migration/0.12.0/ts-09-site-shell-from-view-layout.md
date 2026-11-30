---
title: "0.12.0 migration step: `exeris-codegen-ts`: `@View.layout` is a shell, only a `PAGE` view is a page, and the document has one `<main>`"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### `exeris-codegen-ts`: `@View.layout` is a shell, only a `PAGE` view is a page, and the document has one `<main>`

Three things change in the output for `@View`.

**1. A layout holds the header, the navigation and the footer of the pages that declare it.** Every distinct `@View.layout` value is a layout. `layouts/<kebab>.layout.ts` is written for it and rewritten on every run. A `SECTION` view with that layout has one region whose slot is `header`, `nav`, `aside` or `footer`, and the layout renders the view in that slot, around the `<main>` that holds the router outlet. For `layout = "Site"` and sections in the `header`, `nav` and `footer` slots, `node scripts/gen-sample-app.mjs <dir> --ssg` writes `src/app/layouts/site.layout.ts`:

```ts
@Component({
  selector: 'app-site-layout',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [RouterOutlet, FooterPageComponent, SiteHeaderPageComponent, SiteNavPageComponent],
  template: `
    <div class="exeris-layout">
      <header><app-site-header-page /></header>
      <div class="exeris-layout-nav"><app-site-nav-page /></div>
      <main><router-outlet /></main>
      <footer><app-footer-page /></footer>
    </div>
  `,
})
export class SiteLayout {}
```

In `app.routes.generated.ts` the layout is an empty-path parent of the `PAGE` views that declare it, placed before the `AppShellComponent` parent; a page without a layout stays a child of `AppShellComponent`, and so does the sidebar's list of them:

```ts
export const generatedRoutes: Routes = [
  {
    path: '',
    component: SiteLayout,
    children: [
      ...aboutRoutes,
      ...homeRoutes,
    ],
  },
  {
    path: '',
    component: AppShellComponent,
    children: [
      ...notFoundPageRoutes,
      ...postRoutes,
    ],
  },
];
```

A `PAGE` view that declares a layout is therefore no longer wrapped in `AppShellComponent` and no longer has a sidebar link; its navigation is the `NAV` block of the layout's `nav` section. A `SECTION` with another slot, with more than one region, or with a slot another `SECTION` of the same layout fills fails generation with an error naming the views. A `SECTION` with no layout is emitted as a component and placed nowhere.

**2. Only a `PAGE` view is a page.** A `SECTION`, `COMPONENT` or `FRAGMENT` view keeps `pages/<kebab>.component.ts` and loses `pages/<kebab>.route.ts`, its route, its prerendered path and its sitemap entry; the next run deletes the route file. The same sample prerendered five routes in 0.11 (`''`, `home`, `about-us`, `footer`, `404`) and prerenders four now, and `footer/index.html` is not written. A `SECTION` view's page component no longer starts with its title as an `<h1>`.

Remove, by hand:

- from `app.routes.ts`, the import and the spread of a `SECTION`, `COMPONENT` or `FRAGMENT` view's route const. An import of a file the run deleted stops the build; the spread of `generatedRoutes` (ts-07) carries every route now;
- from `app.routes.server.ts`, a `getPrerenderParams` or path entry you added for such a view;
- every link to the path such a view used to have: it is no longer a page.

**3. The page root is a `<div>`, and the document has one `<main>`.** A page component's root was `<main class="exeris-page" data-view="About">` and is `<div class="exeris-page" data-view="About">`. The only `<main>` is in the component that holds the router outlet the page renders in: the layout, `AppShellComponent` for a page without a layout, or `ViewMainComponent` with `scaffold: false`. A style or a test that selects `main.exeris-page` selects `.exeris-page` now. An `app.component.ts` or a layout of your own that wraps its outlet in `<main>` shows two `<main>` elements; remove yours.

With `scaffold: true` that is all: the owned files change on the next run, and the seeds `app.routes.ts`, `app.routes.server.ts` and `app.component.ts` need only the edits above (ts-07 holds the rest, and the run prints its warning when the kept `app.routes.ts` does not import `app.routes.generated`).

With `scaffold: false`, `view.routes.ts` has a new shape and `view-main.component.ts` is written beside it, plus `layouts/<kebab>.layout.ts` for each layout. `viewRoutes` is one empty-path parent per layout, then one whose component is `ViewMainComponent` and whose children are the pages without a layout; `notFoundRoutes` routes `**` inside the layout the not-found view declares, or inside `ViewMainComponent`. The consuming app keeps spreading `...viewRoutes` and, last, `...notFoundRoutes`; if its own shell wraps the router outlet in `<main>`, that `<main>` goes. `view-main.component.ts` is not written when every page declares a layout.

This does not apply to an app with no `SECTION` view and no `@View.layout`, except for the page root of point 3 and, with `scaffold: false`, the `ViewMainComponent` parent.
