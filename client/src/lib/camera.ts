import { appToken } from './appVersion';

/**
 * Take photo, next to a photo picker (Update Inventory, Import Dues, Add Bill): its own hidden
 * `<input type="file" accept="image/*" capture="environment">`, which opens the rear camera on a
 * phone or tablet, and in Munim's phone apps (MunimPlugin.kt on Android). The photo then goes the
 * same way as a picked one.
 * Offered on a touch screen or a coarse pointer, and in the Android or iOS app. A computer ignores
 * `capture` (it would open the same file picker again), so it keeps the single picker.
 */

/**
 * Whether Take photo is shown here, read each time a picker opens: the browser's phone view (dev
 * tools) or a tablet's keyboard coming off changes it while the page stays open.
 */
export function canTakePhoto(): boolean {
  const app = appToken();
  if (app) return app.platform === 'ANDROID' || app.platform === 'IOS';
  if (typeof window === 'undefined' || typeof navigator === 'undefined') return false;
  return (window.matchMedia?.('(pointer: coarse)').matches ?? false) || navigator.maxTouchPoints > 0;
}
