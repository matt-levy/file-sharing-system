import type { ReactNode, SVGProps } from 'react';

type Name = 'folder' | 'upload' | 'download' | 'share' | 'trash' | 'history' | 'send' | 'chevron' | 'grip' | 'file' | 'search' | 'people' | 'shield' | 'arrow' | 'plus' | 'check' | 'star';

const paths: Record<Name, ReactNode> = {
  folder: <path d="M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z" />,
  upload: <><path d="M12 16V4m-4 4 4-4 4 4" /><path d="M4 16v3a1 1 0 0 0 1 1h14a1 1 0 0 0 1-1v-3" /></>,
  download: <><path d="M12 4v12m-4-4 4 4 4-4" /><path d="M4 17v2a1 1 0 0 0 1 1h14a1 1 0 0 0 1-1v-2" /></>,
  share: <><circle cx="18" cy="5" r="2.5" /><circle cx="6" cy="12" r="2.5" /><circle cx="18" cy="19" r="2.5" /><path d="m8.2 10.8 7.6-4.6M8.2 13.2l7.6 4.6" /></>,
  trash: <><path d="M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13M10 11v5m4-5v5" /></>,
  history: <><path d="M4 5v5h5" /><path d="M5 10a8 8 0 1 1 1 7M12 7v5l3 2" /></>,
  send: <><path d="M21 3 10 14" /><path d="m21 3-7 18-4-7-7-4z" /></>,
  chevron: <path d="m9 6 6 6-6 6" />,
  grip: <><circle cx="9" cy="5" r=".7" /><circle cx="15" cy="5" r=".7" /><circle cx="9" cy="12" r=".7" /><circle cx="15" cy="12" r=".7" /><circle cx="9" cy="19" r=".7" /><circle cx="15" cy="19" r=".7" /></>,
  file: <><path d="M6 3h8l4 4v14H6z" /><path d="M14 3v5h4M9 13h6m-6 4h6" /></>,
  search: <><circle cx="11" cy="11" r="7" /><path d="m16 16 4 4" /></>,
  people: <><circle cx="9" cy="8" r="3" /><path d="M3 20v-2a6 6 0 0 1 12 0v2M16 5a3 3 0 0 1 0 6m2 3a5 5 0 0 1 3 5v1" /></>,
  shield: <><path d="m12 3 8 3v5c0 5-3 8-8 10-5-2-8-5-8-10V6z" /><path d="m9 12 2 2 4-4" /></>,
  arrow: <path d="M5 12h14m-5-5 5 5-5 5" />,
  plus: <path d="M12 5v14M5 12h14" />,
  check: <path d="m5 12 4 4L19 6" />,
  star: <path d="m12 3 2.75 5.57 6.15.89-4.45 4.34 1.05 6.12L12 17.03l-5.5 2.89 1.05-6.12L3.1 9.46l6.15-.89z" />,
};

export function Icon({ name, ...props }: SVGProps<SVGSVGElement> & { name: Name }) {
  return <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" {...props}>{paths[name]}</svg>;
}
