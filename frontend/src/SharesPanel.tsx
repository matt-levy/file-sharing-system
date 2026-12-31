import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { SectionHeader } from './SectionHeader';
import { StatusBadge } from './StatusBadge';
import { Icon } from './Icon';

type Share = { id:string; fileId:string; versionId:string; filename:string; email:string; expiresAt:string; revokedAt:string|null; createdAt:string; downloads:number; deliveryStatus:string };
type Target = { fileId:string; versionId:string; name:string };

export function SharesPanel({ organizationId, getToken, target, close }: { organizationId:string; getToken:()=>Promise<string>; target:Target|null; close:()=>void }) {
  const [shares,setShares]=useState<Share[]>([]);
  const [email,setEmail]=useState('');
  const [days,setDays]=useState('7');
  const [error,setError]=useState('');
  const [notice,setNotice]=useState('');
  const [loading,setLoading]=useState(true);
  const [loadError,setLoadError]=useState('');
  const [sending,setSending]=useState(false);
  const sendingRef=useRef(false);
  const [activity,setActivity]=useState<Record<string,string[]>>({});
  const base=`/api/organizations/${organizationId}/shares`;
  const load=useCallback(async () => {
    try {
      const response=await fetch(base,{headers:{Authorization:`Bearer ${await getToken()}`}});
      if (!response.ok) throw new Error();
      setShares(await response.json()); setLoadError('');
    } catch { setLoadError('Unable to refresh shared documents.'); }
    finally { setLoading(false); }
  },[base,getToken]);
  useEffect(() => { void load(); const timer=window.setInterval(() => void load(),5000); return () => window.clearInterval(timer); },[load]);
  async function create(event:FormEvent) {
    event.preventDefault(); if(!target || sendingRef.current) return;
    sendingRef.current=true; setSending(true); setError(''); setNotice('');
    try {
      const response=await fetch(base,{method:'POST',headers:{Authorization:`Bearer ${await getToken()}`,'Content-Type':'application/json'},
        body:JSON.stringify({fileId:target.fileId,versionId:target.versionId,email,expiresAt:new Date(Date.now()+Number(days)*86400000).toISOString()})});
      if(response.status===429) { setError('Too many invitations. Please wait and try again.'); return; }
      if(!response.ok) throw new Error();
      setEmail(''); close(); setNotice('Invitation queued for delivery.'); await load();
    } catch { setError('Unable to send the invitation. Check the address, permissions and file status.'); }
    finally { sendingRef.current=false; setSending(false); }
  }
  async function revoke(id:string) {
    try {
      const response=await fetch(`${base}/${id}`,{method:'DELETE',headers:{Authorization:`Bearer ${await getToken()}`}});
      if(!response.ok) throw new Error();
      setNotice('Share revoked.'); await load();
    } catch { setError('Unable to revoke this share.'); }
  }
  async function showActivity(id:string) {
    try {
      const response=await fetch(`${base}/${id}/activity`,{headers:{Authorization:`Bearer ${await getToken()}`}});
      if(!response.ok) throw new Error();
      const events:string[]=await response.json();
      setActivity(current=>({...current,[id]:events}));
    } catch { setError('Unable to load download activity.'); }
  }
  async function retry(id:string) {
    try {
      const response=await fetch(`${base}/${id}/retry`,{method:'POST',headers:{Authorization:`Bearer ${await getToken()}`}});
      if(!response.ok) throw new Error();
      setNotice('Delivery retry queued.'); await load();
    } catch { setError('Unable to retry delivery.'); }
  }
  return <section className="shares-panel" aria-labelledby="shares-heading"><SectionHeader id="shares-heading" eyebrow="EXTERNAL ACCESS" title="Shared documents" description="Manage invitations and access." icon="share" />
    {target && <div className="share-dialog" role="dialog" aria-modal="false" aria-labelledby="share-title"><h3 id="share-title">Share {target.name}</h3><p>Only the recipient’s verified email address can access this version.</p>
      <form onSubmit={create}><label>Recipient email<input type="email" maxLength={254} required autoFocus placeholder="name@company.com" value={email} onChange={e=>setEmail(e.target.value)} /></label>
        <label>Expires in<select value={days} onChange={e=>setDays(e.target.value)}><option value="1">1 day</option><option value="7">7 days</option><option value="30">30 days</option></select></label>
        <div className="actions"><button aria-label="Send invitation" disabled={sending}><Icon name="send" /> {sending ? 'Sending…' : 'Send'}</button><button type="button" className="secondary" disabled={sending} onClick={close}>Cancel</button></div></form></div>}
    {loadError && <div className="refresh-error" role="alert"><span>{loadError}</span><button type="button" className="secondary" onClick={() => void load()}>Retry</button></div>}
    {error && <p role="alert" className="error">{error}</p>}{notice && <p role="status">{notice}</p>}
    {loading ? <p role="status">Loading shares…</p> : shares.length===0 ? <p>No shared documents.</p> :
      <ul className="share-list">{shares.map(share => {
        const state=share.revokedAt ? 'Revoked' : Date.parse(share.expiresAt)<=Date.now() ? 'Expired' : 'Active';
        return <li key={share.id}><div className="share-summary"><div><strong>{share.filename}</strong><span className="row-subtitle">{share.email}</span></div><StatusBadge status={state}>{state}</StatusBadge></div>
          <p className="share-meta">{share.downloads} authorized downloads · Expires {new Date(share.expiresAt).toLocaleString()}</p>
          {state==='Active' && share.deliveryStatus!=='SENT' && <p className="share-meta">{share.deliveryStatus==='FAILED' ? 'Delivery failed.' : share.deliveryStatus==='CANCELLED' ? 'Delivery cancelled.' : 'Sending invitation…'}</p>}
          <div className="actions share-actions"><button className="secondary" aria-label="View activity" onClick={()=>void showActivity(share.id)}><Icon name="history" /> Activity</button>
          {state==='Active' && share.deliveryStatus==='FAILED' && <button className="secondary" onClick={()=>void retry(share.id)}>Retry delivery</button>}
          {!share.revokedAt && <button className="secondary" onClick={()=>void revoke(share.id)}>Revoke</button>}</div>
          {activity[share.id] && <ul className="activity-list" aria-label={`Download activity for ${share.filename}`}>{activity[share.id].length ? activity[share.id].map((time,index)=><li key={`${time}-${index}`}>{new Date(time).toLocaleString()} · download authorized</li>) : <li>No downloads yet.</li>}</ul>}</li>;
      })}</ul>}
  </section>;
}
