import React, { createContext, useCallback, useContext, useEffect, useState } from 'react'
import { api, setAccessToken, setOnAuthExpired } from '@/lib/api'
import type { UserProfile } from '@/types/pcwatch'

interface AuthContextValue {
  user: UserProfile | null
  initializing: boolean
  sessionExpired: boolean
  login: (username: string, password: string, totpCode?: string) => Promise<void>
  logout: () => Promise<void>
  hasPermission: (perm: string) => boolean
}

const AuthContext = createContext<AuthContextValue | null>(null)

export function AuthProvider({ children }: { children: React.ReactNode }) {
  const [user, setUser] = useState<UserProfile | null>(null)
  const [initializing, setInitializing] = useState(true)
  const [sessionExpired, setSessionExpired] = useState(false)

  useEffect(() => {
    setOnAuthExpired(() => {
      setAccessToken(null)
      setUser(null)
      setSessionExpired(true)
    })
    return () => setOnAuthExpired(null)
  }, [])

  useEffect(() => {
    let active = true
    ;(async () => {
      try {
        const token = await api.refresh()
        if (!active) return
        if (token) {
          const profile = await api.me()
          if (active) setUser(profile)
        }
      } catch {
        setAccessToken(null)
      } finally {
        if (active) setInitializing(false)
      }
    })()
    return () => {
      active = false
    }
  }, [])

  const login = useCallback(async (username: string, password: string, totpCode?: string) => {
    const res = await api.login(username, password, totpCode)
    setAccessToken(res.accessToken)
    setSessionExpired(false)
    setUser(res.user)
  }, [])

  const logout = useCallback(async () => {
    try {
      await api.logout()
    } catch {
      // clear local state even if backend cookie already expired
    } finally {
      setAccessToken(null)
      setUser(null)
    }
  }, [])

  const hasPermission = useCallback(
    (perm: string) => {
      const normalized = perm.replace(/^PERM_/, '')
      return Boolean(
        user?.permissions?.some((p) => p === perm || p === normalized || `PERM_${p}` === perm),
      )
    },
    [user],
  )

  return (
    <AuthContext.Provider value={{ user, initializing, sessionExpired, login, logout, hasPermission }}>
      {children}
    </AuthContext.Provider>
  )
}

export function useAuth() {
  const ctx = useContext(AuthContext)
  if (!ctx) throw new Error('useAuth must be used within AuthProvider')
  return ctx
}
