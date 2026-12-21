import { createContext } from 'react'

export interface AuthContextValue {
  authenticated: boolean
  initialized: boolean
  sessionExpired: boolean
  login: () => Promise<void>
  register: () => Promise<void>
  logout: () => Promise<void>
}

export const AuthContext = createContext<AuthContextValue | null>(null)
