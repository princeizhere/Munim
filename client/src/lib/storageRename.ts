/**
 * The app was renamed from Vyapaar to Munim (25 Oct 2026), and its browser storage keys
 * with it ('vyapaar:…' → 'munim:…'). Imported first in main.tsx, so before anything reads
 * them, the old keys are moved over once per browser: no saved draft, cart, firm choice
 * or sign-in hand-over is lost. A key already saved under the new name wins.
 */
const OLD = 'vyapaar:';
const NEW = 'munim:';

function moveKeys(store: Storage) {
  const old: string[] = [];
  for (let i = 0; i < store.length; i++) {
    const key = store.key(i);
    if (key?.startsWith(OLD)) old.push(key);
  }
  for (const key of old) {
    const value = store.getItem(key);
    const renamed = NEW + key.slice(OLD.length);
    if (value !== null && store.getItem(renamed) === null) store.setItem(renamed, value);
    store.removeItem(key);
  }
}

for (const store of [() => window.localStorage, () => window.sessionStorage]) {
  try {
    moveKeys(store());
  } catch {
    // Storage blocked (private mode, site data off): nothing saved to move.
  }
}

export {};
