import { defineStore } from 'pinia'
import { reactive } from 'vue'
import { getSnapshot } from '../views/device/components/deviceInstance/deviceInstanceApi'
import type { DeviceSnapshot } from '../views/device/components/deviceInstance/types'

export const useDeviceSnapshotStore = defineStore('deviceSnapshot', () => {
  const snapshots = reactive<Record<string, DeviceSnapshot | null>>({})
  const updatedAt = reactive<Record<string, number>>({})
  const referenceCounts = new Map<string, number>()
  const timers = new Map<string, ReturnType<typeof setInterval>>()
  const cacheTimers = new Map<string, ReturnType<typeof setTimeout>>()
  const requests = new Map<string, Promise<void>>()
  const CACHE_RETENTION_MS = 60_000

  const snapshotOf = (instanceId: string | number | null | undefined) =>
    instanceId == null ? null : snapshots[String(instanceId)] ?? null

  const updatedAtOf = (instanceId: string | number | null | undefined) =>
    instanceId == null ? null : updatedAt[String(instanceId)] ?? null

  const refresh = async (instanceId: string | number | null | undefined) => {
    if (instanceId == null || String(instanceId).trim() === '') return
    const key = String(instanceId)
    const existing = requests.get(key)
    if (existing) return existing

    const request = getSnapshot(key)
      .then(data => {
        if (data?.success) {
          snapshots[key] = data.data || null
          updatedAt[key] = Date.now()
        }
      })
      .catch(() => {
        // Keep the last known snapshot when a transient poll fails.
      })
      .finally(() => {
        requests.delete(key)
      })
    requests.set(key, request)
    return request
  }

  const acquire = (instanceId: string | number | null | undefined) => {
    if (instanceId == null || String(instanceId).trim() === '') return () => {}
    const key = String(instanceId)
    const cacheTimer = cacheTimers.get(key)
    if (cacheTimer) clearTimeout(cacheTimer)
    cacheTimers.delete(key)
    const count = referenceCounts.get(key) || 0
    referenceCounts.set(key, count + 1)
    if (count === 0) {
      void refresh(key)
      timers.set(key, setInterval(() => void refresh(key), 1000))
    }

    let released = false
    return () => {
      if (released) return
      released = true
      const current = referenceCounts.get(key) || 0
      if (current > 1) {
        referenceCounts.set(key, current - 1)
        return
      }
      referenceCounts.delete(key)
      const timer = timers.get(key)
      if (timer) clearInterval(timer)
      timers.delete(key)
      cacheTimers.set(key, setTimeout(() => {
        if (referenceCounts.has(key)) return
        delete snapshots[key]
        delete updatedAt[key]
        cacheTimers.delete(key)
      }, CACHE_RETENTION_MS))
    }
  }

  return { snapshotOf, updatedAtOf, acquire, refresh }
})
