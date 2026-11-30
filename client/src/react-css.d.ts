import 'react';

/**
 * @types/react v19 ships a *closed* `CSSProperties` (no index signature), so
 * setting CSS custom properties inline — `style={{ '--x': 12 }}` — is a type
 * error out of the box. This augmentation re-opens it just for `--*` custom
 * properties, which is the fix csstype itself recommends.
 */
declare module 'react' {
  interface CSSProperties {
    [key: `--${string}`]: string | number | undefined;
  }
}
