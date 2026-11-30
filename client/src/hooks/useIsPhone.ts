import { useMediaQuery } from './useMediaQuery';

/** True on phones (under 640px, Tailwind's `sm`), kept up to date as the window resizes. */
export function useIsPhone(): boolean {
  return useMediaQuery('(max-width: 639px)');
}
