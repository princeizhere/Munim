import api from './api';
import type { HostFirm, HostInfo } from '../lib/hosts';

export const hostApi = {
  /**
   * What this page's host is (marketing, app, admin, a firm …). No name is sent:
   * the server classifies the host it actually sees.
   */
  getHost: () => api.get<HostInfo>('/public/host'),
  /** A firm's name and logo by its web address name (404 until it's been reviewed), for the app's sign-in page. */
  getFirm: (subdomain: string) => api.get<HostFirm>(`/public/host/firms/${encodeURIComponent(subdomain)}`),
};
