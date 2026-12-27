import type { ReactNode } from 'react';

type Props = { status: string; children: ReactNode };

export function StatusBadge({ status, children }: Props) {
  return <span className={`version-status status-${status.toLowerCase()}`}>{children}</span>;
}
