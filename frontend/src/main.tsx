import { createRoot } from 'react-dom/client'
import './index.css'
import './App.css'
import { AuthProvider } from './auth/AuthProvider'
import App from './App'
import { BrowserRouter } from 'react-router-dom'

createRoot(document.getElementById('root')!).render(
  <BrowserRouter><AuthProvider>
    <App />
  </AuthProvider></BrowserRouter>
)
