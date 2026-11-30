import { useState } from 'react';
import { avatarColor, initialsOf } from '../lib/format';

type Size = 'sm' | 'md' | 'lg';

interface AvatarProps {
  name: string;
  size?: Size;
  square?: boolean;
  /** Photo or logo URL; initials are shown when it's missing or fails to load. */
  src?: string | null;
}

export default function Avatar({ name, size = 'md', square = false, src }: AvatarProps) {
  const [failedSrc, setFailedSrc] = useState<string | null>(null);
  const cls = ['avatar', size === 'lg' ? 'lg' : size === 'sm' ? 'sm' : '', square ? 'sq' : '']
    .filter(Boolean)
    .join(' ');
  if (src && failedSrc !== src) {
    return (
      <img
        className={`${cls} avatar-img`}
        src={src}
        alt={name}
        onError={() => setFailedSrc(src)}
        loading="lazy"
        decoding="async"
      />
    );
  }
  return (
    <div className={cls} style={{ background: avatarColor(name) }}>
      {initialsOf(name)}
    </div>
  );
}
