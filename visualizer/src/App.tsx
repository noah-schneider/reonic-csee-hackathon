import { useState } from 'react'
import { Box, ClipboardCheck } from 'lucide-react'
import ChecklistApp from './ChecklistApp'
import ReconstructionWorkspace from './components/reconstruction/ReconstructionWorkspace'
import reonicWordmark from '../../docs/brand/reonic-wordmark.svg'
import './reconstruction.css'

export default function App() {
  const [tab, setTab] = useState<'reconstruction' | 'checklist'>('reconstruction')
  return (
    <div className="app-shell">
      <header className="app-header">
        <a className="app-brand" href="#" aria-label="Reonic – Startseite" onClick={(event) => { event.preventDefault(); setTab('reconstruction') }}>
          <img src={reonicWordmark} alt="Reonic" className="brand-wordmark" />
          <span className="brand-divider" />
          <span className="brand-product">Site visit copilot</span>
        </a>
        <nav className="app-tabs" aria-label="Arbeitsbereiche">
          <button type="button" className={tab === 'reconstruction' ? 'active' : ''} aria-current={tab === 'reconstruction' ? 'page' : undefined} onClick={() => setTab('reconstruction')}><Box size={16} />3D-Rekonstruktion</button>
          <button type="button" className={tab === 'checklist' ? 'active' : ''} aria-current={tab === 'checklist' ? 'page' : undefined} onClick={() => setTab('checklist')}><ClipboardCheck size={16} />Checkliste</button>
        </nav>
        <span className="local-badge"><span />Lokal</span>
      </header>
      {tab === 'reconstruction' ? <ReconstructionWorkspace /> : <div className="checklist-workspace"><ChecklistApp /></div>}
    </div>
  )
}
