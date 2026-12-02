import { apiBaseUrl } from '../config'

type HealthComponent = { status: string }
type Probe = HealthComponent & { components?: Record<string, HealthComponent> }

export type ServiceState = 'up' | 'down' | 'unconfigured' | 'unknown'
export type Services = { api: ServiceState; db: ServiceState; storage: ServiceState }

async function readProbe(group: 'liveness' | 'readiness'): Promise<Probe | null> {
  try {
    const response = await fetch(`${apiBaseUrl}/health/${group}`, {
      headers: { Accept: 'application/json' },
      cache: 'no-store',
      signal: AbortSignal.timeout(12000),
    })
    if (!response.ok && response.status !== 503) return null
    const body = await response.json()
    return typeof body?.status === 'string' ? body : null
  } catch {
    return null
  }
}

function stateOf(status?: string): ServiceState {
  if (status === 'UP') return 'up'
  if (status === 'DOWN' || status === 'OUT_OF_SERVICE') return 'down'
  return 'unknown'
}

export async function checkServices(): Promise<Services> {
  const [live, ready] = await Promise.all([readProbe('liveness'), readProbe('readiness')])
  const storage = ready?.components?.objectStorage?.status
  return {
    api: live ? stateOf(live.status) : 'down',
    db: stateOf(ready?.components?.db?.status),
    storage: storage === 'OUT_OF_SERVICE' ? 'unconfigured' : stateOf(storage),
  }
}
