import type { AnchorHTMLAttributes } from 'react';
import { Link } from 'react-router-dom';
import { localPath } from '../lib/hosts';

type HostLinkProps = AnchorHTMLAttributes<HTMLAnchorElement> & { href: string };

/**
 * A link made with lib/hosts.ts (appUrl, marketingUrl …): an in-app link when
 * it stays on this page's origin (always, on one host), a plain link (full
 * page load) when it goes to another of the app's addresses.
 */
export default function HostLink({ href, ...rest }: HostLinkProps) {
  const path = localPath(href);
  return path != null ? <Link to={path} {...rest} /> : <a href={href} {...rest} />;
}
