import { defineConfig, runnerImport, type Plugin, type Rollup } from 'vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'
import path from 'path'
import { escapeHtml, OPERATOR } from './src/pages/legal/legalDoc'

// Opt-in, for a second copy next to the normal one (tests/e2e/run/start-vite.sh):
// DEV_PORT=5193 DEV_API=http://127.0.0.1:8093 DEV_CACHE_DIR=<folder>. Unset = 5173 and :8080.
const api = process.env.DEV_API || 'http://localhost:8080'

// Opt-in, at build time: ASSET_ORIGIN=https://app.<domain> loads the built files (/assets/…) from
// that one address on every firm's address too, so a browser downloads them once, not once per
// firm. The CDN must then send Access-Control-Allow-Origin on /assets/* (README, Deployment).
const assetOrigin = process.env.ASSET_ORIGIN?.replace(/\/+$/, '')

// At build time: SITE_ORIGIN=https://<domain>. Link previews (WhatsApp, Facebook) need the share
// picture's full address; without it (or ASSET_ORIGIN, which Vite puts in front) it stays "/og.png".
const siteOrigin = process.env.SITE_ORIGIN?.replace(/\/+$/, '')

/** The share picture (og:image) at the site's full address. */
function fullShareImage(): Plugin {
  return {
    name: 'munim:full-share-image',
    apply: 'build',
    transformIndexHtml: {
      order: 'post',
      handler: (html) => (siteOrigin
        ? html.replace(/(<meta property="og:image" content=")\/(?!\/)/, `$1${siteOrigin}/`)
        : html),
    },
  }
}


/** A page's own address for search engines (and link previews), with SITE_ORIGIN; else none. */
function canonicalTags(pagePath: string): string[] {
  if (!siteOrigin) return []
  const url = escapeHtml(siteOrigin + pagePath)
  return [`<link rel="canonical" href="${url}" />`, `<meta property="og:url" content="${url}" />`]
}

/** Tags for the end of a page's head, one a line. */
const headTags = (tags: string[]) => tags.map((tag) => `${tag}\n  `).join('')

/**
 * What search engines read about Munim, as schema.org data: the site's name (shown in results),
 * who runs it and how to reach them, and the product with its price. Only what's true: a web app
 * that runs in the browser on computers and phones.
 */
function structuredData(origin: string): string {
  const home = `${origin}/`
  const organization = `${origin}/#organization`
  const data = {
    '@context': 'https://schema.org',
    '@graph': [
      { '@type': 'WebSite', '@id': `${origin}/#website`, name: 'Munim', url: home, publisher: { '@id': organization } },
      {
        '@type': 'Organization',
        '@id': organization,
        name: 'Munim',
        url: home,
        logo: `${origin}/logo.png`,
        email: OPERATOR.email,
        // OPERATOR.address, in parts.
        address: { '@type': 'PostalAddress', addressLocality: 'Bengaluru', addressRegion: 'Karnataka', addressCountry: 'IN' },
        contactPoint: {
          '@type': 'ContactPoint',
          contactType: 'customer support',
          telephone: OPERATOR.phoneHref.replace(/^tel:/, ''),
          email: OPERATOR.email,
          areaServed: 'IN',
        },
      },
      {
        '@type': 'SoftwareApplication',
        name: 'Munim',
        url: home,
        description: 'Voice billing, order book and credit ledger for wholesale traders.',
        applicationCategory: 'BusinessApplication',
        operatingSystem: 'Web, Android, iOS',
        publisher: { '@id': organization },
      },
    ],
  }
  // `<` written as \u003c, so nothing in the data can end the script element early.
  return `<script type="application/ld+json">${JSON.stringify(data).replace(/</g, '\\u003c')}</script>`
}

/**
 * landing.html's own inline script, and its style: for someone signed in on this address lately
 * (src/lib/signedInHint.ts: the same key, class, day and fragment), the drawn page stays hidden
 * from the first paint, as the app then takes them on into the app (App.tsx, FrontDoor) instead of
 * showing the landing page; arriving from a logout (`/#signed-out`), the mark goes instead. Search
 * engines, link previews and first visits have no such mark and get the drawn page as before. The same text every release, so its hash in the pages' policy
 * (munim-csp-hashes, which reads every page file) doesn't change; were it ever refused, the drawn
 * page just shows until the app moves on.
 */
const signedInFirst = [
  '<style>html.munim-signed-in #prerendered{display:none}</style>',
  "<script>try{var k='munim:signed-in',u=Number(localStorage.getItem(k)),n=Date.now();"
    + "if(location.hash==='#signed-out')localStorage.removeItem(k);"
    + "else if(u>n&&u-n<=864e5)document.documentElement.classList.add('munim-signed-in')}catch(e){}</script>",
]

/**
 * The landing page also as a page file of its own, dist/landing.html, which the edge serves for
 * the base address's `/` only (Caddy, scripts/aws/host-setup.sh). The page drawn at build time
 * (src/prerender.tsx) is in it, outside the app's #root, so search engines, link previews and
 * anyone without JavaScript get its words; with SITE_ORIGIN, also its address, Twitter's card tags
 * and the structured data. The app still starts on it, in #root (hidden), and the live page takes
 * the drawn one's place before the browser paints again (LandingPage), so nothing flashes. Without
 * index.html's inline script (it only starts GET /auth/session and other pages' files early; the
 * app asks itself), but with one of its own (signedInFirst). If the page can't be drawn, the
 * build goes on without the file (a warning) and `/` gets index.html as before.
 */
function landingPageFile(): Plugin {
  let base = '/'
  return {
    name: 'munim:landing-page-file',
    apply: 'build',
    enforce: 'post',
    configResolved(config) {
      base = config.base
    },
    async generateBundle(_, bundle) {
      const index = bundle['index.html']
      if (index?.type !== 'asset') {
        this.warn('No index.html to build landing.html from')
        return
      }
      let drawn: string
      try {
        const { module } = await runnerImport<{ renderLanding: () => string }>(src('prerender.tsx'), {
          root: __dirname,
          mode: 'production',
          logLevel: 'error',
          resolve: { alias: { '@': src('') } },
          esbuild: { jsx: 'automatic' },
        })
        drawn = module.renderLanding()
      } catch (err) {
        this.warn(`The landing page couldn't be drawn, so there's no landing.html: ${err instanceof Error ? err.stack : err}`)
        return
      }
      // The landing page's own files, which the app would otherwise only ask for once it's running.
      const chunks = new Map(Object.values(bundle).flatMap((c) => (c.type === 'chunk' ? [[c.fileName, c] as const] : [])))
      const files = new Set<string>()
      const reach = (file: string) => {
        if (files.has(file)) return
        files.add(file)
        chunks.get(file)?.imports.forEach(reach)
      }
      const page = [...chunks.values()].find((c) => c.facadeModuleId === src('pages/LandingPage.tsx'))
      if (page) reach(page.fileName)
      const html = String(index.source)
        .replace(/<script\b(?![^>]*\bsrc=)[^>]*>[\s\S]*?<\/script>\s*/g, '')
        .replace(/<noscript>[\s\S]*?<\/noscript>\s*/g, '')
      const preload = [...files].filter((f) => !html.includes(`"${base}${f}"`))
        .map((f) => `<link rel="modulepreload" crossorigin href="${base}${f}">`)
      const og = (name: string) => html.match(new RegExp(`<meta property="og:${name}" content="([^"]*)"`))?.[1] ?? ''
      const search = siteOrigin
        ? [
          `<meta name="twitter:title" content="${og('title')}" />`,
          `<meta name="twitter:description" content="${og('description')}" />`,
          `<meta name="twitter:image" content="${og('image')}" />`,
          structuredData(siteOrigin),
        ]
        : []
      const landing = html
        // Before the stylesheet and the app's files, so it runs before anything paints.
        .replace('<title>', () => headTags(signedInFirst) + '<title>')
        .replace('</head>', () => headTags([...canonicalTags('/'), ...search, ...preload]) + '</head>')
        .replace('<div id="root"></div>', () => `<div id="prerendered">${drawn}</div>\n    <div id="root" hidden></div>`)
      this.emitFile({ type: 'asset', fileName: 'landing.html', source: landing })
    },
  }
}

/**
 * For search engines, with SITE_ORIGIN: robots.txt (crawl everything but the API and the sign-in's
 * one-time pages; where the sitemap is) and sitemap.xml (the landing page and the policy pages,
 * dated with this build). Caddy serves them on the base address only; every other name (app.,
 * admin., each firm's) answers a robots.txt that keeps crawlers out (scripts/aws/host-setup.sh).
 */
function searchFiles(): Plugin {
  return {
    name: 'munim:search-files',
    apply: 'build',
    generateBundle() {
      if (!siteOrigin) return
      const built = new Date().toISOString().slice(0, 10)
      const urls = ['/']
        .map((p) => `  <url><loc>${escapeHtml(siteOrigin + p)}</loc><lastmod>${built}</lastmod></url>\n`).join('')
      this.emitFile({
        type: 'asset',
        fileName: 'sitemap.xml',
        source: `<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n${urls}</urlset>\n`,
      })
      this.emitFile({
        type: 'asset',
        fileName: 'robots.txt',
        source: [
          '# Munim: the landing page and the policy pages. The app itself needs a sign-in; its pages',
          '# here (/login …) answer with X-Robots-Tag: noindex.',
          'User-agent: *',
          'Disallow: /api/',
          'Disallow: /admin',
          'Disallow: /auth/',
          'Disallow: /set-password',
          'Allow: /',
          '',
          `Sitemap: ${siteOrigin}/sitemap.xml`,
          '',
        ].join('\n'),
      })
    },
  }
}

type ModuleInfo = { importedIds: readonly string[]; dynamicImporters: readonly string[] } | null

/** Every module `roots` import, directly or not (not counting imports made on demand). */
function staticallyReached(roots: string[], getModuleInfo: (id: string) => ModuleInfo): Set<string> {
  const seen = new Set<string>()
  const walk = (id: string) => {
    if (seen.has(id)) return
    seen.add(id)
    getModuleInfo(id)?.importedIds.forEach(walk)
  }
  roots.forEach(walk)
  return seen
}

const src = (file: string) => path.resolve(__dirname, 'src', file)
/** Pages for people who aren't signed in (visitors, customers): they keep their code small. */
const PUBLIC_PAGES = ['LandingPage', 'CataloguePage', 'BillLinkPage', 'LoginPage', 'SetPasswordPage'].map((p) => src(`pages/${p}.tsx`))

/**
 * Which of the three files each module of the app's own code (outside the pages) goes in:
 * 'app', the shell every load runs; 'public', what the public pages use too (small); 'shared',
 * what two or more signed-in pages share (dialogs, pickers, API modules: about 35 KB compressed).
 * A module only one page uses stays in that page's file.
 */
function groupModules(getModuleInfo: (id: string) => ModuleInfo, getModuleIds: () => IterableIterator<string>): Map<string, string> {
  const groups = new Map<string, string>()
  const usedBy = new Map<string, number>()
  for (const id of getModuleIds()) {
    if (!id.startsWith(src('')) || !getModuleInfo(id)?.dynamicImporters.length) continue
    for (const m of staticallyReached([id], getModuleInfo)) usedBy.set(m, (usedBy.get(m) ?? 0) + 1)
  }
  for (const [m, pages] of usedBy) if (pages > 1) groups.set(m, 'shared')
  for (const m of staticallyReached(PUBLIC_PAGES, getModuleInfo)) groups.set(m, 'public')
  for (const m of staticallyReached([src('main.tsx')], getModuleInfo)) groups.set(m, 'app')
  return groups
}
let groups: Map<string, string> | null = null

/**
 * The page file each address section opens (`/billing` → pages/BillingPage.tsx). Keep in step with
 * PAGE_BY_SECTION in src/lazyPages.ts; a section missing here only loses the early download below.
 */
const PAGE_BY_SECTION: Record<string, string> = {
  login: 'LoginPage', signup: 'SignUpPage', 'set-password': 'SetPasswordPage', b: 'BillLinkPage',
  billing: 'BillingPage', products: 'ProductsPage', bills: 'BillsPage',
  customers: 'CustomersPage', suppliers: 'SuppliersPage', inventory: 'InventoryPage',
  settings: 'SettingsPage', staff: 'StaffPage',
}

/**
 * A phone on a slow link otherwise waits for the app's files, then for the page's own files and
 * GET /auth/session, then for the page's data: three waits of half a second or more each. A small
 * script in index.html starts the page's files (the page and the shared files it needs, by the
 * address's first path part) and GET /auth/session with the app's own files, so the first two are
 * one wait. lib/session.ts takes that answer when it was asked for the same firm, else asks again.
 * Build only: in development the app asks as before.
 */
function openingPageEarly(): Plugin {
  let base = '/'
  // As in policyPageFiles: the API origin from Vite's resolved env, so a .env file counts too.
  let apiUrl = ''
  return {
    name: 'munim:opening-page-early',
    apply: 'build',
    configResolved(config) {
      base = config.base
      apiUrl = String(config.env.VITE_API_URL ?? '')
    },
    transformIndexHtml: {
      order: 'post',
      handler(html, { bundle, chunk }) {
        if (!bundle || !chunk) return html
        const chunks = Object.values(bundle).filter((c): c is Rollup.OutputChunk => c.type === 'chunk')
        const byFile = new Map(chunks.map((c) => [c.fileName, c]))
        // Files the entry loads anyway (index.html already preloads them).
        const shell = new Set<string>()
        const reach = (file: string, into: Set<string>) => {
          if (into.has(file)) return
          into.add(file)
          byFile.get(file)?.imports.forEach((f) => reach(f, into))
        }
        reach(chunk.fileName, shell)
        const files: Record<string, string[]> = {}
        for (const [section, page] of Object.entries(PAGE_BY_SECTION)) {
          const pageChunk = chunks.find((c) => c.facadeModuleId === src(`pages/${page}.tsx`))
          if (!pageChunk) continue
          const needed = new Set<string>()
          reach(pageChunk.fileName, needed)
          files[section] = [...needed].filter((f) => !shell.has(f)).map((f) => base + f)
        }
        const apiOrigin = apiUrl.trim().replace(/\/+$/, '')
        // As lib/session.ts asks it: no firm with an address per firm (the cached host answer says
        // so), this tab's firm otherwise. One host with a cached answer: the app first picks the
        // person's last firm (AuthContext), so it asks itself.
        const script = `(function(){
var d=document,f=${JSON.stringify(files)}[location.pathname.split('/')[1]]||[];
f.forEach(function(h){var l=d.createElement('link');l.rel='modulepreload';l.crossOrigin='';l.href=h;d.head.appendChild(l);});
var host=null,shop=null;try{host=JSON.parse(localStorage.getItem('munim:host'));}catch(e){}
var multi=!!host&&host.enabled&&['OFF','FOREIGN','API'].indexOf(host.kind)<0;
if(host&&!multi)return;
if(!multi)try{var s=JSON.parse(sessionStorage.getItem('munim:firm'));if(s&&typeof s.userId==='number'&&typeof s.shopId==='number')shop=s.shopId;}catch(e){}
var h={Accept:'application/json, text/plain, */*'};if(shop!=null)h['X-Shop-Id']=String(shop);
var a=fetch(${JSON.stringify(`${apiOrigin}/api/v1/auth/session`)},{credentials:'include',headers:h,signal:AbortSignal.timeout?AbortSignal.timeout(30000):undefined}).then(function(r){
if(!r.ok)throw new Error(String(r.status));var hd={};r.headers.forEach(function(v,k){hd[k]=v;});
return r.json().then(function(data){return{data:data,headers:hd};});});
a.catch(function(){});window.__munimSession={shopId:shop,answer:a};
})();`
        // Before the stylesheet: a script after it would wait for it.
        return html.replace(/(\s*)<link rel="stylesheet"/, (m, space) => `${space}<script>${script}</script>${m}`)
      },
    },
  }
}

export default defineConfig(({ command }) => ({
  base: command === 'build' && assetOrigin ? `${assetOrigin}/` : '/',
  plugins: [react(), tailwindcss(), openingPageEarly(), fullShareImage(), landingPageFile(), searchFiles()],
  resolve: {
    alias: {
      '@': path.resolve(__dirname, './src'),
    },
  },
  build: {
    rollupOptions: {
      output: {
        // React and the router in a file of their own: it stays the same across releases,
        // so browsers keep it cached when only the app's code changes.
        manualChunks(id, { getModuleInfo, getModuleIds }) {
          if (/[\\/]node_modules[\\/](react|react-dom|react-router|react-router-dom|scheduler)[\\/]/.test(id)) return 'react'
          // Every icon the app uses (small each) in one file, not one request per icon.
          if (/[\\/]node_modules[\\/]lucide-react[\\/]/.test(id)) return 'icons'
          // The app's own code outside the pages in three files (groupModules): otherwise a page
          // asks for up to 20 small files, each a round trip on a phone, and a customer opening a
          // bill link would download pieces only the signed-in pages use.
          if (!/\.tsx?$/.test(id) || !id.startsWith(src('')) || id.startsWith(src('pages'))) return
          groups ??= groupModules(getModuleInfo, getModuleIds)
          return groups.get(id)
        },
      },
    },
  },
  cacheDir: process.env.DEV_CACHE_DIR || undefined,
  server: {
    port: Number(process.env.DEV_PORT) || 5173,
    strictPort: Boolean(process.env.DEV_PORT),
    // Firm addresses locally work as in production on lvh.me, a public name whose every
    // subdomain points to 127.0.0.1 (app.lvh.me, giriraj-agency.lvh.me): one sign-in cookie for
    // all of them, with the server on APP_BASE_DOMAIN=lvh.me APP_COOKIE_DOMAIN=lvh.me. So Vite
    // listens on 127.0.0.1 (localhost:5173 still opens) and accepts *.lvh.me. Other names:
    // DEV_ALLOWED_HOSTS=.munim.test (comma-separated); another address: DEV_HOST.
    host: process.env.DEV_HOST || '127.0.0.1',
    allowedHosts: ['.lvh.me', ...(process.env.DEV_ALLOWED_HOSTS ?? '').split(',').map((h) => h.trim()).filter(Boolean)],
    proxy: {
      '/api': {
        target: api,
        // The server must see the browser's host (giriraj.localhost:5173) to pick the firm; the call is then same-origin for its CORS check.
        changeOrigin: false,
      },
      // Proxy the voice WebSocket too, so it shares the page origin (and therefore
      // reliably sends the HttpOnly `jwt` cookie) instead of connecting cross-origin
      // straight to :8080. `ws: true` enables WebSocket upgrade forwarding.
      '/ws': {
        target: api.replace(/^http/, 'ws'),
        ws: true,
        // Keep the browser's Host, as for /api: the server picks the firm from it.
        changeOrigin: false,
      },
    },
  },
}))
