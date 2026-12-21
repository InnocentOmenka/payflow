// Pure helpers for the assistant page, kept separate so they can be unit-tested.

export type ChatTurn =
  | { role: 'user'; content: string }
  | { role: 'assistant'; content: string; citations: { id: string; title: string }[] }

/** Most recent completed question/answer pairs, oldest first: the backend accepts up to 6 turns. */
export function historyForRequest(turns: ChatTurn[], maxTurns = 6): { role: 'user' | 'assistant'; content: string }[] {
  const pairs: { role: 'user' | 'assistant'; content: string }[][] = []
  for (let i = 0; i + 1 < turns.length; i++) {
    if (turns[i].role === 'user' && turns[i + 1].role === 'assistant') {
      pairs.push([{ role: 'user', content: turns[i].content }, { role: 'assistant', content: turns[i + 1].content }])
      i++
    }
  }
  return pairs.slice(-Math.floor(maxTurns / 2)).flat()
}

/** Citation markers like "[kb:statuses-2]" are shown as chips instead of raw text. */
export function withoutCitationMarkers(answer: string): string {
  return answer.replace(/\s*\[kb:[a-z0-9-]+\]/g, '').trim()
}
