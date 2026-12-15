export const POLL_MIN_MS = 3_000
export const POLL_MAX_MS = 15_000

/** 3 s while data is changing, backing off (x2 per unchanged poll) up to 15 s. */
export function pollInterval(unchangedPolls: number): number {
  return Math.min(POLL_MAX_MS, POLL_MIN_MS * 2 ** Math.max(0, unchangedPolls))
}
