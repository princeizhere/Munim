/**
 * Styles for the sign-in pages (Login, Set password): the landing page's look,
 * scoped under .lg-root. Built on the app's tokens from index.css.
 */
export const LOGIN_CSS = `
.lg-root{
  --lg-primary:#bd5733;
  --lg-primary-hover:#a94a29;
  --lg-accent-ink:oklch(54% 0.15 45);
  position:relative; min-height:100vh; display:flex !important; flex-direction:column;
  background:var(--bg); color:var(--ink);
  font-family:'Inter', system-ui, -apple-system, 'Segoe UI', sans-serif; font-size:16px; line-height:1.6;
  overflow-x:hidden;
}
.lg-root *{ box-sizing:border-box; }
.lg-root :focus-visible{ outline:3px solid var(--accent); outline-offset:3px; border-radius:6px; }
.lg-bg{ position:absolute; inset:0; pointer-events:none;
  background:
    radial-gradient(var(--lg-glow-size, 45% 55%) at var(--lg-glow-at, 25% 45%), oklch(93% 0.05 60 / .9), transparent 70%),
    repeating-linear-gradient(180deg, transparent 0 43px, var(--line) 43px 44px);
  -webkit-mask-image:linear-gradient(180deg, #000 0%, #000 65%, transparent 100%);
  mask-image:linear-gradient(180deg, #000 0%, #000 65%, transparent 100%);
}

/* Top bar — same as the landing page nav */
.lg-top{ position:relative; display:flex; align-items:center; justify-content:space-between; gap:16px;
  width:100%; max-width:1280px; margin:0 auto; height:72px;
  padding:0 max(24px, env(safe-area-inset-right, 0px)) 0 max(24px, env(safe-area-inset-left, 0px)); }
.lg-brand{ display:inline-flex; align-items:center; gap:11px; font-weight:800; font-size:17px; letter-spacing:-0.01em; color:var(--ink); }
.lg-brand-mark{ width:32px; height:32px; flex-shrink:0; background:url('/tile-small.svg') center / 100% 100% no-repeat; }
.lg-back{ display:inline-flex; align-items:center; gap:8px; padding:10px 16px; border-radius:12px;
  border:1.5px solid var(--line-2); background:var(--surface); color:var(--ink);
  font-size:14.5px; font-weight:600; transition:border-color .15s; }
.lg-back:hover{ border-color:var(--ink-3); }
.lg-back svg{ transition:transform .15s; }
.lg-back:hover svg{ transform:translateX(-2px); }

/* Main: pitch + card */
.lg-main{ position:relative; flex:1; width:100%; max-width:1280px; margin:0 auto;
  display:grid; grid-template-columns:minmax(0, 1fr) minmax(0, 440px); gap:80px; align-items:center;
  padding:40px max(24px, env(safe-area-inset-right, 0px)) 72px max(24px, env(safe-area-inset-left, 0px)); }

.lg-eyebrow{ display:inline-flex; align-items:center; gap:10px; font-size:14px; font-weight:600; color:var(--ink-2);
  background:var(--surface); border:1px solid var(--line-2); padding:8px 16px 8px 12px; border-radius:999px; box-shadow:var(--shadow-1); }
.lg-eyebrow-dot{ width:8px; height:8px; border-radius:50%; background:var(--accent); box-shadow:0 0 0 4px oklch(70% 0.17 55 / .2); }
.lg-pitch h2{ margin:26px 0 0; font-size:clamp(2.8rem, 4.8vw, 4.4rem); line-height:.98; font-weight:800; letter-spacing:-0.05em; padding-bottom:.06em; color:var(--ink); }
.lg-accent{ color:var(--lg-accent-ink); }
.lg-lede{ margin:24px 0 0; font-size:1.15rem; color:var(--ink-2); max-width:32em; }
.lg-points{ list-style:none; padding:0; margin:26px 0 0; display:grid; grid-template-columns:repeat(2, max-content); gap:12px 32px; color:var(--ink-2); font-size:15px; font-weight:500; }
.lg-points li{ display:inline-flex; align-items:center; gap:7px; }
.lg-points svg{ color:var(--ok); flex-shrink:0; }

.lg-card{ background:var(--surface); border:1px solid var(--line); border-radius:22px; padding:40px; box-shadow:var(--shadow-3); }
.lg-card h1{ margin:0; font-size:28px; font-weight:800; letter-spacing:-0.03em; color:var(--ink); }
.lg-sub{ margin:6px 0 0; font-size:14.5px; color:var(--ink-3); }
.lg-error{ margin-top:20px; padding:10px 12px; background:var(--danger-soft); color:var(--danger); border-radius:10px; font-size:13.5px; font-weight:500; }
.lg-card form{ margin-top:28px; }
.lg-label{ display:block; font-size:12px; font-weight:600; letter-spacing:.08em; text-transform:uppercase; color:var(--ink-3); margin-bottom:8px; }
.lg-label-row{ display:flex; justify-content:space-between; align-items:baseline; margin-top:18px; }
.lg-label-row .lg-label{ margin-bottom:8px; }
.lg-input{ width:100%; padding:13px 14px; border-radius:12px; border:1px solid var(--line-2); background:var(--bg); font-size:15px; color:var(--ink); outline:none; transition:border-color .15s, box-shadow .15s; }
.lg-root .lg-input:focus-visible{ outline:none; border-radius:12px; }
.lg-input:focus{ border-color:var(--lg-primary); box-shadow:0 0 0 3px oklch(55% 0.15 40 / .15); background:var(--surface); }
.lg-pass{ position:relative; }
.lg-pass .lg-input{ padding-right:44px; }
.lg-eye{ position:absolute; right:8px; top:50%; transform:translateY(-50%); width:32px; height:32px; display:grid; place-items:center; border-radius:8px; color:var(--ink-3); }
.lg-eye:hover{ background:var(--hover); color:var(--ink); }
.lg-link{ display:inline-flex; align-items:center; gap:6px; font-size:13.5px; font-weight:500; color:var(--lg-accent-ink); }
.lg-link:hover{ text-decoration:underline; }
.lg-link.strong{ font-weight:600; }
.lg-submit{ margin-top:26px; width:100%; display:flex; align-items:center; justify-content:center; gap:8px;
  padding:15px 18px; border-radius:12px; background:var(--lg-primary) !important; color:#fff !important; font-size:15.5px; font-weight:600;
  box-shadow:0 10px 24px -12px oklch(55% 0.15 40 / .7); transition:background .15s, transform .15s; }
.lg-submit:hover{ background:var(--lg-primary-hover) !important; }
.lg-submit:active{ transform:translateY(1px); }
.lg-submit:disabled{ opacity:.7; cursor:progress; }
.lg-new{ margin-top:28px; padding-top:22px; border-top:1px solid var(--line); display:flex; flex-wrap:wrap; align-items:center; gap:6px 8px; font-size:14px; color:var(--ink-2); }

@media (prefers-reduced-motion: reduce){ .lg-root *{ transition:none !important; } }

/* Tablet and phone: a compact version of the pitch above the card, both
   centred in the space below the top bar. */
@media (max-width: 1023px){
  .lg-main{ grid-template-columns:minmax(0, 460px); justify-content:center; align-content:center; align-items:start; gap:44px; padding-top:24px; }
  .lg-root{ --lg-glow-size:90% 40%; --lg-glow-at:50% 30%; }
  .lg-pitch{ display:grid; justify-items:center; text-align:center; }
  .lg-pitch h2{ margin-top:18px; font-size:clamp(2.2rem, 9vw, 3rem); }
  .lg-lede,.lg-points{ display:none; }
}
@media (max-width: 640px){
  .lg-top{ height:64px; padding-left:max(18px, env(safe-area-inset-left, 0px)); padding-right:max(18px, env(safe-area-inset-right, 0px)); }
  .lg-back{ padding:9px 13px; font-size:14px; }
  .lg-main{ padding:16px max(18px, env(safe-area-inset-right, 0px)) calc(40px + env(safe-area-inset-bottom, 0px)) max(18px, env(safe-area-inset-left, 0px)); gap:36px; }
  .lg-eyebrow{ font-size:13px; padding:7px 14px 7px 11px; }
  .lg-card{ padding:28px 22px; border-radius:20px; }
  .lg-card h1{ font-size:25px; }
}
@media (max-width: 640px) and (max-height: 700px){
  .lg-pitch{ display:none; }
}
`;
