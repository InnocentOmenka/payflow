import { test } from 'node:test'
import { strict as assert } from 'node:assert'
import { historyForRequest, withoutCitationMarkers } from '../src/assistant/assistant.ts'
import type { ChatTurn } from '../src/assistant/assistant.ts'

const answer = (content: string): ChatTurn => ({ role: 'assistant', content, citations: [] })

test('history keeps only completed question/answer pairs, most recent last', () => {
  const turns: ChatTurn[] = [
    { role: 'user', content: 'q1' }, answer('a1'),
    { role: 'user', content: 'q2 failed' }, // no answer: excluded
    { role: 'user', content: 'q3' }, answer('a3'),
  ]
  assert.deepEqual(historyForRequest(turns), [
    { role: 'user', content: 'q1' }, { role: 'assistant', content: 'a1' },
    { role: 'user', content: 'q3' }, { role: 'assistant', content: 'a3' },
  ])
})

test('history is capped at the six turns the backend accepts and drops citations', () => {
  const turns: ChatTurn[] = []
  for (let i = 1; i <= 5; i++) turns.push({ role: 'user', content: `q${i}` }, { role: 'assistant', content: `a${i}`, citations: [{ id: 'x', title: 'X' }] })
  const history = historyForRequest(turns)
  assert.equal(history.length, 6)
  assert.deepEqual(history[0], { role: 'user', content: 'q3' })
  assert.ok(history.every((turn) => Object.keys(turn).length === 2))
})

test('citation markers are removed from displayed text', () => {
  assert.equal(withoutCitationMarkers('Reviews are manual checks [kb:statuses-2]. Wait [kb:funding-1]'), 'Reviews are manual checks. Wait')
  assert.equal(withoutCitationMarkers('No markers here'), 'No markers here')
})
