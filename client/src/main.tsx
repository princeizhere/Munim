// First, before any module reads browser storage: move the old 'vyapaar:' keys to 'munim:'.
import './lib/storageRename'
import { createRoot } from 'react-dom/client'
import './assets/fonts/inter.css'
import './index.css'
import App from './App.tsx'
import { installTouchTooltips } from './lib/touchTooltips'
import { installWheelNumbers } from './lib/wheelNumbers'

installTouchTooltips()
installWheelNumbers()

createRoot(document.getElementById('root')!).render(<App />)
