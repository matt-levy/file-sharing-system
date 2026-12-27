import type { DragEvent } from 'react';

const MIME = 'application/x-workspace-item';
export type ExplorerItem = { kind: 'file' | 'folder'; id: string; organizationId: string };

export function beginItemDrag(event: DragEvent, item: ExplorerItem) {
  event.dataTransfer.setData(MIME, JSON.stringify(item));
  event.dataTransfer.effectAllowed = 'move';
}

export function allowItemDrop(event: DragEvent) {
  if (Array.from(event.dataTransfer.types).includes(MIME)) {
    event.preventDefault();
    event.dataTransfer.dropEffect = 'move';
  }
}

export function readItemDrop(event: DragEvent, organizationId: string): ExplorerItem | null {
  if (!Array.from(event.dataTransfer.types).includes(MIME)) return null;
  event.preventDefault();
  event.stopPropagation();
  try {
    const item = JSON.parse(event.dataTransfer.getData(MIME)) as ExplorerItem;
    return item.organizationId === organizationId && (item.kind === 'file' || item.kind === 'folder') && typeof item.id === 'string' ? item : null;
  } catch { return null; }
}
