<p align="center">
  <img src="client/public/logo.png" alt="Munim logo" width="80" height="80">
</p>

<h1 align="center">Munim</h1>

<p align="center">
  <strong>Voice-first billing, order book and credit ledger for Indian wholesale traders.</strong>
</p>

<p align="center">
  <a href="https://munim.example.com">Website</a> ·
  <a href="#features">Features</a> ·
  <a href="#architecture">Architecture</a> ·
  <a href="#getting-started">Getting started</a> ·
  <a href="#configuration">Configuration</a> ·
  <a href="#testing">Testing</a> ·
  <a href="#deployment">Deployment</a>
</p>

Munim lets a wholesale trader speak an order in Hindi, English or Hinglish and get a finished bill. It
matches the products, fills in quantities and rates, takes the stock down and updates the customer's
balance. Around billing it runs the rest of the trade: orders, returns, godowns, purchases, supplier
and customer dues, expenses and reports. Bills are plain bills, not GST tax invoices.

> [!NOTE]
> Munim is in production at [munim.example.com](https://munim.example.com). This repository is private and not
> open to outside contributions.

![Munim billing screen: product cards with stock levels, and the active bill](client/public/landing/app-billing.webp)

## Contents

- [Features](#features)
- [Architecture](#architecture)
- [Tech stack](#tech-stack)
- [Repository layout](#repository-layout)
- [Getting started](#getting-started)
- [Configuration](#configuration)
- [Rules the code keeps](#rules-the-code-keeps)
- [Testing](#testing)
- [Deployment](#deployment)
- [Apps](#apps)
- [License](#license)

## Features

### Billing

- **Voice billing:** speak the order. The bill builds itself over a streaming WebSocket (`/ws/voice`).
- **Quantities and units:** decimal quantities (up to 3 decimals, e.g. 2.5 kg), each product in its own unit.
- **Extra charges:** labour, freight and similar charges on a bill. They're never refunded when goods come back.
- **Round-off:** the bill total rounds to the nearest rupee. Lines stay exact to the paisa.
- **Payment:** paid, due, or partial. A partial payment is split between cash and UPI.
- **Sharing:** A4 PDF bills with a UPI QR code, and a public bill link. Bills are also sent on WhatsApp from the firm's own number (WhatsApp Cloud API, embedded sign-up).
- **Returns:** a return credits the goods only. A deleted bill keeps its reason and its full history.

### Orders and delivery

- **Order book:** take orders, and track and fill pending ones.
- **Online catalogue:** each firm can have one, where its customers browse and send orders.
- **Loading & Delivery:** bills to load, on the way, and delivered. Goods load from one or several godowns.

### Customers and suppliers

- **Customers:**
  - dues and payments, lump-sum or bill by bill, with the payment date;
  - per-customer prices;
  - opening dues read from photos or files;
  - "Remind me" for due bills, with push notifications to the Android app.
- **Suppliers:** dues, payments and the bills received from each one.

### Stock and purchases

- **Stock:** products, categories, companies and units. Stock is held per godown (warehouse), with transfers, quick adjust and low-stock alerts.
- **Update Inventory from a supplier's bill:** a photo, PDF, Excel or CSV is read into a review table, then saved as a purchase.
  - The supplier is found by GSTIN, then mobile, then name.
  - Each line goes to its own godown.
  - The bill's other charges (carting, tax, round-off) count in the supplier's due, so the due equals the bill's grand total.
- **MRP:** every product brought in by an import or Update Inventory must have an MRP. It's read from the file (an MRP column, or a price in the name such as "5/-"), typed by the user, or already on the product. It's never guessed from the rate.

### Imports

- **Universal import:** any file (CSV, Excel, PDF, up to 10 photos, Tally XML) for products, customers, suppliers or dues.
  - Tally XML has an exact reader. Every other file is read by the AI, 40 rows per call.
  - The review table lets the user fix rows before importing.
  - A file imported before is flagged.
  - Big files (5,000 rows) are read and imported as background jobs, so no request outlasts the CDN's timeout.

### Reports, staff and admin

- **Reports:** dashboard, day book, sales, dues, slow (idle) stock, and expenses.
- **Many firms, one login:**
  - each firm has its own web address (`<firm>.munim.example.com`), with sign-in at `app.munim.example.com`;
  - staff roles: Owner, Manager, Cashier, Inventory Manager, Accountant;
  - an activity log of who did what.
- **Admin console** (`admin.munim.example.com`):
  - onboarding and firm requests;
  - plans, subscriptions and revenue;
  - Cashfree payments and AutoPay;
  - app releases;
  - two-step sign-in.

## Architecture

```text
 Browser / Munim app (Mac, Windows, Android: a window on the website)
        │  https://munim.example.com, https://app.munim.example.com, https://<firm>.munim.example.com
        ▼
 Amazon Route 53 (DNS) ──► Amazon CloudFront (munim.example.com + *.munim.example.com, ACM certificate)
        │  every request, Host passed through; /api and /ws never cached
        ▼
 Caddy on one EC2 instance (ap-south-1), port 8081, reachable from CloudFront only
        │  serves the built web app (landing page, SPA, security headers, robots rules)
        │  passes /api/* and /ws/* to the server, with the visitor's IP in X-Real-IP
        ▼
 Spring Boot server (Docker image from ECR) on 127.0.0.1:8080
        ├── PostgreSQL on Supabase (schema.sql + data.sql run at startup)
        ├── Supabase Storage (logos, bill photos, app builds)
        ├── AI provider: Sarvam or OpenAI (one switch, AI_PROVIDER)
        ├── WhatsApp Cloud API (bills from each firm's own number)
        ├── Cashfree (subscriptions, AutoPay, webhook)
        └── Firebase Cloud Messaging (push to the Android app)
```

- **Firm by host:** the server works out the firm from the request's host (`FirmHostResolver`). Every query is scoped to that firm (`shop_id`).
- **Sign-in:** one cookie on `.munim.example.com` covers every firm's address.
- **Long work as jobs:** imports and big AI reads return 202 with a job id, and the page polls it (`ImportJobs`, `ImportReads`).

## Tech stack

| Layer | Technology |
|---|---|
| Web app | React 19, TypeScript 5.9, Vite 7, Tailwind CSS 4, React Router 7 |
| Server | Java 17, Spring Boot 4.1 (Web MVC, Security, Data JPA, WebSocket), Jackson 3 |
| Database | PostgreSQL with `pg_trgm`; Supabase in production, with Supabase Storage for files |
| AI | Sarvam AI or OpenAI, one provider for every job: speech to text, understanding orders, reading photos, PDFs and spreadsheets |
| Integrations | Cashfree (payments and AutoPay), WhatsApp Cloud API, Firebase Cloud Messaging |
| Documents | Apache PDFBox, ZXing (QR codes), Apache POI (Excel) |
| Apps | Tauri 2 (Mac, Windows, Android) |
| Edge | Amazon Route 53, CloudFront, Caddy |
| Testing | JUnit with Spring Boot Test, Playwright |

## Repository layout

```text
client/                      React web app (Vite)
  src/pages/                 one file per screen (Billing, Bills, Customers, Inventory, Delivery, Reports, admin/…)
  src/components/            shared UI: dialogs, review tables, panels
  src/services/              API clients, one per area (billApi, importApi, inventoryApi …); api.ts adds the firm header
  src/lib/, src/hooks/       quantities, money, voice, camera, import jobs
server/                      Spring Boot API and voice WebSocket
  src/main/java/com/server/
    controller/              REST endpoints under /api/v1
    service/                 business logic (BillService, PurchaseService, UniversalImportService …)
    importing/               the universal import: file readers, row interpreters, AI (vision) reads
    ai/                      the AI provider layer (Sarvam and OpenAI, chosen by AI_PROVIDER)
    whatsapp/, cashfree/     integrations
    security/                sign-in, firm resolution by host, rate limits, client IP
    model/, repository/, dto/
  src/main/resources/
    schema.sql               creates missing tables and columns at startup (idempotent)
    data.sql                 one-time data migrations and seed rows
    prompts/                 the AI prompts and their JSON answer schemas
  src/test/                  JUnit tests (about 1,370)
tests/e2e/                   Playwright browser checks; see tests/e2e/README.md
native/                      Tauri source of the Mac, Windows and Android apps; see native/README.md
```

## Getting started

### Prerequisites

- JDK 17 (the Maven wrapper is included)
- Node.js 20.19+ or 22.12+
- PostgreSQL 15+ with the `pg_trgm` extension available
- Optional: a [Sarvam AI](https://www.sarvam.ai/) or OpenAI key, for voice billing and for reading photos, PDFs and spreadsheets

### 1. Create a database

```bash
createdb munim
```

The server creates the tables, the seed plans and the admin account on first start.

### 2. Start the server

```bash
cd server
export SUPABASE_DB_URL='jdbc:postgresql://localhost:5432/munim'  # any PostgreSQL, despite the name
export SUPABASE_DB_USER='postgres'
export SUPABASE_DB_PASSWORD='<password>'
export APP_JWT_SECRET="$(openssl rand -base64 64 | tr -d '\n')"
export SUPER_ADMIN_EMAIL='you@example.com'
export SUPER_ADMIN_PASSWORD='<password>'
export APP_COOKIE_SECURE=false                                    # plain http on localhost
./mvnw spring-boot:run                                            # http://localhost:8080
```

### 3. Start the web app

```bash
cd client
npm install
npm run dev                                                       # http://localhost:5173
```

Vite proxies `/api` and `/ws` to the server on port 8080. Sign in with the admin email and password
to open the admin console, then create a firm under **Merchants**.

To try firm web addresses locally, also set `APP_BASE_DOMAIN=lvh.me` and `APP_COOKIE_DOMAIN=lvh.me`
on the server and open `http://app.lvh.me:5173`.

## Configuration

The server reads all settings from environment variables. The full list, with defaults, is in
[`application.properties`](server/src/main/resources/application.properties).

| Variable | Required | Purpose |
|---|---|---|
| `SUPABASE_DB_URL`, `SUPABASE_DB_USER`, `SUPABASE_DB_PASSWORD` | Yes | Database connection. Always set these locally: the default URL is the hosted database. |
| `APP_JWT_SECRET` | Yes | Signs sign-in tokens. The server won't start without it. |
| `SUPER_ADMIN_EMAIL`, `SUPER_ADMIN_PASSWORD` | Yes | The admin account, created on first start only. |
| `APP_COOKIE_SECURE` | Locally | Set to `false` for plain http. |
| `APP_BASE_DOMAIN`, `APP_COOKIE_DOMAIN` | No | Turn on firm web addresses (`<firm>.<domain>`). |
| `AI_PROVIDER` | No | `sarvam` (default) or `openai`. Decides the provider for every AI job. |
| `SARVAM_API_KEY`, `OPENAI_API_KEY` | No | The chosen provider's key. Without it, AI features are off with a clear message; there is no fallback to the other provider. |
| `SARVAM_*_MODEL`, `OPENAI_*_MODEL` | No | Each job's model (speech, chat, vision, import). Defaults are the cheapest that pass the accuracy checks. |
| `APP_CLIENT_IP_HEADER` | No | The header holding the visitor's IP for rate limits (`X-Real-IP` behind Caddy). |
| `CASHFREE_APP_ID`, `CASHFREE_SECRET_KEY`, `CASHFREE_ENV` | No | Online payments. `CASHFREE_ENV` defaults to `sandbox`. |
| `WHATSAPP_*` | No | Sending bills from a firm's own WhatsApp number. |
| `FIREBASE_*` | No | Push notifications to the Android app. |
| `SUPABASE_URL`, `SUPABASE_SERVICE_ROLE_KEY` | No | File storage. |
| `API_DOCS_ENABLED` | No | Serves Swagger UI at `/swagger-ui.html`. Off by default. |

The web app's build settings (`VITE_API_URL`, `SITE_ORIGIN`, `ASSET_ORIGIN`) are described in
[`client/README.md`](client/README.md) and [`client/.env.example`](client/.env.example).

## Rules the code keeps

Read these before changing the code. Tests check each one.

- **One AI provider for everything.** All AI work goes through `server/.../ai/` and works with both Sarvam and OpenAI. It's tested with each. Never hard-code a provider or model name.
- **Money and quantities:**
  - money is rupees and paise: 2 decimals, half up;
  - quantities go up to 3 decimals (`Quantities`);
  - a line's amount is quantity × price to the paisa, and only the bill total rounds to the rupee.
- **Munim's own error words:** the server answers errors with short messages written by Munim (`GlobalExceptionHandler`, `MunimErrorAttributes`). It never sends a framework reason phrase, a validation default, or a provider's or library's message; those go to the log only.
- **Schema changes:** add tables and columns in `schema.sql`, where every statement must be safe to run twice. One-time data changes go in `data.sql`. Entities and `schema.sql` must match (`StartupSchemaTest`).
- **Firm isolation:** every read and write is scoped to the signed-in firm. Permissions come from the role (`RolePermissions`). Prices can be changed by the Owner and Managers only.
- **MRP:** never guessed. It comes from the file or bill, or the user types it (see Features).

## Testing

```bash
# Server: JUnit against a local database named munim_test
createdb -h localhost -U postgres munim_test   # once
cd server && ./mvnw test

# Web app: type check, production build and lint
cd client && npm run build && npm run lint
```

The server tests read the database password from `MUNIM_TEST_DB_PASSWORD` (default `admin`). Tests
that call a real AI provider are named `*LiveCheck`. They run only when their environment flag is
set (for example `BIG_IMPORT_LIVE=1`) and the provider's key is present.

Browser checks run Playwright against their own server (port 8093, database `munim_e2e`) and web
app (port 5193); see [`tests/e2e/README.md`](tests/e2e/README.md). No test ever points at the hosted
database.

## Deployment

Production runs at [munim.example.com](https://munim.example.com) on AWS (ap-south-1), as shown under
[Architecture](#architecture).

- [`server/Dockerfile`](server/Dockerfile) builds the server image (linux/arm64).
- The web app is a static Vite build (`npm run build`) that Caddy serves behind CloudFront.
- PostgreSQL and file storage are on Supabase. A nightly `pg_dump` goes to S3 and is kept for 7 days.
- Deploys are manual and run from a committed revision. The deploy scripts and infrastructure
  templates are kept outside this repository, and there's no CI pipeline.
- A website change never needs a new app build; only a change in `native/` does.

## Apps

The Mac, Windows and Android apps are windows on the live website, built with Tauri 2. They're handed
out from munim.example.com only, never from an app store, and update themselves. iPhone users add the
website to the home screen instead. See [`native/README.md`](native/README.md).

## License

Proprietary. © 2026 Munim. All rights reserved.
