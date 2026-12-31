import { useEffect, useRef } from 'react';
import { Icon } from './Icon';

type Props = { name: string; deleting: boolean; error: string; onCancel: () => void; onConfirm: () => void };

export function ConfirmDeleteDialog({ name, deleting, error, onCancel, onConfirm }: Props) {
  const dialog = useRef<HTMLDialogElement>(null);
  const cancel = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    const element = dialog.current;
    const previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    if (!element) return;
    element.showModal();
    cancel.current?.focus();
    return () => {
      if (element.open) element.close();
      if (previousFocus?.isConnected) previousFocus.focus();
    };
  }, []);

  return <dialog ref={dialog} className="confirm-dialog" aria-labelledby="delete-file-title" aria-describedby="delete-file-description"
    onCancel={event => { event.preventDefault(); if (!deleting) onCancel(); }}>
    <div className="confirm-dialog-heading"><span className="confirm-dialog-icon"><Icon name="trash" /></span><div><h2 id="delete-file-title">Delete file?</h2><p className="confirm-dialog-name">{name}</p></div></div>
    <p id="delete-file-description">This deletes the file and all its versions. This cannot be undone.</p>
    {error && <p className="error" role="alert">{error}</p>}
    <div className="confirm-dialog-actions"><button ref={cancel} type="button" className="secondary" disabled={deleting} onClick={onCancel}>Cancel</button><button type="button" className="danger" aria-label="Confirm deletion" disabled={deleting} onClick={onConfirm}>{deleting ? 'Deleting…' : 'Delete file'}</button></div>
  </dialog>;
}
