# Munim web app

The React web app for [Munim](../README.md): the landing page, the firm app (billing, bills,
customers, stock, delivery, reports, settings), the admin console and the public pages (a bill's
link, a firm's online catalogue, the policy pages). The same build serves every address:
`munim.example.com`, `app.munim.example.com`, `admin.munim.example.com` and each firm's `<firm>.munim.example.com`. The
server tells the app which kind of address it's on (`GET /api/v1/public/host`).

## Stack

React 19, TypeScript 5.9, Vite 7, Tailwind CSS 4, React Router 7 and axios. The landing and policy
pages are prerendered at build time (`src/prerender.tsx`, `vite.config.ts`), so their text reads
without JavaScript.

## Scripts

| Command | What it does |
|---|---|
| `npm run dev` | Dev server on http://localhost:5173. It proxies `/api` and `/ws` to the server on :8080. |
| `npm run build` | Type check (`tsc -b`), then the production build into `dist/`. |
| `npm run lint` | ESLint. |
| `npm run preview` | Serves `dist/` locally. |

`npx tsc -b --noEmit` is the quick check after a change.

## Layout

```text
src/
  App.tsx, lazyPages.ts   routes; pages load lazily
  pages/                  one file per screen: BillingPage, BillsPage, CustomersPage, InventoryPage,
                          DeliveryPage, ProductsPage, SuppliersPage, ReportsPage (reports/), SettingsPage,
                          StaffPage, SubscriptionPage, CataloguePage, BillLinkPage, LandingPage,
                          admin/ (the admin console), legal/ (policy pages)
  components/             shared UI: BulkImportExportCSV + ImportColumnsReview (the universal import),
                          UpdateInventoryFromBillModal (a supplier's bill to a purchase),
                          ReturnItemsDialog, BillPanel, DeliveryPanel, SupplierBillsPanel, SelectMenu …
  services/               API clients, one per area (billApi, importApi, inventoryApi, customerApi …)
    api.ts                the axios instance: base URL, timeouts, the firm header (X-Shop-Id), and
                          events for a lost session, a firm on hold or an app update
  lib/                    quantity and money maths (quantity.ts), import jobs (importJob.ts), camera,
                          photos, Facebook sign-up for WhatsApp
  hooks/                  useVoice (the voice WebSocket), useLatestRequest …
  context/                auth and toasts
  types/                  shared types
```

## Conventions

- **API calls go through `services/`.** Never call axios directly from a page. Calls for a firm send
  its id with `forFirm(shopId)`.
- **Errors are shown in Munim's words.** Use `errorMessage(err, fallback)` or `shownError(err, fallback)`
  from `components/OrderShared.tsx`. The server already sends short Munim-written messages; never
  show a browser or network error's own text.
- **Money and quantities:** use `lib/quantity.ts` (`lineAmount`, `roundQty`, `formatQty`). They match the
  server's rounding to the paisa, and quantities go up to 3 decimals.
- **Long work is a job.** An import's read and start answer 202 with an id, and the page polls it
  (`services/importApi.ts`, `lib/importJob.ts`). No single request should run past CloudFront's
  60 seconds.
- **Phones:** camera inputs (Take photo) render only on touch screens and in the apps
  (`lib/camera.ts`, `canTakePhoto`).

## Build settings

Set these when building for production (see [`.env.example`](.env.example)):

| Variable | Purpose |
|---|---|
| `VITE_API_URL` | Leave empty: the site and the API share each address (CloudFront and Caddy pass `/api` and `/ws` on). Set it only for an API on its own domain. With firm addresses on, it must stay empty. |
| `SITE_ORIGIN` | The site's address (`https://munim.example.com`), for link previews and search pages. The deploy sets it. |
| `ASSET_ORIGIN` | Optional: load `/assets/*` from one address on every firm's address. |
| `DEV_PORT`, `DEV_API`, `DEV_CACHE_DIR` | Dev server only: a second copy next to the normal one (the browser checks use port 5193 and API 8093). |
