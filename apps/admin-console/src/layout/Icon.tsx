const paths = {
  bucket: 'M4 7c0-1.9 3.6-3.5 8-3.5s8 1.6 8 3.5-3.6 3.5-8 3.5S4 8.9 4 7Zm0 0 1.9 11.1c.3 1.6 2.9 2.9 6.1 2.9s5.8-1.3 6.1-2.9L20 7',
  folder: 'M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7Z',
  file: 'M6 3h8l4 4v13a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1Zm7 0v5h5M8.5 13h7m-7 3.5h5',
  activity: 'M2.5 12h4l3-7 4.3 14 3.1-8.5 2 1.5h2.6',
  search: 'M16.7 16.7 21 21M18.2 10.7a7.5 7.5 0 1 1-15 0 7.5 7.5 0 0 1 15 0Z',
  chevronRight: 'm9 5.5 6.5 6.5L9 18.5',
  chevronDown: 'm5.5 9 6.5 6.5L18.5 9',
  plus: 'M12 5v14M5 12h14',
  layers: 'm2.8 8.5 9.2-5 9.2 5-9.2 5-9.2-5Zm0 4.5 9.2 5 9.2-5m-18.4 4.5 9.2 5 9.2-5',
  clock: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0Zm-9-5v5l3.5 2',
  check: 'm4.5 12.5 4.7 4.7L19.5 7',
  arrowLeft: 'm10 5-7 7 7 7M3 12h18',
  arrowRight: 'm14 5 7 7-7 7M3 12h18',
  filter: 'M3.5 5h17M6.5 12h11m-8 7h5',
  copy: 'M8 8V5a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2h-3M5 8h9a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-9a2 2 0 0 1 2-2Z',
  globe: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0ZM3.5 12h17M12 3c2.2 2.2 3.5 5.4 3.5 9s-1.3 6.8-3.5 9c-2.2-2.2-3.5-5.4-3.5-9s1.3-6.8 3.5-9Z',
  download: 'M12 3v12m-5-5 5 5 5-5M4 16v3a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-3',
  link: 'm9 15 6-6m-1.5-2.8 1.4-1.4a4.4 4.4 0 0 1 6.2 6.2l-3.3 3.3a4.4 4.4 0 0 1-6.1.1M10.5 17.8l-1.4 1.4a4.4 4.4 0 0 1-6.2-6.2l3.3-3.3a4.4 4.4 0 0 1 6.1-.1',
  refresh: 'M20 5v5h-5M4 19v-5h5m10.8-4a8 8 0 0 0-13.7-3.5M4.2 14a8 8 0 0 0 13.7 3.5',
  shield: 'M12 2.8c2.4 1.8 5 2.7 8 3v5c0 4.6-2.9 8-8 10.5-5.1-2.5-8-5.9-8-10.5v-5c3-.3 5.6-1.2 8-3Zm-3.5 9.3 2.4 2.4 4.8-5',
  server: 'M5 3.5h14a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-3a2 2 0 0 1 2-2Zm0 10h14a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-3a2 2 0 0 1 2-2Zm2-6.5h1m-1 10h1',
  user: 'M16.4 7.6a4.4 4.4 0 1 1-8.8 0 4.4 4.4 0 1 1 8.8 0ZM4 20c.5-4.2 3.1-6.3 8-6.3s7.5 2.1 8 6.3',
  key: 'M15.5 3a5.5 5.5 0 0 0-5 7.9L3 18.5V21h3.5l1-2.5 2-.5.5-2 3.4-3.3A5.5 5.5 0 1 0 15.5 3Zm1 4h.1',
  chart: 'M4 3v16a1 1 0 0 0 1 1h16M8 15l4-5 3 2 5-7',
  sliders: 'M3 6h5m4 0h9M3 12h11m4 0h3M3 18h3m4 0h11M8 4v4m6 2v4m-8 2v4',
  sidebar: 'M5 4.5h14a2 2 0 0 1 2 2v11a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-11a2 2 0 0 1 2-2ZM9 5v14',
  appearance: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0Zm-9-9v18m0-15 3 1m-3 2 5 1m-5 2h5m-5 3 4-.5',
  logout: 'M9 4H5a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h4m6-13 5 5-5 5m-7-5h12',
  close: 'M6 6l12 12M18 6 6 18',
  alert: 'm10.3 4.9-8 13.7A1.6 1.6 0 0 0 3.7 21h16.6a1.6 1.6 0 0 0 1.4-2.4l-8-13.7a2 2 0 0 0-3.4 0ZM12 9v4.8m0 3.1v.1',
}

export type IconName = keyof typeof paths

export function Icon({ name, size = 20, className }: { name: IconName; size?: number; className?: string }) {
  return (
    <svg className={className} width={size} height={size} viewBox="0 0 24 24" fill="none" aria-hidden="true"
      focusable="false" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round">
      <path d={paths[name]} />
    </svg>
  )
}
