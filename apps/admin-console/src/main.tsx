import { createRoot } from 'react-dom/client'
import './style.css'

function Console() {
  return (
    <main className="entry">
      <div className="brand-mark" aria-hidden="true">G</div>
      <h1>Консоль хранилища</h1>
      <p>Администрирование объектов, регионов и политик хранения.</p>
    </main>
  )
}

createRoot(document.getElementById('root')!).render(<Console />)
