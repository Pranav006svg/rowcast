import type { Metadata, Viewport } from 'next'
import type { ReactNode } from 'react'
import '@fontsource-variable/overpass/wght.css'
import '@fontsource-variable/overpass-mono/wght.css'
import { ADDRESS } from '../lib/place.ts'
import './tokens.css'
import './site.css'

const title = 'Rowcast: a SQL database I built from scratch in Java'
const description = 'Type your own SQL and watch the database work: every row, page and index search, live in your browser. By Pranav Kumar M P.'

// WhatsApp and LinkedIn show these, with the picture in opengraph-image.png.
export const metadata: Metadata = {
  metadataBase: new URL(new URL(ADDRESS).origin), // Next adds /rowcast to the picture by itself.
  title,
  description,
  authors: [{ name: 'Pranav Kumar M P' }],
  alternates: { canonical: ADDRESS },
  openGraph: { title, description, url: ADDRESS, siteName: 'Rowcast', type: 'website', locale: 'en_IN' },
  twitter: { card: 'summary_large_image', title, description },
}

export const viewport: Viewport = {
  themeColor: [
    { media: '(prefers-color-scheme: light)', color: '#ffffff' },
    { media: '(prefers-color-scheme: dark)', color: '#12303a' },
  ],
}

export default function Layout({ children }: { children: ReactNode }) {
  return (
    <html lang="en">
      <body>{children}</body>
    </html>
  )
}
