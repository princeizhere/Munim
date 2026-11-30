import { renderToString } from 'react-dom/server';
import { MemoryRouter } from 'react-router-dom';
import { AuthProvider } from './context/AuthContext';
import { ToastProvider } from './context/ToastContext';
import LandingPage from './pages/LandingPage';

/**
 * The landing page drawn at build time, as a signed-out visitor first sees it: vite.config.ts
 * (landingPageFile) loads this file and puts the markup in dist/landing.html, so search engines,
 * link previews and anyone without JavaScript get the page's words. Nothing here runs in the
 * browser; only what the page shows while drawing counts (its effects don't run).
 */
export function renderLanding(): string {
  return renderToString(
    <MemoryRouter>
      <ToastProvider>
        <AuthProvider>
          <LandingPage />
        </AuthProvider>
      </ToastProvider>
    </MemoryRouter>
  );
}
