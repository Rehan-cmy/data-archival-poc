import type { StatusTone } from '@/components/StatusChip'

/**
 * Display text for the tags the API puts on org nodes. The tags themselves are computed by the
 * server; this only maps a server tag to wording. An unknown tag is shown as received, never hidden.
 */
const TAGS: Record<string, { label: string; tone: StatusTone }> = {
  NO_REGION: { label: 'no region', tone: 'warning' },
  NO_TIME_ZONE: { label: 'no time zone', tone: 'warning' },
  INACTIVE: { label: 'inactive', tone: 'neutral' },
}

export function describeTag(tag: string): { label: string; tone: StatusTone } {
  return TAGS[tag] ?? { label: tag, tone: 'neutral' }
}
