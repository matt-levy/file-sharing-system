import { useCallback, useEffect, useRef, useState, type ChangeEvent, type DragEvent, type FormEvent } from 'react';
import { SharesPanel } from './SharesPanel';
import { Icon } from './Icon';
import { FolderTree, type Folder } from './FolderTree';
import { SectionHeader } from './SectionHeader';
import { StatusBadge } from './StatusBadge';
import { ConfirmDeleteDialog } from './ConfirmDeleteDialog';
import { allowItemDrop, beginItemDrag, readItemDrop, type ExplorerItem } from './explorerDrag';

type FileEntry = { id: string; name: string; createdAt: string; favorited: boolean };
type Version = { id: string; versionNumber: number; size: number; mediaType: string; status: string; createdAt: string; processingReason: string | null; retryable: boolean };
type Quota = { usedBytes: number; quotaBytes: number };
type Props = { organizationId: string; getToken: () => Promise<string> };
class UploadFailure extends Error {}

function formatSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 ** 2) return `${(bytes / 1024).toFixed(1)} KiB`;
  if (bytes < 1024 ** 3) return `${(bytes / 1024 ** 2).toFixed(1)} MiB`;
  return `${(bytes / 1024 ** 3).toFixed(1)} GiB`;
}

export function FilesPanel({ organizationId, getToken }: Props) {
  const [files, setFiles] = useState<FileEntry[]>([]);
  const [folders, setFolders] = useState<Folder[]>([]);
  const [currentFolder, setCurrentFolder] = useState<string | null>(null);
  const [newFolder, setNewFolder] = useState('');
  const [creatingFolder, setCreatingFolder] = useState(false);
  const [savingFolder, setSavingFolder] = useState(false);
  const [folderError, setFolderError] = useState('');
  const [versions, setVersions] = useState<Record<string, Version[]>>({});
  const [openVersions, setOpenVersions] = useState<Set<string>>(() => new Set());
  const [search, setSearch] = useState('');
  const [sort, setSort] = useState('newest');
  const [favoritesOnly, setFavoritesOnly] = useState(false);
  const [favoriteBusy, setFavoriteBusy] = useState<string | null>(null);
  const [quota, setQuota] = useState<Quota | null>(null);
  const [renaming, setRenaming] = useState(false);
  const [renameValue, setRenameValue] = useState('');
  const [offset, setOffset] = useState(0);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [progress, setProgress] = useState(0);
  const [error, setError] = useState('');
  const [loadError, setLoadError] = useState('');
  const [notice, setNotice] = useState('');
  const [confirmDelete, setConfirmDelete] = useState<FileEntry | null>(null);
  const [deleting, setDeleting] = useState(false);
  const [deleteError, setDeleteError] = useState('');
  const deletingRef = useRef(false);
  const [confirmFolderDelete, setConfirmFolderDelete] = useState(false);
  const [folderActionBusy, setFolderActionBusy] = useState(false);
  const [treeRevision, setTreeRevision] = useState(0);
  const [moving, setMoving] = useState<{kind: 'file' | 'folder'; id: string; name: string} | null>(null);
  const [dropTarget, setDropTarget] = useState<string | null>(null);
  const [shareTarget, setShareTarget] = useState<{fileId:string;versionId:string;name:string}|null>(null);
  const selector = useRef<HTMLInputElement>(null);
  const treeContainer = useRef<HTMLDivElement>(null);
  const moveTrigger = useRef<HTMLElement | null>(null);
  const loadSequence = useRef(0);
  const viewKey = useRef(`${currentFolder || 'root'}:${favoritesOnly}`);
  const base = `/api/organizations/${organizationId}/files`;

  const load = useCallback(async () => {
    const request = ++loadSequence.current;
    try {
      const token=await getToken();
      const [response,folderResponse,quotaResponse]=await Promise.all([
        fetch(favoritesOnly ? `${base}/favorites?limit=20&offset=${offset}` : `${base}?limit=20&offset=${offset}&search=${encodeURIComponent(search)}&folder=${currentFolder || 'root'}&sort=${sort}`,{ headers: { Authorization: `Bearer ${token}` } }),
        fetch(`/api/organizations/${organizationId}/folders`,{ headers: { Authorization: `Bearer ${token}` } }),
        fetch(`${base}/quota`,{ headers: { Authorization: `Bearer ${token}` } }),
      ]);
      if (!folderResponse.ok || !quotaResponse.ok) throw new Error();
      const folderEntries: Folder[]=await folderResponse.json();
      const quotaData: Quota=await quotaResponse.json();
      if (response.status===404 && currentFolder && !folderEntries.some(folder => folder.id===currentFolder)) {
        if (request === loadSequence.current) {
          setFolders(folderEntries); setCurrentFolder(null); setOffset(0); setSearch('');
          setNotice('This folder is no longer available. Showing Files.');
        }
        return;
      }
      if (!response.ok) throw new Error();
      const entries: FileEntry[]=await response.json();
      const versionLists=await Promise.all(entries.map(async file => {
        const result=await fetch(`${base}/${file.id}/versions`,{ headers: { Authorization: `Bearer ${token}` } });
        if (!result.ok) throw new Error();
        return [file.id, await result.json() as Version[]] as const;
      }));
      if (request === loadSequence.current) { setFiles(entries); setFolders(folderEntries); setQuota(quotaData); setVersions(Object.fromEntries(versionLists)); setLoadError(''); }
    } catch { if (request === loadSequence.current) setLoadError('Unable to refresh files. Check your connection and try again.'); }
    finally { if (request === loadSequence.current) setLoading(false); }
  },[base,getToken,offset,search,currentFolder,organizationId,sort,favoritesOnly]);
  useEffect(() => {
    const nextView=`${currentFolder || 'root'}:${favoritesOnly}`;
    if (viewKey.current!==nextView) { viewKey.current=nextView; setFiles([]); setVersions({}); setOpenVersions(new Set()); }
    setLoading(true); void load();
    const timer=window.setInterval(() => void load(),5000);
    return () => window.clearInterval(timer);
  },[load,currentFolder,favoritesOnly]);

  async function upload(file: File, fileId?: string) {
    setError(''); setNotice('');
    if(file.size===0 || file.size>20*1024*1024) { setError('Choose a file between 1 byte and 20 MiB.'); return; }
    setBusy(true); setProgress(0);
    try {
      const token=await getToken();
      await new Promise<void>((resolve,reject) => {
        const xhr=new XMLHttpRequest();
        xhr.open('POST',fileId ? `${base}/${fileId}/versions` : `${base}${currentFolder ? `?folderId=${encodeURIComponent(currentFolder)}` : ''}`);
        xhr.setRequestHeader('Authorization',`Bearer ${token}`);
        xhr.upload.onprogress=event => { if(event.lengthComputable) setProgress(Math.round(event.loaded/event.total*100)); };
        xhr.timeout=120_000;
        xhr.onerror=() => reject(new UploadFailure('Network error. Check your connection and try again.'));
        xhr.ontimeout=() => reject(new UploadFailure('Upload timed out. Check your connection and try again.'));
        xhr.onload=() => xhr.status>=200 && xhr.status<300 ? resolve() : reject(new UploadFailure(
          xhr.status===413 ? 'Upload is too large or exceeds your organization’s available storage.' :
          xhr.status===401 ? 'Your session has expired. Sign in and try again.' :
          xhr.status===403 || xhr.status===404 ? 'You no longer have access to this location.' :
          'Unable to upload the file. Please try again.'));
        const body=new FormData(); body.append('file',file); xhr.send(body);
      });
      setTreeRevision(value => value + 1); setNotice('Upload received. The file must pass validation and scanning before download.'); await load();
    } catch (failure) { setError(failure instanceof UploadFailure ? failure.message : 'Unable to upload the file. Please try again.'); }
    finally { setBusy(false); }
  }
  async function download(file: FileEntry,version: Version) {
    setError('');
    try {
      const token=await getToken();
      const response=await fetch(`${base}/${file.id}/versions/${version.id}/download`,{ headers: { Authorization: `Bearer ${token}` } });
      if(!response.ok) throw new Error();
      const url=URL.createObjectURL(await response.blob());
      const link=document.createElement('a'); link.href=url; link.download=file.name; link.click(); URL.revokeObjectURL(url);
    } catch { setError('Unable to download this file.'); }
  }
  async function retryProcessing(file: FileEntry, version: Version) {
    setError(''); setNotice('');
    try {
      const response=await fetch(`${base}/${file.id}/versions/${version.id}/retry`,{method:'POST',headers:{Authorization:`Bearer ${await getToken()}`}});
      if (!response.ok) throw new Error();
      setNotice('Processing queued.'); await load();
    } catch { setError('Unable to retry processing.'); }
  }
  async function toggleFavorite(file: FileEntry) {
    setFavoriteBusy(file.id); setError('');
    try {
      const response=await fetch(`${base}/${file.id}/favorite`,{method:file.favorited ? 'DELETE' : 'PUT',headers:{Authorization:`Bearer ${await getToken()}`}});
      if (!response.ok) throw new Error();
      ++loadSequence.current;
      setFiles(previous => favoritesOnly ? previous.filter(item => item.id!==file.id) : previous.map(item => item.id===file.id ? {...item,favorited:!file.favorited} : item));
      await load();
    } catch { setError('Unable to update favorites. Please try again.'); }
    finally { setFavoriteBusy(null); }
  }
  async function remove(file: FileEntry) {
    if (deletingRef.current) return;
    deletingRef.current=true; setDeleting(true); setDeleteError(''); setError('');
    try {
      const token=await getToken(); const response=await fetch(`${base}/${file.id}`,{ method:'DELETE',headers:{ Authorization:`Bearer ${token}` } });
      if(!response.ok) throw new Error();
      setConfirmDelete(null); setTreeRevision(value => value + 1); setNotice('File deleted.'); await load();
    } catch { setDeleteError('Unable to delete this file. Please try again.'); }
    finally { deletingRef.current=false; setDeleting(false); }
  }
  async function createFolder(event: FormEvent) {
    event.preventDefault();
    if (savingFolder) return;
    setFolderError(''); setNotice(''); setSavingFolder(true);
    try {
      const response=await fetch(`/api/organizations/${organizationId}/folders`,{method:'POST',headers:{ Authorization:`Bearer ${await getToken()}`, 'Content-Type':'application/json' },body:JSON.stringify({name:newFolder,parentId:currentFolder})});
      if (response.status===409) { setFolderError('A folder with this name already exists here.'); return; }
      if (!response.ok) throw new Error();
      setNewFolder(''); setCreatingFolder(false); setTreeRevision(value => value + 1); setNotice('Folder created.'); await load();
    } catch { setFolderError('Unable to create the folder. Check its name and your permissions.'); }
    finally { setSavingFolder(false); }
  }
  async function moveFile(fileId: string, folderId: string | null): Promise<boolean> {
    setError(''); setNotice(''); setFolderActionBusy(true);
    try {
      const response=await fetch(`${base}/${fileId}/folder`,{method:'PUT',headers:{ Authorization:`Bearer ${await getToken()}`, 'Content-Type':'application/json' },body:JSON.stringify({folderId})});
      if (!response.ok) throw new Error();
      setTreeRevision(value => value + 1); setNotice('File moved.'); await load(); return true;
    } catch { setError('Unable to move the file. Check your permissions and try again.'); return false; }
    finally { setFolderActionBusy(false); }
  }
  async function moveFolder(folderId: string, parentId: string | null): Promise<boolean> {
    setError(''); setNotice(''); setFolderActionBusy(true);
    try {
      const response=await fetch(`/api/organizations/${organizationId}/folders/${folderId}/parent`,{method:'PUT',headers:{ Authorization:`Bearer ${await getToken()}`, 'Content-Type':'application/json' },body:JSON.stringify({parentId})});
      if (response.status===409) { setError('Cannot move this folder there. Check for a duplicate name or a folder inside itself.'); return false; }
      if (!response.ok) throw new Error();
      setFolders(previous => previous.map(folder => folder.id === folderId ? {...folder,parentId} : folder));
      setTreeRevision(value => value + 1); setNotice('Folder moved.'); await load(); return true;
    } catch { setError('Unable to move the folder. Check your permissions and try again.'); return false; }
    finally { setFolderActionBusy(false); }
  }
  async function deleteFolder(folder: Folder) {
    setError(''); setNotice(''); setFolderActionBusy(true);
    try {
      const response=await fetch(`/api/organizations/${organizationId}/folders/${folder.id}`,{method:'DELETE',headers:{ Authorization:`Bearer ${await getToken()}` }});
      if (response.status===409) { setError('This folder is not empty. Move or delete its files and subfolders first.'); return; }
      if (!response.ok) throw new Error();
      setFolders(previous => previous.filter(item => item.id !== folder.id));
      setConfirmFolderDelete(false); setTreeRevision(value => value + 1);
      setCurrentFolder(folder.parentId); setOffset(0); setSearch(''); setNotice('Folder deleted.');
    } catch { setError('Unable to delete the folder. Check your permissions and try again.'); }
    finally { setFolderActionBusy(false); }
  }
  async function renameFolder(event: FormEvent) {
    event.preventDefault();
    if (!current || folderActionBusy) return;
    setError(''); setNotice(''); setFolderActionBusy(true);
    try {
      const response=await fetch(`/api/organizations/${organizationId}/folders/${current.id}/name`,{method:'PUT',headers:{ Authorization:`Bearer ${await getToken()}`, 'Content-Type':'application/json' },body:JSON.stringify({name:renameValue})});
      if (response.status===409) { setError('A folder with this name already exists here.'); return; }
      if (!response.ok) throw new Error();
      setRenaming(false); setNotice('Folder renamed.'); await load();
    } catch { setError('Unable to rename the folder. Check its name and your permissions.'); }
    finally { setFolderActionBusy(false); }
  }
  function moveItem(item: ExplorerItem, destination: string | null) {
    if (folderActionBusy) return;
    setMoving(null);
    if (item.kind === 'folder') void moveFolder(item.id, destination);
    else void moveFile(item.id, destination);
  }
  function dropOnFolder(event: DragEvent, destination: string) {
    setDropTarget(null);
    const item=readItemDrop(event,organizationId);
    if (item) moveItem(item,destination);
  }
  function dragOverFolder(event: DragEvent, destination: string) {
    allowItemDrop(event);
    if (event.defaultPrevented) setDropTarget(destination);
  }
  function cancelFolderCreation() { setCreatingFolder(false); setNewFolder(''); setFolderError(''); }
  function enterFolder(folderId: string | null) { if (savingFolder || folderActionBusy) return; cancelFolderCreation(); setRenaming(false); setConfirmFolderDelete(false); setFavoritesOnly(false); setCurrentFolder(folderId); setOffset(0); setSearch(''); }
  function startMove(item: {kind:'file' | 'folder'; id:string; name:string}) {
    moveTrigger.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    cancelFolderCreation(); setError(''); setNotice(''); setMoving(item);
    requestAnimationFrame(() => treeContainer.current?.querySelector<HTMLButtonElement>('.folder-tree-root')?.focus());
  }
  function cancelMove() { setMoving(null); requestAnimationFrame(() => moveTrigger.current?.focus()); }
  async function selectTreeFolder(folderId: string | null) {
    if (!moving) { enterFolder(folderId); return; }
    if (folderActionBusy) return;
    const success = moving.kind === 'folder' ? await moveFolder(moving.id, folderId) : await moveFile(moving.id, folderId);
    if (success) setMoving(null);
  }
  function showTreeFile(folderId: string | null, file: {id:string;name:string}) { if (savingFolder || folderActionBusy || moving) return; enterFolder(folderId); setSearch(file.name.slice(0,100)); }
  const current=folders.find(folder => folder.id===currentFolder);
  const breadcrumbs: Folder[]=[];
  for (let item=current; item; item=folders.find(folder => folder.id===item?.parentId)) breadcrumbs.unshift(item);
  function dropped(event: DragEvent<HTMLDivElement>) { event.preventDefault(); if(!busy && event.dataTransfer.files[0]) void upload(event.dataTransfer.files[0]); }
  function chosen(event: ChangeEvent<HTMLInputElement>,fileId?: string) { const file=event.target.files?.[0]; if(file) void upload(file,fileId); event.target.value=''; }
  function toggleVersions(id: string) {
    setOpenVersions(previous => { const next=new Set(previous); if (next.has(id)) next.delete(id); else next.add(id); return next; });
  }

  return <><section className="files-section" aria-labelledby="files-heading"><SectionHeader id="files-heading" eyebrow="YOUR DOCUMENTS" title="Files" description="Upload, organize, and share files." icon="file" />
    <div className="explorer-layout"><div ref={treeContainer}><FolderTree folders={folders} currentFolder={currentFolder} loading={loading} onSelect={id => void selectTreeFolder(id)} organizationId={organizationId} getToken={getToken} revision={treeRevision} onSelectFile={showTreeFile} onMoveItem={moveItem} movingName={moving?.name || null} onCancelMove={cancelMove} creating={creatingFolder} folderName={newFolder} saving={savingFolder} error={folderError} onStartCreate={() => setCreatingFolder(true)} onFolderNameChange={setNewFolder} onCreate={createFolder} onCancelCreate={cancelFolderCreation} /></div><div className="explorer-content">
    {!favoritesOnly && <nav className="breadcrumbs" aria-label="Folder path"><button className="breadcrumb" onClick={() => enterFolder(null)}>Files</button>{breadcrumbs.map(folder => <span key={folder.id}><span aria-hidden="true"> / </span><button className="breadcrumb" aria-current={folder.id===currentFolder ? 'location' : undefined} onClick={() => enterFolder(folder.id)}>{folder.name}</button></span>)}</nav>}
    {busy && <p role="status">Uploading: <progress value={progress} max={100}>{progress}%</progress> {progress}%</p>}
    {loadError && <div className="refresh-error" role="alert"><span>{loadError}</span><button type="button" className="secondary" onClick={() => void load()}>Retry</button></div>}
    {error && <p className="error" role="alert">{error}</p>}{notice && <p role="status">{notice}</p>}
    <div className="file-toolbar"><div><h3>{favoritesOnly ? 'Favorites' : current ? current.name : 'Files'}</h3></div><div className="actions"><button type="button" className="secondary favorites-filter" aria-pressed={favoritesOnly} onClick={() => { setFavoritesOnly(!favoritesOnly); setOffset(0); setSearch(''); setRenaming(false); setConfirmFolderDelete(false); }}><Icon name="star" /> Favorites</button>{!favoritesOnly && <><div className="search-field"><label htmlFor="file-search" className="visually-hidden">Search files</label><Icon name="search" /><input id="file-search" placeholder="Search folder" value={search} onChange={event => { setSearch(event.target.value); setOffset(0); }} /></div><label className="sort-control">Sort<select aria-label="Sort files" value={sort} onChange={event => { setSort(event.target.value); setOffset(0); }}><option value="newest">Newest</option><option value="oldest">Oldest</option><option value="name">Name</option></select></label></>}</div></div>
    {quota && <p className="quota-note">Storage: {formatSize(quota.usedBytes)} of {formatSize(quota.quotaBytes)} used, including versions and pending cleanup.</p>}
    {!favoritesOnly && current && <div className="folder-management"><button className="secondary" aria-label={`Rename folder ${current.name}`} disabled={folderActionBusy} onClick={() => { cancelFolderCreation(); setRenameValue(current.name); setRenaming(true); }}>Rename</button><button className="secondary" aria-label={`Move folder ${current.name}`} disabled={folderActionBusy} onClick={() => startMove({kind:'folder',id:current.id,name:current.name})}><Icon name="folder" /> Move</button><button className="text-danger" disabled={folderActionBusy} onClick={() => setConfirmFolderDelete(true)}><Icon name="trash" /> Delete folder</button></div>}
    {current && renaming && <form className="rename-folder" onSubmit={renameFolder}><label htmlFor="rename-folder">Folder name</label><div className="actions"><input id="rename-folder" autoFocus required maxLength={200} value={renameValue} onChange={event => setRenameValue(event.target.value)} /><button disabled={folderActionBusy}>Save name</button><button type="button" className="secondary" disabled={folderActionBusy} onClick={() => setRenaming(false)}>Cancel</button></div></form>}
    {current && confirmFolderDelete && <div className="delete-confirm" role="group" aria-label={`Confirm deletion of folder ${current.name}`}><p>Delete “{current.name}”? Only empty folders can be deleted.</p><div className="actions"><button className="danger" disabled={folderActionBusy} onClick={() => void deleteFolder(current)}>Delete folder</button><button className="secondary" disabled={folderActionBusy} onClick={() => setConfirmFolderDelete(false)}>Cancel</button></div></div>}
    <div hidden={favoritesOnly}><div className="dropzone" onDragOver={event => event.preventDefault()} onDrop={dropped}><span className="upload-icon"><Icon name="upload" /></span><div><strong>{current ? 'Upload to ' + current.name : 'Upload files'}</strong><p>Drag a file here, or browse.</p><p className="upload-hint">PDF or PNG · 20 MiB max · scanned before download</p></div><button type="button" className="secondary" aria-label="Choose file" disabled={busy} onClick={() => selector.current?.click()}><Icon name="upload" /> Upload</button><input ref={selector} type="file" hidden accept="image/png,application/pdf" onChange={event => chosen(event)} /></div>
    <p className="format-note">PDFs: no links, forms, or encryption. PNGs: non-interlaced RGB or RGBA.</p></div>
    <div className="explorer-columns" aria-hidden="true"><span>Name</span><span>Status</span><span>Actions</span></div>
    {!favoritesOnly && folders.filter(folder => folder.parentId===currentFolder && (!search || folder.name.toLowerCase().includes(search.toLowerCase()))).length > 0 && <ul className="folder-list" aria-label="Folders">{folders.filter(folder => folder.parentId===currentFolder && (!search || folder.name.toLowerCase().includes(search.toLowerCase()))).map(folder => <li key={folder.id}><button className={`folder-card${dropTarget === folder.id ? ' is-drop-target' : ''}`} aria-label={folder.name} draggable onDragStart={event => beginItemDrag(event,{kind:'folder',id:folder.id,organizationId})} onDragOver={event => dragOverFolder(event,folder.id)} onDragLeave={() => setDropTarget(null)} onDrop={event => dropOnFolder(event,folder.id)} onClick={() => enterFolder(folder.id)}><span className="folder-identity"><span className="heading-icon"><Icon name="folder" /></span><strong>{folder.name}</strong></span><span className="folder-kind">Folder</span><Icon name="chevron" /></button></li>)}</ul>}
    {loading && <p role="status">Loading files…</p>}{!loading && !loadError && files.length===0 && (favoritesOnly || !folders.some(folder => folder.parentId===currentFolder && (!search || folder.name.toLowerCase().includes(search.toLowerCase())))) && <div className="empty-state"><span className="empty-icon"><Icon name="folder" /></span><strong>{favoritesOnly ? 'No favorites yet' : search ? 'No matching files' : 'This folder is empty'}</strong><p>{favoritesOnly ? 'Star a file to find it here.' : search ? 'Try a different search term.' : 'Upload a file or create a folder to get started.'}</p></div>}
    <ul className="file-list">{files.map(file => <li key={file.id}><div className="file-title"><span className="drag-handle" draggable title="Drag to a folder" aria-hidden="true" onDragStart={event => beginItemDrag(event,{kind:'file',id:file.id,organizationId})}><Icon name="grip" /></span><span className="file-icon"><Icon name="file" /></span><div><strong>{file.name}</strong><p>Added {new Date(file.createdAt).toLocaleString()}</p></div><button type="button" className="favorite-button" aria-label={`${file.favorited ? 'Remove' : 'Add'} ${file.name} ${file.favorited ? 'from' : 'to'} favorites`} aria-pressed={file.favorited} disabled={favoriteBusy!==null} onClick={() => void toggleFavorite(file)}><Icon name="star" /></button></div>
      <button type="button" className="file-details" aria-label={`Show versions of ${file.name}`} aria-expanded={openVersions.has(file.id)} aria-controls={`versions-${file.id}`} onClick={() => toggleVersions(file.id)}><span>Versions</span><span className="details-count">{(versions[file.id] || []).length}</span>{versions[file.id]?.[0] && <StatusBadge status={versions[file.id][0].status}>{versions[file.id][0].status.toLowerCase().replaceAll('_',' ')}</StatusBadge>}<Icon name="chevron" /></button><ul id={`versions-${file.id}`} className="version-list" hidden={!openVersions.has(file.id)}>{(versions[file.id] || []).map(version => <li key={version.id}><div className="version-main"><StatusBadge status={version.status}>Version {version.versionNumber} · {version.status.toLowerCase().replaceAll('_',' ')}</StatusBadge><span className="file-size">{version.size.toLocaleString()} bytes</span></div>{version.status==='REJECTED' && <p className="version-help">{version.processingReason==='MALWARE_DETECTED' ? 'The malware scanner flagged this version. It cannot be downloaded.' : version.processingReason==='UNSUPPORTED_CONTENT' ? 'This file could not be validated. Check the supported formats and PDF restrictions.' : 'This version did not pass validation or scanning.'}</p>}{version.status==='FAILED' && <><p className="version-help">Processing failed. {version.retryable ? 'Try processing again.' : 'Upload a new version.'}</p>{version.retryable && <button className="secondary" onClick={() => void retryProcessing(file,version)}>Retry processing</button>}</>}{version.status==='UPLOADED' && version.processingReason==='PROCESSING_ERROR' && <p className="version-help">Processing was interrupted. A retry is scheduled.</p>}{version.status==='AVAILABLE' && <div className="version-actions"><button className="secondary" aria-label={`Download version ${version.versionNumber}`} onClick={() => void download(file,version)}><Icon name="download" /> Download</button>{import.meta.env.VITE_ENABLE_SHARING === 'true' && <button className="secondary" aria-label={`Share version ${version.versionNumber}`} onClick={() => setShareTarget({fileId:file.id,versionId:version.id,name:file.name})}><Icon name="share" /> Share</button>}</div>}</li>)}</ul>
      <div className="file-actions">{versions[file.id]?.[0]?.status==='AVAILABLE' && <button className="secondary row-action" aria-label={`Download latest version of ${file.name}`} title="Download latest" onClick={() => void download(file,versions[file.id][0])}><Icon name="download" /></button>}<label className="version-upload row-action" title="Upload new version"><Icon name="upload" /><span className="visually-hidden">New version</span><input type="file" aria-label="Upload a new version" accept="image/png,application/pdf" disabled={busy} onChange={event => chosen(event,file.id)} /></label><button className="secondary row-action" aria-label={`Move ${file.name}`} title="Move" disabled={folderActionBusy} onClick={() => startMove({kind:'file',id:file.id,name:file.name})}><Icon name="folder" /></button>
      <button className="text-danger row-action" aria-label={`Delete ${file.name}`} title="Delete" onClick={() => { setDeleteError(''); setConfirmDelete(file); }}><Icon name="trash" /></button></div></li>)}</ul>
    {(offset>0 || files.length>=20) && <div className="actions file-pagination"><button className="secondary" disabled={offset===0} onClick={() => setOffset(Math.max(0,offset-20))}>Previous</button><button className="secondary" disabled={files.length<20} onClick={() => setOffset(offset+20)}>Next</button></div>}
    </div></div>
  </section>{confirmDelete && <ConfirmDeleteDialog name={confirmDelete.name} deleting={deleting} error={deleteError} onCancel={() => { if (!deletingRef.current) setConfirmDelete(null); }} onConfirm={() => void remove(confirmDelete)} />}{import.meta.env.VITE_ENABLE_SHARING === 'true' && <SharesPanel organizationId={organizationId} getToken={getToken} target={shareTarget} close={() => setShareTarget(null)} />}</>;
}
