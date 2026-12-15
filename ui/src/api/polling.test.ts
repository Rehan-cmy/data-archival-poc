import { pollInterval } from './polling'

describe('pollInterval', () => {
  it('starts at 3 s and caps at 15 s', () => {
    expect(pollInterval(0)).toBe(3000)
    expect(pollInterval(1)).toBe(6000)
    expect(pollInterval(2)).toBe(12000)
    expect(pollInterval(3)).toBe(15000)
    expect(pollInterval(50)).toBe(15000)
  })
})
