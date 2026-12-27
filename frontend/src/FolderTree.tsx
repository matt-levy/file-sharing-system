import { useCallback, useEffect, useRef, useState, type DragEvent, type FormEvent } from 'react';
import { Icon } from './Icon';
import { allowItemDrop, beginItemDrag, readItemDrop, type ExplorerItem } from './explorerDrag';

export type Folder = { id: string; parentId: string | null; name: string };
type TreeFile = { id: string; name: string };
type Props = {
  folders: Folder[]; currentFolder: string | null; loading: boolean; onSelect: (id: string | null) => void;
  organizationId: string; getToken: () => Promise<string>; revision: number;
  onSelectFile: (folderId: string | null, file: TreeFile) => void;
  onMoveItem: (item: ExplorerItem, destination: string | null) => void;
  movingName: string | null; onCancelMove: () => void;
  creating: boolean; folderName: string; saving: boolean; error: string;
  onStartCreate: () => void; onFolderNameChange: (name: string) => void;
  onCreate: (event: FormEvent) => void; onCancelCreate: () => void;
};

function FolderFiles({ folderId, organizationId, getToken, revision, onSelectFile }: Pick<Props, 'organizationId' | 'getToken' | 'revision' | 'onSelectFile'> & { folderId: string | null }) {
  const [files, setFiles] = useState<TreeFile[]>([]);
  const [hasMore, setHasMore] = useState(false);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState(false);
  const sequence = useRef(0);
  const filesRef = useRef<TreeFile[]>([]);

  const load = useCallback(async (append = false) => {
    const request = ++sequence.current;
    const offset = append ? filesRef.current.length : 0;
    setLoading(true); setError(false);
    try {
      const token = await getToken();
      const response = await fetch(`/api/organizations/${organizationId}/files?folder=${folderId || 'root'}&limit=100&offset=${offset}`,
        { headers: { Authorization: `Bearer ${token}` } });
      if (!response.ok) throw new Error();
      const page: TreeFile[] = await response.json();
      if (request !== sequence.current) return;
      const next = append ? [...filesRef.current, ...page] : page;
      filesRef.current = next; setFiles(next); setHasMore(page.length === 100);
    } catch { if (request === sequence.current) setError(true); }
    finally { if (request === sequence.current) setLoading(false); }
  }, [folderId, getToken, organizationId]);

  useEffect(() => {
    void load();
    const timer = window.setInterval(() => { if (filesRef.current.length <= 100) void load(); }, 30000);
    return () => { sequence.current++; window.clearInterval(timer); };
  }, [load, revision]);

  return <ul className="folder-tree-files">
    {files.map(file => <li key={file.id}><button className="folder-tree-file" aria-label={`Show ${file.name}`} draggable
      onDragStart={event => beginItemDrag(event, { kind: 'file', id: file.id, organizationId })}
      onClick={() => onSelectFile(folderId, file)}><Icon name="file" /><span>{file.name}</span></button></li>)}
    {loading && files.length === 0 && <li className="folder-tree-hint">Loading files…</li>}
    {error && <li className="folder-tree-hint">Unable to load files. <button className="folder-tree-more" onClick={() => void load()}>Retry</button></li>}
    {hasMore && <li><button className="folder-tree-more" disabled={loading} onClick={() => void load(true)}>Load more files</button></li>}
  </ul>;
}

export function FolderTree({ folders, currentFolder, loading, onSelect, organizationId, getToken, revision, onSelectFile, onMoveItem, movingName, onCancelMove,
  creating, folderName, saving, error, onStartCreate, onFolderNameChange, onCreate, onCancelCreate }: Props) {
  const [expanded, setExpanded] = useState<Set<string>>(() => new Set(['root']));
  const [dropTarget, setDropTarget] = useState<string | null>(null);

  useEffect(() => {
    const ids = ['root'];
    let item = folders.find(folder => folder.id === currentFolder);
    while (item) { ids.push(item.id); item = folders.find(folder => folder.id === item?.parentId); }
    setExpanded(previous => {
      if (ids.every(id => previous.has(id))) return previous;
      return new Set([...previous, ...ids]);
    });
    // Preserve manual collapses when the periodically refreshed folder list changes.
  }, [currentFolder]);

  function toggle(id: string) {
    setExpanded(previous => { const next = new Set(previous); if (next.has(id)) next.delete(id); else next.add(id); return next; });
  }
  function selectFolder(id: string | null) {
    setExpanded(previous => new Set([...previous, id || 'root']));
    onSelect(id);
  }
  function drop(event: DragEvent, destination: string | null) {
    setDropTarget(null);
    const item = readItemDrop(event, organizationId);
    if (item) onMoveItem(item, destination);
  }
  function dragOver(event: DragEvent, id: string) {
    allowItemDrop(event);
    if (event.defaultPrevented) setDropTarget(id);
  }
  function renderChildren(parent: string | null) {
    const children = folders.filter(folder => folder.parentId === parent);
    if (!children.length) return null;
    return <ul>{children.map(folder => {
      const open = expanded.has(folder.id);
      return <li key={folder.id}>
        <div className="folder-tree-row">
          <button className="folder-tree-toggle" aria-label={`${open ? 'Collapse' : 'Expand'} ${folder.name}`} aria-expanded={open} onClick={() => toggle(folder.id)}><Icon name="chevron" /></button>
          <button className={`folder-tree-link${dropTarget === folder.id ? ' is-drop-target' : ''}`} aria-current={currentFolder === folder.id ? 'location' : undefined} draggable
            onDragStart={event => beginItemDrag(event, {kind:'folder',id:folder.id,organizationId})}
            onDragOver={event => dragOver(event, folder.id)} onDragLeave={() => setDropTarget(null)} onDrop={event => drop(event, folder.id)} onClick={() => selectFolder(folder.id)}><Icon name="folder" /><span>{folder.name}</span></button>
        </div>
        {open && <>{renderChildren(folder.id)}<FolderFiles folderId={folder.id} organizationId={organizationId} getToken={getToken} revision={revision} onSelectFile={onSelectFile} /></>}
      </li>;
    })}</ul>;
  }

  const rootOpen = expanded.has('root');
  return <nav className="folder-tree" aria-label="Folder tree">
    <div className="folder-tree-heading">FOLDERS</div>
    {movingName && <div className="tree-move-prompt" role="status"><p>Choose a folder for <strong>{movingName}</strong>.</p><button type="button" className="secondary" onClick={onCancelMove}>Cancel</button></div>}
    {!creating && !movingName && <button type="button" className="folder-tree-create" onClick={onStartCreate}><Icon name="plus" /> New folder</button>}
    {creating && <form className="tree-create-form" onSubmit={onCreate}>
      <p>Creating in <strong>{folders.find(folder => folder.id === currentFolder)?.name || 'Root folder'}</strong></p>
      <label htmlFor="folder-name">Folder name</label><input id="folder-name" maxLength={200} required autoFocus value={folderName} onChange={event => onFolderNameChange(event.target.value)} />
      {error && <p role="alert" className="error">{error}</p>}
      <div className="tree-create-actions"><button aria-label="Create folder" disabled={saving}>{saving ? 'Creating…' : 'Create'}</button><button type="button" className="secondary" disabled={saving} onClick={onCancelCreate}>Cancel</button></div>
    </form>}
    <div className="folder-tree-row"><button className="folder-tree-toggle" aria-label={`${rootOpen ? 'Collapse' : 'Expand'} Root folder`} aria-expanded={rootOpen} onClick={() => toggle('root')}><Icon name="chevron" /></button>
      <button className={`folder-tree-root${dropTarget === 'root' ? ' is-drop-target' : ''}`} aria-current={currentFolder === null ? 'location' : undefined} onDragOver={event => dragOver(event, 'root')} onDragLeave={() => setDropTarget(null)} onDrop={event => drop(event, null)} onClick={() => selectFolder(null)}><Icon name="folder" /> <span>Root folder</span></button></div>
    {rootOpen && <>{renderChildren(null)}<FolderFiles folderId={null} organizationId={organizationId} getToken={getToken} revision={revision} onSelectFile={onSelectFile} /></>}
    {folders.length === 0 && <p className="folder-tree-empty">{loading ? 'Loading folders…' : 'Create a folder to get organized.'}</p>}
    <p className="folder-tree-hint">Drag items onto a folder to move them.</p>
  </nav>;
}
