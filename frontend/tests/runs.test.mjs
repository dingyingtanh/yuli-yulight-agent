import test from 'node:test';
import assert from 'node:assert/strict';
import { isRunActive, nextSnapshot } from '../src/runs.ts';

test('an old snapshot cannot reset progress after an out-of-order response', () => {
  const current = { runId: 'one', status: 'SUCCEEDED', lastEventSequence: 4 };
  assert.equal(nextSnapshot(current, { runId: 'one', status: 'RUNNING', lastEventSequence: 3 }), current);
});

test('paused, failed and waiting for reconciliation are not polled as work in progress', () => {
  for (const status of ['PAUSED', 'FAILED', 'NEEDS_RECONCILIATION']) {
    assert.equal(isRunActive(status), false, status);
  }
  assert.equal(isRunActive('PENDING'), true);
  assert.equal(isRunActive('RUNNING'), true);
});
