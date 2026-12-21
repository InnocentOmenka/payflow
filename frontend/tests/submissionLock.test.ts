import { test } from 'node:test'
import { strict as assert } from 'node:assert'
import { acquireSubmissionLock, releaseSubmissionLock } from '../src/shared/submissionLock.ts'

test('concurrent financial submissions are rejected until the original request settles', () => {
  const lock = { current: false }
  assert.equal(acquireSubmissionLock(lock), true)
  assert.equal(acquireSubmissionLock(lock), false)
  releaseSubmissionLock(lock)
  assert.equal(acquireSubmissionLock(lock), true)
  releaseSubmissionLock(lock)
})
