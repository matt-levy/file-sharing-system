import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { createRoot } from 'react-dom/client';
import Keycloak from 'keycloak-js';
import './styles.scss';
import { FilesPanel } from './FilesPanel';
import { Icon } from './Icon';
import { SectionHeader } from './SectionHeader';

const identity = new Keycloak({ url: import.meta.env.VITE_OIDC_URL || 'http://localhost:8180', realm: import.meta.env.VITE_OIDC_REALM || 'filesharing', clientId: import.meta.env.VITE_OIDC_CLIENT_ID || 'file-sharing-web' });
const invitationMatch = window.location.hash.match(/^#invite=([A-Za-z0-9_-]{43})$/);
const shareMatch = window.location.hash.match(/^#share=([A-Za-z0-9_-]{43})$/);
if (invitationMatch) {
  sessionStorage.setItem('pending-invitation', invitationMatch[1]);
  history.replaceState(null, '', window.location.pathname + window.location.search);
}
if (shareMatch) {
  sessionStorage.setItem('pending-share', shareMatch[1]);
  history.replaceState(null, '', window.location.pathname + window.location.search);
}
const initialization = identity.init({ onLoad: 'check-sso', pkceMethod: 'S256', checkLoginIframe: false });
type Organization = { id: string; name: string; role: string };
type Member = { userId: string; role: 'OWNER' | 'ADMINISTRATOR' | 'MEMBER'; displayName: string | null; email: string | null };
type Invitation = { id: string; email: string; role: Member['role']; expiresAt: string; revokedAt: string | null; acceptedAt: string | null; deliveryStatus: string };

async function request(path: string, options: RequestInit = {}) {
  await identity.updateToken(30);
  const response = await fetch(path, { ...options, headers: { ...options.headers, Authorization: `Bearer ${identity.token}` } });
  if (!response.ok) throw new Error('Request failed');
  if (response.status === 204) return undefined;
  return response.json();
}

async function accessToken(): Promise<string> {
  await identity.updateToken(30);
  if (!identity.token) throw new Error('Not signed in');
  return identity.token;
}

function App() {
  const [ready, setReady] = useState(false);
  const [signedIn, setSignedIn] = useState(false);
  const [organizations, setOrganizations] = useState<Organization[]>([]);
  const [name, setName] = useState('');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [selected, setSelected] = useState<Organization | null>(null);
  const [path, setPath] = useState(window.location.pathname);
  const [members, setMembers] = useState<Member[]>([]);
  const [memberLoading, setMemberLoading] = useState(false);
  const memberRequest = useRef(0);
  const [inviteEmail, setInviteEmail] = useState('');
  const [inviteRole, setInviteRole] = useState<'MEMBER' | 'ADMINISTRATOR'>('MEMBER');
  const [invitations, setInvitations] = useState<Invitation[]>([]);
  const [pendingInvite, setPendingInvite] = useState(() => sessionStorage.getItem('pending-invitation'));
  const [pendingShare, setPendingShare] = useState(() => sessionStorage.getItem('pending-share'));
  const [notice, setNotice] = useState('');
  const route = path.match(/^\/organizations\/([0-9a-f-]+)\/(files|members)\/?$/i);
  const organizationId = route?.[1];
  const activeTab = route?.[2];

  function navigate(next: string) {
    memberRequest.current++;
    if (!next.startsWith(`/organizations/${selected?.id}/`)) setSelected(null);
    history.pushState(null, '', next);
    setPath(next);
    window.scrollTo(0, 0);
  }

  useEffect(() => {
    const onPopState = () => { memberRequest.current++; setSelected(null); setPath(window.location.pathname); };
    window.addEventListener('popstate', onPopState);
    return () => window.removeEventListener('popstate', onPopState);
  }, []);

  useEffect(() => {
    initialization.then((authenticated) => { setSignedIn(authenticated); setReady(true); })
      .catch(() => { setError('Unable to connect to the identity service.'); setReady(true); });
  }, []);

  const load = useCallback(async () => {
    setLoading(true); setError('');
    try { setOrganizations(await request('/api/organizations')); }
    catch { setError('Unable to load organizations.'); }
    finally { setLoading(false); }
  }, []);
  useEffect(() => { if (signedIn) void load(); }, [signedIn, load]);

  async function createOrganization(event: FormEvent) {
    event.preventDefault(); setLoading(true); setError('');
    try {
      await request('/api/organizations', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ name }) });
      setName(''); await load();
    } catch { setError('Unable to create the organization.'); }
    finally { setLoading(false); }
  }

  async function openMembers(org: Organization) {
    const sequence = ++memberRequest.current;
    setSelected(org); setMembers([]); setMemberLoading(true); setError('');
    try {
      const nextMembers = await request(`/api/organizations/${org.id}/members`);
      const nextInvitations = org.role === 'OWNER' || org.role === 'ADMINISTRATOR' ? await request(`/api/organizations/${org.id}/invitations`) : [];
      if (sequence === memberRequest.current) { setMembers(nextMembers); setInvitations(nextInvitations); }
    }
    catch { if (sequence === memberRequest.current) setError('Unable to load members.'); }
    finally { if (sequence === memberRequest.current) setMemberLoading(false); }
  }

  useEffect(() => {
    const org = organizations.find(item => item.id === organizationId);
    if (!org) { setSelected(null); return; }
    setSelected(org);
    if (activeTab === 'members') void openMembers(org);
  // Organization data is reloaded on sign-in and changes; navigation selects from that authorized list.
  }, [organizationId, activeTab, organizations]);

  useEffect(() => {
    if (!selected || activeTab !== 'members' || !['OWNER','ADMINISTRATOR'].includes(selected.role)) return;
    let active = true;
    const timer = window.setInterval(() => { void request(`/api/organizations/${selected.id}/invitations`).then(data => { if (active) setInvitations(data); }).catch(() => {}); }, 5000);
    return () => { active = false; window.clearInterval(timer); };
  }, [selected, activeTab]);

  async function invite(event: FormEvent) {
    event.preventDefault(); if (!selected) return;
    setMemberLoading(true); setError(''); setNotice('');
    try {
      await request(`/api/organizations/${selected.id}/invitations`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ email: inviteEmail, role: selected.role === 'OWNER' ? inviteRole : 'MEMBER' }) });
      setInviteEmail(''); await openMembers(selected); setNotice('Invitation queued for delivery.');
    } catch { setError('Unable to send the invitation.'); }
    finally { setMemberLoading(false); }
  }

  async function revokeInvitation(invitation: Invitation) {
    if (!selected) return;
    try { await request(`/api/organizations/${selected.id}/invitations/${invitation.id}`, { method: 'DELETE' }); await openMembers(selected); }
    catch { setError('Unable to revoke the invitation.'); }
  }

  async function retryInvitation(invitation: Invitation) {
    if (!selected) return;
    try { await request(`/api/organizations/${selected.id}/invitations/${invitation.id}/retry`, {method:'POST'}); await openMembers(selected); setNotice('Delivery retry queued.'); }
    catch { setError('Unable to retry delivery.'); }
  }

  async function acceptInvitation() {
    if (!pendingInvite) return;
    setLoading(true); setError('');
    try {
      await request('/api/invitations/accept', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ token: pendingInvite }) });
      sessionStorage.removeItem('pending-invitation'); setPendingInvite(null); await load(); setNotice('Invitation accepted.');
    } catch { setError('Unable to accept this invitation. Sign in with its verified email address and check that it has not expired or been revoked.'); }
    finally { setLoading(false); }
  }

  async function downloadShared() {
    if (!pendingShare) return;
    setLoading(true); setError('');
    try {
      const response = await fetch('/api/shared-files/download', { method:'POST', headers: { Authorization:`Bearer ${await accessToken()}`, 'Content-Type':'application/json' }, body:JSON.stringify({token:pendingShare}) });
      if (!response.ok) throw new Error();
      const url=URL.createObjectURL(await response.blob());
      const link=document.createElement('a'); link.href=url;
      link.download=response.headers.get('content-type')?.includes('pdf') ? 'shared-document.pdf' : 'shared-document.png';
      link.click(); URL.revokeObjectURL(url);
      setNotice('Download started.');
    } catch { setError('Unable to access this document. Sign in with the verified email address that received the invitation, and check that the share is still active.'); }
    finally { setLoading(false); }
  }

  async function updateMember(member: Member, role: Member['role'] | null) {
    if (!selected) return;
    setMemberLoading(true); setError('');
    try {
      const path = `/api/organizations/${selected.id}/members/${member.userId}`;
      await request(role ? `${path}/role` : path, role
        ? { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ role }) }
        : { method: 'DELETE' });
      await openMembers(selected);
    } catch { setError('Unable to update this membership. The organization must retain an owner.'); }
    finally { setMemberLoading(false); }
  }

  return <div className="app"><header className="site-header"><div className="header-inner"><a className="brand" href="/"><span className="brand-mark"><Icon name="folder" /></span><span className="brand-name">File Sharing <small>WORKSPACE</small></span></a>{signedIn && <button className="secondary sign-out" onClick={() => void identity.logout({ redirectUri: window.location.origin })}>Sign out <Icon name="arrow" /></button>}</div></header>
    <main className={selected ? 'workspace-main' : undefined}>{selected && <button className="back-link" onClick={() => navigate('/')}>← All organizations</button>}<div className="page-intro"><div><div className="eyebrow"><span className="eyebrow-dot" /> YOUR WORKSPACE</div><h1>{signedIn ? selected?.name || 'Your organizations' : 'A place for your team’s work'}</h1><p>{selected ? 'Your organization’s files and people, in one place.' : signedIn ? 'Manage your teams and keep your files moving.' : 'A simple place to organize and share files with your team.'}</p></div>{signedIn && <div className="intro-badge"><Icon name="shield" /> Private by design</div>}</div>
      {!ready && <p role="status">Connecting…</p>}
      {error && <p className="error" role="alert">{error}</p>}
      {notice && <p role="status">{notice}</p>}
      {signedIn && pendingInvite && <section><h2>Organization invitation</h2><p>Accept using the verified email address that received the invitation.</p><button disabled={loading} onClick={() => void acceptInvitation()}>Accept invitation</button></section>}
      {signedIn && pendingShare && <section><h2>Shared document</h2><p>Sign in with the verified email address that received the invitation to download this document.</p><button disabled={loading} onClick={() => void downloadShared()}>Download shared document</button><button className="secondary" onClick={() => { sessionStorage.removeItem('pending-share'); setPendingShare(null); }}>Close</button></section>}
      {ready && !signedIn && !error && <section className="welcome-card"><div className="welcome-icon"><Icon name="shield" /></div><div><h2>Welcome to your workspace</h2><p>Sign in to access your organization, or create an account to get started.</p><div className="actions"><button onClick={() => void identity.login()}>Sign in <Icon name="arrow" /></button><button className="secondary" onClick={() => void identity.register()}>Create account</button></div></div></section>}
      {signedIn && !organizationId && <div className="home-grid"><section className="organization-panel" aria-labelledby="org-list"><SectionHeader id="org-list" eyebrow="WORKSPACES" title="Organizations" description="Select an organization to see its members and files." icon="folder" />
        {loading && <p role="status">Loading…</p>}{!loading && organizations.length === 0 && <p>No organizations yet. Create one to get started.</p>}
        {organizations.length > 0 && <ul className="organizations org-list">{organizations.map(org => <li key={org.id}><div className="row-identity"><span className="avatar org-avatar">{org.name.trim().charAt(0).toUpperCase()}</span><div><strong>{org.name}</strong><span className="row-subtitle">{org.role.toLowerCase()}</span></div></div><button className="secondary" aria-label="Open organization" onClick={() => navigate(`/organizations/${org.id}/files`)}>Open <Icon name="arrow" /></button></li>)}</ul>}
        </section><section className="create-org-panel" aria-labelledby="create-org-heading"><SectionHeader id="create-org-heading" title="Create an organization" description="Bring your team and files together." icon="plus" /><form className="create-org" onSubmit={createOrganization}><label htmlFor="org-name">Organization name</label><input id="org-name" value={name} onChange={event => setName(event.target.value)} maxLength={200} placeholder="e.g. Acme Studio" required /><button aria-label="Create organization" disabled={loading || !name.trim()}><Icon name="plus" /> Create</button></form></section></div>}
      {signedIn && organizationId && !loading && !selected && <section><h2>Organization unavailable</h2><p>You may not have access to this organization.</p><button className="secondary" onClick={() => navigate('/')}>Back to organizations</button></section>}
      {selected && <nav className="workspace-nav" aria-label="Organization navigation"><div className="workspace-tabs"><a href={`/organizations/${selected.id}/files`} aria-current={activeTab === 'files' ? 'page' : undefined} onClick={event => { event.preventDefault(); navigate(`/organizations/${selected.id}/files`); }}><Icon name="folder" /> Files</a><a href={`/organizations/${selected.id}/members`} aria-current={activeTab === 'members' ? 'page' : undefined} onClick={event => { event.preventDefault(); navigate(`/organizations/${selected.id}/members`); }}><Icon name="people" /> Members</a></div></nav>}
      {selected && activeTab === 'members' && <section className="members-panel" aria-labelledby="members-heading"><SectionHeader id="members-heading" eyebrow="YOUR TEAM" title={`Members of ${selected.name}`} description="Manage the people who have access to this organization." icon="people" />
        {memberLoading && <p role="status">Loading members…</p>}
        {!memberLoading && members.length === 0 && <p>No members available.</p>}
        <ul className="organizations">{members.map(member => <li key={member.userId}><div className="row-identity"><span className="avatar">{(member.displayName || member.email || 'M').charAt(0).toUpperCase()}</span><div><strong>{member.displayName || member.email || 'Organization member'}</strong>{member.displayName && member.email && <span className="row-subtitle">{member.email}</span>}</div></div><span className="row-actions">
          {selected.role === 'OWNER' ? <select aria-label={`Role for ${member.displayName || member.email || 'member'}`} value={member.role} disabled={memberLoading} onChange={event => void updateMember(member, event.target.value as Member['role'])}><option value="OWNER">Owner</option><option value="ADMINISTRATOR">Administrator</option><option value="MEMBER">Member</option></select> : member.role.toLowerCase()}
          {(selected.role === 'OWNER' || (selected.role === 'ADMINISTRATOR' && member.role === 'MEMBER')) && <button className="secondary" disabled={memberLoading} onClick={() => void updateMember(member, null)} aria-label={`Remove ${member.displayName || member.email || 'member'}`}>Remove</button>}
        </span></li>)}</ul>
        {selected.role === 'OWNER' && <p className="helper-note"><Icon name="shield" /> Each organization needs at least one owner. Add another owner before changing the last owner’s role.</p>}
        {(selected.role === 'OWNER' || selected.role === 'ADMINISTRATOR') && <div className="invitation-panel"><h3>Invitations</h3><p>Invite someone by email.</p><form onSubmit={invite}><label htmlFor="invite-email">Email address</label><div className="actions"><input id="invite-email" type="email" maxLength={254} required placeholder="name@company.com" value={inviteEmail} onChange={event => setInviteEmail(event.target.value)} />{selected.role === 'OWNER' && <select aria-label="Invitation role" value={inviteRole} onChange={event => setInviteRole(event.target.value as 'MEMBER' | 'ADMINISTRATOR')}><option value="MEMBER">Member</option><option value="ADMINISTRATOR">Administrator</option></select>}<button aria-label="Send invitation" disabled={memberLoading}><Icon name="send" /> Send</button></div></form><ul className="organizations invitation-list">{invitations.map(invitation => <li key={invitation.id}><span>{invitation.email}</span><span className="row-actions">{invitation.acceptedAt ? 'Accepted' : invitation.revokedAt ? 'Revoked' : new Date(invitation.expiresAt).getTime() <= Date.now() ? 'Expired' : invitation.deliveryStatus==='FAILED' ? 'Delivery failed' : invitation.deliveryStatus==='PENDING' || invitation.deliveryStatus==='SENDING' ? 'Sending' : 'Pending'} {!invitation.acceptedAt && !invitation.revokedAt && new Date(invitation.expiresAt).getTime()>Date.now() && invitation.deliveryStatus==='FAILED' && <button className="secondary" onClick={() => void retryInvitation(invitation)}>Retry delivery</button>} {!invitation.acceptedAt && !invitation.revokedAt && <button className="secondary" onClick={() => void revokeInvitation(invitation)}>Revoke</button>}</span></li>)}</ul></div>}
      </section>}
      {selected && activeTab === 'files' && import.meta.env.VITE_ENABLE_EXPERIMENTAL_FILES === 'true' && <FilesPanel key={selected.id} organizationId={selected.id} getToken={accessToken} />}
    </main></div>;
}

createRoot(document.getElementById('root')!).render(<App />);
