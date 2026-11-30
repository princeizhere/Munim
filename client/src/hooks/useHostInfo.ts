import { useSyncExternalStore } from 'react';
import { hostConfirmed, hostInfo, subscribeHostInfo, type HostInfo } from '../lib/hosts';

/** This page's host info; re-renders when it's refreshed (e.g. the firm's name or logo changed). */
export function useHostInfo(): HostInfo {
  return useSyncExternalStore(subscribeHostInfo, hostInfo);
}

/** Whether the host info in use is final for this page load (lib/hosts.ts); re-renders when it becomes so. */
export function useHostConfirmed(): boolean {
  return useSyncExternalStore(subscribeHostInfo, hostConfirmed);
}
