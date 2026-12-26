import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import { test, before, after, beforeEach } from 'node:test';
import { initializeTestEnvironment, assertFails, assertSucceeds } from '@firebase/rules-unit-testing';
import { arrayRemove, arrayUnion, doc, collection, disableNetwork, enableNetwork, getDoc, getDocFromCache, getDocs, setDoc, updateDoc, deleteDoc, serverTimestamp, writeBatch, Timestamp } from 'firebase/firestore';

let env;
const path = 'households/family';
before(async () => {
  env = await initializeTestEnvironment({ projectId: 'demo-kinderalltag', firestore: {
    rules: readFileSync(new URL('../firestore.rules', import.meta.url), 'utf8'), host: '127.0.0.1', port: 8080,
  }});
});
after(async () => { await env?.cleanup(); });
beforeEach(async () => {
  await env.clearFirestore();
  await env.withSecurityRulesDisabled(async context => {
    const db = context.firestore();
    await setDoc(doc(db, `${path}/members/parent-a`), { name: 'Joel' });
    await setDoc(doc(db, `${path}/members/parent-b`), { name: 'Mama' });
    await setDoc(doc(db, `${path}/children/johann`), { name: 'Johann' });
  });
});
const dbFor = uid => env.authenticatedContext(uid).firestore();
const revision = uid => ({ taskId: 'task-1', childId: 'johann', title: 'Testaufgabe', notes: '',
  frequency: 'DAILY', weekdays: [], times: ['08:00'], start: '2026-11-16', end: null,
  effective: '2026-11-16', active: true, authorId: uid, createdAt: serverTimestamp() });
const event = (uid, extra = {}) => ({ occurrenceId: 'task_revision_2026-11-16_28800', date: '2026-11-16',
  kind: 'COMPLETE', authorId: uid, authorName: uid, clientMillis: Date.now(), createdAt: serverTimestamp(), targetId: null, ...extra });

test('both parents can share data; unauthenticated and unrelated accounts cannot', async () => {
  for (const uid of ['parent-a', 'parent-b']) await assertSucceeds(getDocs(collection(dbFor(uid), `${path}/children`)));
  await assertFails(getDocs(collection(dbFor('stranger'), `${path}/children`)));
  await assertFails(getDocs(collection(env.unauthenticatedContext().firestore(), `${path}/events`)));
  await assertFails(getDocs(collection(dbFor('stranger'), `${path}/revisions`)));
});
test('members can read parent names but cannot grant membership', async () => {
  const db = dbFor('parent-a');
  await assertSucceeds(getDoc(doc(db, `${path}/members/parent-a`)));
  await assertSucceeds(getDoc(doc(db, `${path}/members/parent-b`)));
  await assertSucceeds(getDocs(collection(db, `${path}/members`)));
  await assertFails(getDocs(collection(dbFor('stranger'), `${path}/members`)));
  await assertFails(getDoc(doc(dbFor('stranger'), `${path}/members/parent-a`)));
  await assertFails(setDoc(doc(db, `${path}/members/stranger`), { name: 'Stranger' }));
});
test('definitions are validated and immutable', async () => {
  const db = dbFor('parent-a');
  const ref = doc(db, `${path}/revisions/r1`);
  await assertSucceeds(setDoc(ref, revision('parent-a')));
  await assertFails(updateDoc(ref, { title: 'Changed past' }));
  await assertFails(deleteDoc(ref));
  for (const [index, extra] of [{ times: ['25:00'] }, { times: ['08:00', '08:00'] },
      { frequency: 'WEEKDAYS', weekdays: [] }, { authorId: 'parent-b' }, { title: '' }, { childId: 'unknown' }].entries()) {
    await assertFails(setDoc(doc(db, `${path}/revisions/bad-${index}`), { ...revision('parent-a'), ...extra }));
  }
});

test('time arrays retain strict slot boundaries, types, uniqueness and the eight-slot limit', async () => {
  const db = dbFor('parent-a');
  const times = ['00:00', '06:00', '08:00', '10:00', '12:00', '16:00', '18:00', '23:59'];
  for (let count = 1; count <= 8; count++) await assertSucceeds(setDoc(doc(db, `${path}/revisions/slots-${count}`),
    { ...revision('parent-a'), times: times.slice(0, count) }));
  for (const [index, invalid] of [
    [...times, '23:58'], ['08:00', '08:00'], ['08:00,09:00'], ['08:00,09:00', '10:00'],
    ['08:0', '09:000'], ['08:00:01'], ['24:00'], [null], [true], [800], [8.5], [{ value: '08:00' }],
    [...times.slice(0, 7), '24:00'],
  ].entries()) await assertFails(setDoc(doc(db, `${path}/revisions/bad-slots-${index}`),
    { ...revision('parent-a'), times: invalid }));
  // Nested arrays cannot reach Firestore rules: the SDK rejects them synchronously.
  assert.throws(() => setDoc(doc(db, `${path}/revisions/nested-slots`),
    { ...revision('parent-a'), times: [['08:00']] }), { code: 'invalid-argument' });
});
test('either parent can acknowledge and retract while preserving audit records', async () => {
  const a = dbFor('parent-a'), b = dbFor('parent-b');
  await assertSucceeds(setDoc(doc(a, `${path}/events/e1`), event('parent-a')));
  await assertSucceeds(setDoc(doc(b, `${path}/events/e2`), event('parent-b')));
  await assertSucceeds(setDoc(doc(b, `${path}/events/undo`), event('parent-b', { kind: 'RETRACT', targetId: 'e1' })));
  await assertFails(updateDoc(doc(a, `${path}/events/e1`), { authorId: 'parent-b' }));
  await assertFails(deleteDoc(doc(a, `${path}/events/e1`)));
  await assertFails(setDoc(doc(a, `${path}/events/forged`), event('parent-b')));
  await assertFails(setDoc(doc(a, `${path}/events/missing`), event('parent-a', { kind: 'RETRACT', targetId: 'missing' })));
  await assertFails(setDoc(doc(a, `${path}/events/wrong-task`), event('parent-a', { kind: 'RETRACT', targetId: 'e1', occurrenceId: 'other' })));
});
test('household tasks need no child profile and remain restricted to family members', async () => {
  for (const uid of ['parent-a', 'parent-b']) {
    await assertSucceeds(setDoc(doc(dbFor(uid), `${path}/revisions/household-${uid}`),
      { ...revision(uid), taskId: `household-${uid}`, childId: 'haushalt', title: 'Wäsche waschen' }));
  }
  await assertFails(setDoc(doc(dbFor('stranger'), `${path}/revisions/household-stranger`),
    { ...revision('stranger'), childId: 'haushalt' }));
});
test('child names are editable but schema and unrelated paths stay protected', async () => {
  const db = dbFor('parent-a');
  await assertSucceeds(updateDoc(doc(db, `${path}/children/johann`), { name: 'Johann J.' }));
  await assertFails(updateDoc(doc(db, `${path}/children/johann`), { name: '' }));
  await assertFails(setDoc(doc(db, 'households/other/children/johann'), { name: 'Johann' }));
});
test('bear colors are optional for existing profiles and validated for both parents', async () => {
  for (const [index, color] of ['BLUE', 'ROSE', 'GREEN', 'HONEY', 'BROWN', 'PURPLE'].entries()) {
    const db = dbFor(index % 2 === 0 ? 'parent-a' : 'parent-b');
    await assertSucceeds(updateDoc(doc(db, `${path}/children/johann`), { bearColor: color }));
  }
  const db = dbFor('parent-a');
  await assertSucceeds(updateDoc(doc(db, `${path}/children/johann`), { name: 'Johann J.' }));
  await assertFails(updateDoc(doc(db, `${path}/children/johann`), { bearColor: 'INVALID' }));
  await assertFails(updateDoc(doc(db, `${path}/children/johann`), { bearColor: 123 }));
  await assertFails(updateDoc(doc(dbFor('stranger'), `${path}/children/johann`), { bearColor: 'BLUE' }));
});

const appointment = uid => ({
  details: { title: 'Kinderarzt', recipient: 'BOTH_CHILDREN', date: '2027-01-20', startTime: '09:00', endTime: '10:00',
    allDay: false, responsibleParentId: null, location: '', notes: '', reminderMinutes: 30 },
  repeat: 'WEEKS', interval: 2, until: null, cutoff: null, version: 0, fromDate: '2027-01-20', authorId: uid, createdAt: serverTimestamp(),
});
const exception = (uid, extra = {}) => ({ seriesId: 's1', originalDate: '2027-01-20', replacement: null,
  version: 0, seriesVersion: 0, authorId: uid, updatedAt: serverTimestamp(), ...extra });

test('task responsibility accepts either parent and legacy/shared values but rejects unrelated accounts', async () => {
  const db = dbFor('parent-a');
  for (const [index, responsibleParentId] of [null, 'parent-a', 'parent-b'].entries()) {
    await assertSucceeds(setDoc(doc(db, `${path}/revisions/assigned-${index}`), { ...revision('parent-a'), responsibleParentId }));
  }
  await assertFails(setDoc(doc(db, `${path}/revisions/assigned-stranger`), { ...revision('parent-a'), responsibleParentId: 'stranger' }));
});
test('appointments validate recipients, responsibility, times, intervals, reminders and authors', async () => {
  const db = dbFor('parent-a');
  for (const [index, recipient] of ['FERDINAND', 'JOHANN', 'BOTH_CHILDREN', 'HOUSEHOLD'].entries()) {
    const item = appointment('parent-a');
    item.details.recipient = recipient;
    item.details.responsibleParentId = index % 2 === 0 ? 'parent-b' : null;
    await assertSucceeds(setDoc(doc(db, `${path}/appointmentSeries/valid-${index}`), item));
  }
  for (const [index, mutate] of [
    a => { a.details.responsibleParentId = 'stranger'; },
    a => { a.details.recipient = 'UNKNOWN'; },
    a => { a.details.endTime = '08:00'; },
    a => { a.details.startTime = '25:00'; },
    a => { a.interval = 0; },
    a => { a.interval = 1.5; },
    a => { a.repeat = 'UNKNOWN'; },
    a => { a.details.reminderMinutes = -1; },
    a => { a.details.allDay = true; },
    a => { a.authorId = 'parent-b'; },
    a => { a.until = '2026-01-01'; },
  ].entries()) {
    const item = appointment('parent-a'); mutate(item);
    await assertFails(setDoc(doc(db, `${path}/appointmentSeries/invalid-${index}`), item));
  }
  const allDay = appointment('parent-a'); allDay.details.allDay = true; allDay.details.reminderMinutes = 1440;
  await assertSucceeds(setDoc(doc(db, `${path}/appointmentSeries/all-day`), allDay));
  await assertFails(setDoc(doc(dbFor('stranger'), `${path}/appointmentSeries/forbidden`), appointment('stranger')));
  await assertFails(getDocs(collection(dbFor('stranger'), `${path}/appointmentSeries`)));
  await assertFails(getDocs(collection(env.unauthenticatedContext().firestore(), `${path}/appointmentExceptions`)));
});
test('appointment definitions are preserved and future boundaries only shorten with version checks', async () => {
  const db = dbFor('parent-a'), ref = doc(db, `${path}/appointmentSeries/s1`);
  await assertSucceeds(setDoc(ref, appointment('parent-a')));
  await assertFails(updateDoc(ref, { 'details.title': 'Rewrite history' }));
  await assertFails(updateDoc(ref, { cutoff: '2027-02-01', version: 0 }));
  await assertSucceeds(updateDoc(ref, { cutoff: '2027-02-01', version: 1 }));
  await assertFails(updateDoc(ref, { cutoff: null, version: 2 }));
  await assertFails(updateDoc(ref, { cutoff: '2027-03-01', version: 2 }));
  await assertSucceeds(updateDoc(ref, { cutoff: '2027-01-20', version: 2 }));
  await assertFails(deleteDoc(ref));
});
test('single-occurrence changes require valid targets, schema and optimistic versions', async () => {
  const a = dbFor('parent-a'), b = dbFor('parent-b');
  await setDoc(doc(a, `${path}/appointmentSeries/s1`), appointment('parent-a'));
  const ref = doc(a, `${path}/appointmentExceptions/s1_2027-01-20`);
  const changed = appointment('parent-a').details; changed.date = '2027-01-21';
  await assertSucceeds(setDoc(ref, exception('parent-a', { replacement: changed })));
  await assertFails(setDoc(ref, exception('parent-a', { version: 0 })));
  await assertSucceeds(setDoc(doc(b, `${path}/appointmentExceptions/s1_2027-01-20`), exception('parent-b', { version: 1 })));
  await assertFails(setDoc(doc(a, `${path}/appointmentExceptions/wrong-id`), exception('parent-a')));
  await assertFails(setDoc(doc(a, `${path}/appointmentExceptions/missing_2027-01-20`), exception('parent-a', { seriesId: 'missing' })));
  await assertFails(setDoc(doc(a, `${path}/appointmentExceptions/s1_2027-01-01`), exception('parent-a', { originalDate: '2027-01-01' })));
  await assertFails(setDoc(ref, exception('parent-a', { version: 2, seriesVersion: 99 })));
  await assertFails(deleteDoc(ref));
});

test('a rejected replacement cannot partially truncate a series', async () => {
  const db = dbFor('parent-a');
  const original = doc(db, `${path}/appointmentSeries/s1`);
  await setDoc(original, appointment('parent-a'));
  const batch = writeBatch(db);
  batch.update(original, { cutoff: '2027-02-01', version: 1 });
  const invalid = appointment('parent-a'); invalid.details.responsibleParentId = 'stranger';
  batch.set(doc(db, `${path}/appointmentSeries/replacement`), invalid);
  await assertFails(batch.commit());
  assert.equal((await getDoc(original)).data().cutoff, null);
  assert.equal((await getDoc(original)).data().version, 0);
});

test('completion can credit either member while preserving the authenticated author', async () => {
  const db = dbFor('parent-a');
  for (const [index, completedById] of ['parent-a', 'parent-b'].entries()) {
    await assertSucceeds(setDoc(doc(db, `${path}/events/credited-${index}`),
      event('parent-a', { completedById, completedByName: 'Mama' })));
  }
  for (const [index, extra] of [
    { completedById: 'stranger', completedByName: 'Stranger' },
    { completedById: null, completedByName: 'Mama' },
    { completedById: 'parent-b' }, { completedByName: 'Mama' },
    { completedById: 'parent-b', completedByName: '' },
    { completedById: 'parent-b', completedByName: 'Mama', authorId: 'parent-b' },
  ].entries()) {
    await assertFails(setDoc(doc(db, `${path}/events/invalid-credit-${index}`), event('parent-a', extra)));
  }
  await assertFails(setDoc(doc(dbFor('stranger'), `${path}/events/outsider-credit`),
    event('stranger', { completedById: 'parent-b', completedByName: 'Mama' })));
  await assertFails(setDoc(doc(db, `${path}/events/credit-on-retraction`),
    event('parent-a', { kind: 'RETRACT', targetId: 'credited-0', completedById: 'parent-b', completedByName: 'Mama' })));
});

const activity = (uid, item, extra = {}) => ({
  seriesId: 's1', originalDate: item.fromDate, kind: 'ADDED', following: false,
  details: item.details, resultSeriesId: null, authorId: uid, authorName: 'Papa',
  createdAt: serverTimestamp(), ...extra,
});
test('appointment activity is atomic, immutable and restricted to members and the actual author', async () => {
  const db = dbFor('parent-a');
  const item = appointment('parent-a');
  const batch = writeBatch(db);
  batch.set(doc(db, `${path}/appointmentSeries/s1`), item);
  batch.set(doc(db, `${path}/appointmentActivity/added`), activity('parent-a', item));
  await assertSucceeds(batch.commit());
  await assertSucceeds(getDocs(collection(dbFor('parent-b'), `${path}/appointmentActivity`)));
  await assertFails(getDocs(collection(dbFor('stranger'), `${path}/appointmentActivity`)));
  await assertFails(updateDoc(doc(db, `${path}/appointmentActivity/added`), { authorName: 'Other' }));
  await assertFails(deleteDoc(doc(db, `${path}/appointmentActivity/added`)));
  await assertFails(setDoc(doc(db, `${path}/appointmentActivity/orphan`), activity('parent-a', item, { seriesId: 'missing' })));
  for (const [index, extra] of [{ authorId: 'parent-b' }, { kind: 'UNKNOWN' }, { following: 'yes' },
    { createdAt: null }, { details: { ...item.details, title: '' } }, { unexpected: true }].entries()) {
    const invalid = writeBatch(db);
    const id = `invalid-${index}`;
    invalid.set(doc(db, `${path}/appointmentSeries/${id}`), item);
    invalid.set(doc(db, `${path}/appointmentActivity/${id}`), activity('parent-a', item, { seriesId: id, ...extra }));
    await assertFails(invalid.commit());
  }
  await assertFails(setDoc(doc(dbFor('stranger'), `${path}/appointmentActivity/outsider`), activity('stranger', item)));
});
test('single appointment edits and cancellations retain separate activity records', async () => {
  const db = dbFor('parent-a');
  const item = appointment('parent-a');
  await setDoc(doc(db, `${path}/appointmentSeries/s1`), item);
  const edit = writeBatch(db);
  const replacement = { ...item.details, title: 'Changed' };
  edit.set(doc(db, `${path}/appointmentExceptions/s1_2027-01-20`), exception('parent-a', { replacement }));
  edit.set(doc(db, `${path}/appointmentActivity/edit`), activity('parent-a', item, { kind: 'CHANGED', details: replacement }));
  await assertSucceeds(edit.commit());
  const cancel = writeBatch(db);
  cancel.set(doc(db, `${path}/appointmentExceptions/s1_2027-01-20`), exception('parent-a', { version: 1 }));
  cancel.set(doc(db, `${path}/appointmentActivity/cancel`), activity('parent-a', item, { kind: 'CANCELLED' }));
  await assertSucceeds(cancel.commit());
  assert.equal((await getDocs(collection(db, `${path}/appointmentActivity`))).size, 2);
  await assertFails(setDoc(doc(db, `${path}/appointmentActivity/fake`), activity('parent-a', item, { kind: 'CHANGED' })));
});
test('series split and following cancellation record activity in the same batch', async () => {
  const db = dbFor('parent-a');
  const item = appointment('parent-a');
  await setDoc(doc(db, `${path}/appointmentSeries/s1`), item);
  const replacement = { ...item, details: { ...item.details, date: '2027-02-03', title: 'New series' }, fromDate: '2027-02-03' };
  const split = writeBatch(db);
  split.update(doc(db, `${path}/appointmentSeries/s1`), { cutoff: '2027-02-03', version: 1 });
  split.set(doc(db, `${path}/appointmentSeries/s2`), replacement);
  split.set(doc(db, `${path}/appointmentActivity/split`), activity('parent-a', replacement,
    { originalDate: '2027-02-03', kind: 'CHANGED', following: true, resultSeriesId: 's2' }));
  await assertSucceeds(split.commit());
  const cancel = writeBatch(db);
  cancel.update(doc(db, `${path}/appointmentSeries/s1`), { cutoff: '2027-01-27', version: 2 });
  cancel.set(doc(db, `${path}/appointmentActivity/cancel-following`), activity('parent-a', item,
    { originalDate: '2027-01-27', kind: 'CANCELLED', following: true }));
  await assertSucceeds(cancel.commit());
});


const taskSnapshot = () => ({ id: 'source', taskId: 'task-1', childId: 'johann', title: 'Testaufgabe', notes: '',
  frequency: 'DAILY', weekdays: [], times: ['08:00'], start: '2026-11-16', end: null, effective: '2026-11-16',
  active: true, createdMillis: 0, authorId: 'parent-a', responsibleParentId: null, slotOrigins: ['source|28800'] });
const itemOperation = (uid, extra = {}) => ({
  type: 'TASK', itemId: 'task-1', action: 'DELETE', scope: 'ALL', anchorId: 'task-1_source_2026-11-16_28800',
  anchorDate: '2026-11-16', anchorTime: '08:00', sourceId: 'source', title: 'Testaufgabe', actualDate: '2026-11-16',
  actualStartAt: Timestamp.fromMillis(1), replacementStartAt: null, childId: 'johann', recipient: null,
  task: null, appointment: null, restoresId: null, createdAt: serverTimestamp(), authorId: uid, authorName: 'Papa', version: 1, ...extra,
});
const writeOperation = (db, id, operation) => {
  const batch = writeBatch(db);
  batch.set(doc(db, `${path}/itemOperations/${id}`), operation);
  batch.set(doc(db, `${path}/itemControls/${operation.type}_${operation.itemId}`), {
    version: operation.version, operationId: id, authorId: operation.authorId, updatedAt: serverTimestamp(),
  });
  return batch.commit();
};
const seedOperationSource = async db => setDoc(doc(db, `${path}/revisions/source`), revision('parent-a'));

test('recoverable deletion and restore are append-only atomic member operations', async () => {
  const db = dbFor('parent-a');
  await seedOperationSource(db);
  await assertSucceeds(writeOperation(db, 'delete', itemOperation('parent-a')));
  await assertSucceeds(getDocs(collection(dbFor('parent-b'), `${path}/itemOperations`)));
  await assertFails(getDocs(collection(dbFor('stranger'), `${path}/itemOperations`)));
  await assertFails(updateDoc(doc(db, `${path}/itemOperations/delete`), { scope: 'SINGLE' }));
  await assertFails(deleteDoc(doc(db, `${path}/itemOperations/delete`)));
  await assertFails(deleteDoc(doc(db, `${path}/itemControls/TASK_task-1`)));
  await assertSucceeds(writeOperation(dbFor('parent-b'), 'restore', itemOperation('parent-b', {
    action: 'RESTORE', restoresId: 'delete', version: 2,
  })));
  assert.equal((await getDocs(collection(db, `${path}/itemOperations`))).size, 2);
  assert.equal((await getDoc(doc(db, `${path}/revisions/source`))).exists(), true);
});
test('operation writes reject missing paired controls, stale versions and schema or actor forgery', async () => {
  const db = dbFor('parent-a');
  await seedOperationSource(db);
  await assertFails(setDoc(doc(db, `${path}/itemOperations/orphan`), itemOperation('parent-a')));
  await assertFails(setDoc(doc(db, `${path}/itemControls/TASK_task-1`), {
    version: 1, operationId: 'missing', authorId: 'parent-a', updatedAt: serverTimestamp(),
  }));
  await assertSucceeds(writeOperation(db, 'first', itemOperation('parent-a')));
  for (const [index, extra] of [
    { version: 1 }, { version: 3 }, { scope: 'UNKNOWN' }, { sourceId: 'missing' }, { itemId: 'other-task' },
    { authorId: 'parent-b' }, { createdAt: null }, { title: '' }, { unexpected: true },
    { action: 'RESTORE', restoresId: 'missing' }, { action: 'RESTORE', restoresId: 'first', scope: 'SINGLE' },
  ].entries()) {
    await assertFails(writeOperation(db, `invalid-${index}`, itemOperation('parent-a', { version: 2, ...extra })));
    assert.equal((await getDoc(doc(db, `${path}/itemControls/TASK_task-1`))).data().version, 1);
  }
  await assertFails(writeOperation(dbFor('stranger'), 'outsider', itemOperation('stranger', { version: 2 })));
});
test('all-day tasks accept untimed revisions, single edits and confirmation snapshots', async () => {
  const db = dbFor('parent-a');
  await assertSucceeds(setDoc(doc(db, `${path}/revisions/source`), { ...revision('parent-a'), times: [] }));
  const occurrenceId = 'task-1_source_2026-11-16_0';
  const allDay = { ...taskSnapshot(), times: [], slotOrigins: ['source|0'] };
  const draft = { ...allDay, id: 'moved', frequency: 'ONCE' };
  const edit = itemOperation('parent-a', {
    action: 'EDIT', scope: 'SINGLE', anchorId: occurrenceId, anchorTime: '00:00',
    task: draft, replacementStartAt: Timestamp.fromMillis(1),
  });
  await assertSucceeds(writeOperation(db, 'move-all-day', edit));
  await assertFails(writeOperation(db, 'bad-untimed-origins', {
    ...edit, task: { ...draft, slotOrigins: ['source|0', 'source|28800'] }, version: 2,
  }));
  const snapshot = { revision: draft, date: '2026-11-16', time: '00:00', id: occurrenceId,
    originalDate: '2026-11-16', originalTime: '00:00', sourceId: 'source' };
  await assertSucceeds(setDoc(doc(db, `${path}/events/all-day-complete`), event('parent-a', {
    occurrenceId, taskSnapshot: snapshot,
  })));
});

test('future task edits accept a validated snapshot but cannot edit past anchors', async () => {
  const db = dbFor('parent-a');
  await seedOperationSource(db);
  const future = Timestamp.fromMillis(Date.now() + 86400000);
  const edit = itemOperation('parent-a', { action: 'EDIT', scope: 'FOLLOWING', task: taskSnapshot(), actualStartAt: future });
  await assertSucceeds(writeOperation(db, 'edit', edit));
  await assertSucceeds(writeOperation(db, 'single', { ...edit, scope: 'SINGLE', replacementStartAt: Timestamp.fromMillis(1), version: 2 }));
  for (const [index, extra] of [
    { actualStartAt: Timestamp.fromMillis(1) }, { scope: 'ALL' }, { task: { ...taskSnapshot(), taskId: 'wrong' } },
        { task: { ...taskSnapshot(), times: ['25:00'] } }, { task: { ...taskSnapshot(), slotOrigins: ['source|999999'] } },
  ].entries()) await assertFails(writeOperation(db, `bad-edit-${index}`, { ...edit, version: 3, ...extra }));
});
test('overdue one-off tasks can move to past dates but only as a single edit', async () => {
  const db = dbFor('parent-a');
  await assertSucceeds(setDoc(doc(db, `${path}/revisions/source`), { ...revision('parent-a'), frequency: 'ONCE' }));
  const future = Timestamp.fromMillis(Date.now() + 86400000);
  const edit = itemOperation('parent-a', { action: 'EDIT', scope: 'SINGLE',
    task: { ...taskSnapshot(), frequency: 'ONCE' }, replacementStartAt: future });
  await assertSucceeds(writeOperation(db, 'postpone', edit));
  await assertSucceeds(writeOperation(db, 'move-back', { ...edit, replacementStartAt: Timestamp.fromMillis(1), version: 2 }));
  for (const [index, extra] of [
    { scope: 'FOLLOWING' }, { scope: 'ALL' },
    { replacementStartAt: null }, { task: { ...edit.task, times: ['08:00', '09:00'], slotOrigins: ['source|28800', 'source|32400'] } },
    { sourceId: 'missing' },
  ].entries()) await assertFails(writeOperation(db, `bad-postpone-${index}`, { ...edit, version: 3, ...extra }));
  await assertFails(writeOperation(dbFor('stranger'), 'outsider-postpone', { ...edit, authorId: 'stranger', version: 3 }));
  assert.equal((await getDoc(doc(db, `${path}/revisions/source`))).data().frequency, 'ONCE');
});

test('confirmed task corrections are accepted only for single edits', async () => {
  const db = dbFor('parent-a');
  await seedOperationSource(db);
  const future = Timestamp.fromMillis(Date.now() + 86400000);
  const edit = itemOperation('parent-a', {
    action: 'EDIT', scope: 'SINGLE', task: taskSnapshot(), replacementStartAt: Timestamp.fromMillis(1),
    editsConfirmedTask: true,
  });
  await assertSucceeds(writeOperation(db, 'confirmed-task-edit', edit));
  await assertFails(writeOperation(db, 'confirmed-following-edit', {
    ...edit, scope: 'FOLLOWING', actualStartAt: future, replacementStartAt: future, version: 2,
  }));
});

test('past appointment instances and whole series can be hidden and restored without modifying their records', async () => {
  const db = dbFor('parent-a');
  const source = appointment('parent-a');
  await setDoc(doc(db, `${path}/appointmentSeries/series`), source);
  const deletion = itemOperation('parent-a', { type: 'APPOINTMENT', itemId: 'series', sourceId: 'series',
    anchorId: 'appointment_series_2026-11-16', childId: null, recipient: 'BOTH_CHILDREN', scope: 'SINGLE' });
  await assertSucceeds(writeOperation(db, 'appointment-delete', deletion));
  await assertSucceeds(writeOperation(db, 'appointment-restore', { ...deletion, action: 'RESTORE', restoresId: 'appointment-delete', version: 2 }));
  await assertFails(writeOperation(db, 'wrong-restore', { ...deletion, itemId: 'other', action: 'RESTORE', restoresId: 'appointment-delete', version: 1 }));
  assert.equal((await getDoc(doc(db, `${path}/appointmentSeries/series`))).data().details.title, source.details.title);
});
test('future appointment edits validate recurrence and do not accept past replacements', async () => {
  const db = dbFor('parent-a');
  const source = appointment('parent-a');
  await setDoc(doc(db, `${path}/appointmentSeries/series`), source);
  const future = Timestamp.fromMillis(Date.now() + 86400000);
  const replacement = { id: 'draft', details: source.details, repeat: source.repeat, interval: source.interval, until: source.until, fromDate: source.fromDate };
  const edit = itemOperation('parent-a', { type: 'APPOINTMENT', itemId: 'series', sourceId: 'series',
    anchorId: 'appointment_series_2027-01-20', childId: null, recipient: 'BOTH_CHILDREN', action: 'EDIT', scope: 'FOLLOWING',
    appointment: replacement, actualStartAt: future, replacementStartAt: future });
  await assertSucceeds(writeOperation(db, 'appointment-edit', edit));
  await assertFails(writeOperation(db, 'past-replacement', { ...edit, replacementStartAt: Timestamp.fromMillis(1), version: 2 }));
  await assertFails(writeOperation(db, 'invalid-recurrence', { ...edit, appointment: { ...replacement, interval: 0 }, version: 2 }));
});
test('offline confirmations can carry immutable occurrence snapshots tied to their source', async () => {
  const db = dbFor('parent-a');
  await seedOperationSource(db);
  const occurrenceId = 'task-1_source_2026-11-16_28800';
  const snapshot = { revision: taskSnapshot(), date: '2026-11-16', time: '08:00', id: occurrenceId,
    originalDate: '2026-11-16', originalTime: '08:00', sourceId: 'source' };
  await assertSucceeds(setDoc(doc(db, `${path}/events/snapshot`), event('parent-a', { occurrenceId, taskSnapshot: snapshot })));
  await assertFails(setDoc(doc(db, `${path}/events/forged-snapshot`), event('parent-a', {
    occurrenceId, taskSnapshot: { ...snapshot, id: 'other-occurrence' },
  })));
  await assertFails(setDoc(doc(db, `${path}/events/missing-source`), event('parent-a', {
    occurrenceId, taskSnapshot: { ...snapshot, sourceId: 'missing' },
  })));
});

const familyListItem = (id = 'milk', kind = 'SHOPPING', extra = {}) => ({ id, kind, title: 'Milch', notes: '',
  recipient: kind === 'GIFTS' ? 'BOTH_CHILDREN' : null, labelIds: [], version: 0, deleted: false,
  lastActivityId: `add-${id}`, ...extra });
const familyLabel = (id = 'shop', group = 'SHOPPING', extra = {}) => ({ id, group, name: 'Supermarkt', color: 'BLUE', active: true, version: 0, ...extra });
const listAudit = (uid, snapshot, action, id, extra = {}) => ({ id, itemId: snapshot.id, action, snapshot,
  labels: [], authorId: uid, authorName: uid, clientMillis: Date.now(), createdAt: serverTimestamp(), targetId: null, ...extra });
async function createFamilyList(db, uid, item, extra = {}) {
  const batch = writeBatch(db);
  batch.set(doc(db, `${path}/listItems/${item.id}`), item);
  batch.set(doc(db, `${path}/listActivity/${item.lastActivityId}`), listAudit(uid, item, 'ADDED', item.lastActivityId, extra));
  return batch.commit();
}
async function changeFamilyList(db, uid, item, action, extra = {}) {
  const batch = writeBatch(db);
  batch.set(doc(db, `${path}/listItems/${item.id}`), item);
  batch.set(doc(db, `${path}/listActivity/${item.lastActivityId}`), listAudit(uid, item, action, item.lastActivityId, extra));
  return batch.commit();
}

test('family list creation is member-only and requires its atomic immutable audit', async () => {
  const db = dbFor('parent-a');
  const item = familyListItem();
  await assertFails(setDoc(doc(db, `${path}/listItems/milk`), item));
  await assertFails(createFamilyList(dbFor('stranger'), 'stranger', item));
  await assertSucceeds(createFamilyList(db, 'parent-a', item));
  await assertSucceeds(getDocs(collection(dbFor('parent-b'), `${path}/listItems`)));
  for (const name of ['listItems', 'listActivity', 'listLabels']) {
    await assertFails(getDocs(collection(dbFor('stranger'), `${path}/${name}`)));
    await assertFails(getDocs(collection(env.unauthenticatedContext().firestore(), `${path}/${name}`)));
  }
  await assertFails(updateDoc(doc(db, `${path}/listActivity/add-milk`), { title: 'Rewrite' }));
  await assertFails(deleteDoc(doc(db, `${path}/listActivity/add-milk`)));
  await assertFails(deleteDoc(doc(db, `${path}/listItems/milk`)));
});

test('undated list schemas reject parent assignments and inappropriate recipients', async () => {
  const db = dbFor('parent-a');
  for (const [index, changes] of [
    { dueDate: '2026-12-24' }, { responsibleParentId: 'parent-a' }, { recipient: 'JOHANN' },
    { title: '' }, { notes: 'x'.repeat(2001) }, { kind: 'OTHER' },
  ].entries()) await assertFails(createFamilyList(db, 'parent-a', familyListItem(`invalid-${index}`, 'SHOPPING', changes)));
  await assertFails(createFamilyList(db, 'parent-a', familyListItem('gift-household', 'GIFTS', { recipient: 'HOUSEHOLD' })));
  await assertFails(createFamilyList(db, 'parent-a', familyListItem('gift-none', 'GIFTS', { recipient: null })));
  for (const recipient of ['JOHANN', 'FERDINAND', 'BOTH_CHILDREN']) {
    await assertSucceeds(createFamilyList(db, 'parent-a', familyListItem(`gift-${recipient}`, 'GIFTS', { recipient })));
  }
});

test('list edits use versions, authenticated actors and matching audit snapshots', async () => {
  const db = dbFor('parent-a');
  const item = familyListItem();
  await assertSucceeds(createFamilyList(db, 'parent-a', item));
  const changed = { ...item, title: 'Brot', version: 1, lastActivityId: 'change-milk' };
  await assertFails(setDoc(doc(db, `${path}/listItems/milk`), changed));
  await assertFails(changeFamilyList(db, 'parent-a', changed, 'CHANGED', { authorId: 'parent-b' }));
  await assertSucceeds(changeFamilyList(db, 'parent-a', changed, 'CHANGED'));
  await assertFails(changeFamilyList(dbFor('parent-b'), 'parent-b', { ...changed, lastActivityId: 'stale' }, 'CHANGED'));
  await assertFails(changeFamilyList(db, 'parent-a', { ...changed, version: 2, lastActivityId: 'fake-snapshot' }, 'CHANGED', { snapshot: item }));
  await assertFails(changeFamilyList(db, 'parent-a', { ...changed, version: 2, lastActivityId: 'kind-change', kind: 'GIFTS', recipient: 'JOHANN' }, 'CHANGED'));
});

test('both parents can append purchases and retract matching known purchases', async () => {
  const a = dbFor('parent-a');
  const b = dbFor('parent-b');
  const item = familyListItem();
  await assertSucceeds(createFamilyList(a, 'parent-a', item));
  await assertSucceeds(setDoc(doc(a, `${path}/listActivity/bought-a`), listAudit('parent-a', item, 'BOUGHT', 'bought-a')));
  await assertSucceeds(setDoc(doc(b, `${path}/listActivity/bought-b`), listAudit('parent-b', item, 'BOUGHT', 'bought-b')));
  await assertSucceeds(setDoc(doc(b, `${path}/listActivity/reopen-a`), listAudit('parent-b', item, 'REOPENED', 'reopen-a', { targetId: 'bought-a' })));
  await assertFails(setDoc(doc(a, `${path}/listActivity/reopen-invalid`), listAudit('parent-a', item, 'REOPENED', 'reopen-invalid', { targetId: 'add-milk' })));
  await assertFails(setDoc(doc(a, `${path}/listActivity/bought-forged`), listAudit('parent-b', item, 'BOUGHT', 'bought-forged')));
  const other = familyListItem('other');
  await assertSucceeds(createFamilyList(a, 'parent-a', other));
  await assertFails(setDoc(doc(a, `${path}/listActivity/reopen-wrong`), listAudit('parent-a', other, 'REOPENED', 'reopen-wrong', { targetId: 'bought-a' })));
});

test('soft deletion and restoration preserve details and accept late offline purchases', async () => {
  const a = dbFor('parent-a');
  const b = dbFor('parent-b');
  const item = familyListItem();
  await assertSucceeds(createFamilyList(a, 'parent-a', item));
  const deleted = { ...item, deleted: true, version: 1, lastActivityId: 'deleted' };
  await assertFails(changeFamilyList(a, 'parent-a', { ...deleted, title: 'Overwrite' }, 'DELETED'));
  await assertSucceeds(changeFamilyList(a, 'parent-a', deleted, 'DELETED'));
  await assertSucceeds(setDoc(doc(b, `${path}/listActivity/offline-buy`), listAudit('parent-b', item, 'BOUGHT', 'offline-buy')));
  await assertFails(changeFamilyList(a, 'parent-a', { ...deleted, version: 2, lastActivityId: 'edit-deleted' }, 'CHANGED'));
  const restored = { ...deleted, deleted: false, version: 2, lastActivityId: 'restored' };
  await assertSucceeds(changeFamilyList(b, 'parent-b', restored, 'RESTORED'));
  assert.equal((await getDoc(doc(a, `${path}/listItems/milk`))).data().title, 'Milch');
  assert.equal((await getDoc(doc(a, `${path}/listActivity/offline-buy`))).data().action, 'BOUGHT');
});

test('labels retain stable groups, version changes and archived references', async () => {
  const db = dbFor('parent-a');
  const label = familyLabel();
  await assertFails(setDoc(doc(dbFor('stranger'), `${path}/listLabels/shop`), label));
  await assertSucceeds(setDoc(doc(db, `${path}/listLabels/shop`), label));
  await assertFails(setDoc(doc(db, `${path}/listLabels/shop`), { ...label, name: 'Changed without version' }));
  await assertFails(setDoc(doc(db, `${path}/listLabels/shop`), { ...label, group: 'GIVER', version: 1 }));
  await assertFails(deleteDoc(doc(db, `${path}/listLabels/shop`)));
  const item = familyListItem('labelled', 'SHOPPING', { labelIds: ['shop'] });
  await assertSucceeds(createFamilyList(db, 'parent-a', item, { labels: [label] }));
  await assertSucceeds(setDoc(doc(db, `${path}/listLabels/shop`), { ...label, name: 'Lebensmittel', active: false, version: 1 }));
  await assertSucceeds(setDoc(doc(db, `${path}/listActivity/late-labelled`), listAudit('parent-a', item, 'BOUGHT', 'late-labelled', { labels: [label] })));
  assert.equal((await getDoc(doc(db, `${path}/listActivity/add-labelled`))).data().labels[0].name, 'Supermarkt');
  await assertFails(createFamilyList(db, 'parent-a', familyListItem('missing-label', 'SHOPPING', { labelIds: ['missing'] })));
});

test('label groups and six-label snapshots are validated within Firestore access limits', async () => {
  const db = dbFor('parent-a');
  const labels = [];
  for (let index = 0; index < 6; index++) {
    const label = familyLabel(`label-${index}`, index < 3 ? 'OCCASION' : 'GIVER');
    await assertSucceeds(setDoc(doc(db, `${path}/listLabels/${label.id}`), label));
    labels.push(label);
  }
  const gift = familyListItem('six-labels', 'GIFTS', { labelIds: labels.map(label => label.id) });
  await assertSucceeds(createFamilyList(db, 'parent-a', gift, { labels }));
  await assertFails(createFamilyList(db, 'parent-a', familyListItem('wrong-group', 'SHOPPING', { labelIds: [labels[0].id] }), { labels: [labels[0]] }));
  await assertFails(createFamilyList(db, 'parent-a', familyListItem('missing-snapshot', 'GIFTS', { labelIds: [labels[0].id] })));
  await assertFails(createFamilyList(db, 'parent-a', familyListItem('wrong-snapshot', 'GIFTS', { labelIds: [labels[0].id] }), { labels: [labels[1]] }));
});

test('six-label items support edits, purchases and reopenings by either parent', async () => {
  const a = dbFor('parent-a'), b = dbFor('parent-b');
  for (const kind of ['SHOPPING', 'GIFTS']) {
    const labels = Array.from({ length: 6 }, (_, index) => familyLabel(`${kind}-${index}`,
      kind === 'SHOPPING' ? 'SHOPPING' : index < 3 ? 'OCCASION' : 'GIVER'));
    for (const label of labels) await assertSucceeds(setDoc(doc(a, `${path}/listLabels/${label.id}`), label));
    const item = familyListItem(`full-${kind}`, kind, { labelIds: labels.map(label => label.id) });
    await assertSucceeds(createFamilyList(a, 'parent-a', item, { labels }));
    const changed = { ...item, title: 'Geändert', version: 1, lastActivityId: `change-${kind}` };
    await assertSucceeds(changeFamilyList(b, 'parent-b', changed, 'CHANGED', { labels }));
    await assertSucceeds(setDoc(doc(a, `${path}/listActivity/buy-${kind}`),
      listAudit('parent-a', changed, 'BOUGHT', `buy-${kind}`, { labels })));
    await assertSucceeds(setDoc(doc(b, `${path}/listActivity/reopen-${kind}`),
      listAudit('parent-b', changed, 'REOPENED', `reopen-${kind}`, { labels, targetId: `buy-${kind}` })));
    await assertSucceeds(setDoc(doc(b, `${path}/listActivity/late-${kind}`),
      listAudit('parent-b', item, 'BOUGHT', `late-${kind}`, { labels })));
    for (const label of labels) await assertSucceeds(setDoc(doc(a, `${path}/listLabels/${label.id}`),
      { ...label, name: 'Umbenannt', color: 'ROSE', active: false, version: 1 }));
    await assertSucceeds(setDoc(doc(b, `${path}/listActivity/archived-${kind}`),
      listAudit('parent-b', item, 'BOUGHT', `archived-${kind}`, { labels })));
    for (const [index, invalid] of [
      { ...labels[0], color: 'INVALID' }, { ...labels[0], name: '' }, { ...labels[0], unexpected: true },
    ].entries()) await assertFails(setDoc(doc(a, `${path}/listActivity/bad-label-${kind}-${index}`),
      listAudit('parent-a', changed, 'BOUGHT', `bad-label-${kind}-${index}`, { labels: [invalid, ...labels.slice(1)] })));
  }
});

test('audit provenance cannot bypass item schema validation or atomic pairing', async () => {
  const db = dbFor('parent-a');
  const item = familyListItem();
  await assertSucceeds(createFamilyList(db, 'parent-a', item));
  for (const [index, extra] of [{ unexpected: true }, { title: '' }, { responsibleParentId: 'parent-a' }, { labelIds: ['missing'] }].entries()) {
    const id = `invalid-pair-${index}`;
    const invalid = { ...item, ...extra, version: 1, lastActivityId: id };
    await assertFails(changeFamilyList(db, 'parent-a', invalid, 'CHANGED'));
    await assertFails(setDoc(doc(db, `${path}/listActivity/invalid-buy-${index}`),
      listAudit('parent-a', { ...item, ...extra }, 'BOUGHT', `invalid-buy-${index}`)));
  }
  await assertFails(setDoc(doc(db, `${path}/listActivity/unpaired-change`),
    listAudit('parent-a', item, 'CHANGED', 'unpaired-change')));
  await assertFails(setDoc(doc(db, `${path}/listActivity/repeated-add`),
    listAudit('parent-a', item, 'ADDED', 'repeated-add')));
});


test('purchase snapshots must reference an actual immutable item version', async () => {
  const db = dbFor('parent-a');
  const item = familyListItem();
  await assertSucceeds(createFamilyList(db, 'parent-a', item));
  const fabricated = { ...item, title: 'A title that never existed' };
  await assertFails(setDoc(doc(db, `${path}/listActivity/forged-version`), listAudit('parent-a', fabricated, 'BOUGHT', 'forged-version')));
  const changed = { ...item, title: 'New title', version: 1, lastActivityId: 'new-title' };
  await assertSucceeds(changeFamilyList(db, 'parent-a', changed, 'CHANGED'));
  await assertSucceeds(setDoc(doc(db, `${path}/listActivity/old-offline-version`), listAudit('parent-a', item, 'BOUGHT', 'old-offline-version')));
  assert.equal((await getDoc(doc(db, `${path}/listActivity/old-offline-version`))).data().snapshot.title, 'Milch');
});

// Exercise the full Android completion shape, including credited-parent fields and snapshots.
test('either parent can confirm and correct a future execution with delegated credit', async () => {
  const db = dbFor('parent-a');
  await seedOperationSource(db);
  const date = new Date(Date.now() + 7 * 86400000).toISOString().slice(0, 10);
  const occurrenceId = `task-1_source_${date}_28800`;
  const snapshot = { revision: taskSnapshot(), date, time: '08:00', id: occurrenceId,
    originalDate: date, originalTime: '08:00', sourceId: 'source' };
  for (const uid of ['parent-a', 'parent-b']) {
    const id = `advance-${uid}`;
    await assertSucceeds(setDoc(doc(dbFor(uid), `${path}/events/${id}`), event(uid, {
      date, occurrenceId, taskSnapshot: snapshot, completedById: uid === 'parent-a' ? 'parent-b' : 'parent-a',
      completedByName: 'Elternteil',
    })));
    const stored = (await getDoc(doc(db, `${path}/events/${id}`))).data();
    assert.equal(stored.date, date);
    assert.ok(stored.clientMillis < Date.parse(`${date}T08:00:00Z`));
    assert.ok(stored.createdAt.toMillis() < Date.parse(`${date}T08:00:00Z`));
    await assertSucceeds(setDoc(doc(db, `${path}/events/undo-${id}`), event('parent-a', {
      kind: 'RETRACT', targetId: id, date, occurrenceId, taskSnapshot: snapshot,
    })));
  }
});

test('both parents can confirm unedited legacy tasks with empty slot origins and delegated credit', async () => {
  const db = dbFor('parent-a');
  await seedOperationSource(db);
  const occurrenceId = 'task-1_source_2026-11-19_28800';
  const snapshot = { revision: { ...taskSnapshot(), slotOrigins: [] }, date: '2026-11-19', time: '08:00', id: occurrenceId,
    originalDate: '2026-11-19', originalTime: '08:00', sourceId: 'source' };
  for (const uid of ['parent-a', 'parent-b']) {
    for (const credited of ['parent-a', 'parent-b']) {
      await assertSucceeds(setDoc(doc(dbFor(uid), `${path}/events/full-${uid}-${credited}`), event(uid, {
        date: snapshot.date, occurrenceId, completedById: credited, completedByName: 'Elternteil', taskSnapshot: snapshot,
      })));
    }
  }
  await assertFails(setDoc(doc(dbFor('stranger'), `${path}/events/stranger-confirm`), event('stranger', {
    date: snapshot.date, occurrenceId, completedById: 'parent-a', completedByName: 'Elternteil', taskSnapshot: snapshot,
  })));
});

test('full eight-slot edited snapshots and correction batches fit the completion validation path', async () => {
  const db = dbFor('parent-a');
  await seedOperationSource(db);
  const times = ['00:00', '06:00', '08:00', '10:00', '12:00', '16:00', '18:00', '23:59'];
  const seconds = [0, 21600, 28800, 36000, 43200, 57600, 64800, 86340];
  const occurrenceId = 'task-1_source_2026-11-19_64800';
  const snapshot = { revision: { ...taskSnapshot(), id: 'edited-draft', times, slotOrigins: seconds.map(value => `source|${value}`),
    responsibleParentId: 'parent-b', weekdays: [1, 2, 3, 4, 5, 6, 7] },
    date: '2026-11-19', time: '18:00', id: occurrenceId, originalDate: '2026-11-19', originalTime: '18:00', sourceId: 'source' };
  for (const uid of ['parent-a', 'parent-b']) {
    await assertSucceeds(setDoc(doc(dbFor(uid), `${path}/events/eight-${uid}`), event(uid, { date: snapshot.date,
      occurrenceId, completedById: 'parent-b', completedByName: 'Mama', taskSnapshot: snapshot })));
  }
  const correction = writeBatch(db);
  for (const uid of ['parent-a', 'parent-b']) correction.set(doc(db, `${path}/events/undo-eight-${uid}`), event('parent-a', {
    kind: 'RETRACT', date: snapshot.date, occurrenceId, targetId: `eight-${uid}`, taskSnapshot: snapshot,
  }));
  await assertSucceeds(correction.commit());
});

test('completion snapshots enforce time, field, source and credit validation', async () => {
  const db = dbFor('parent-a');
  await seedOperationSource(db);
  const occurrenceId = 'task-1_source_2026-11-19_28800';
  const snapshot = { revision: { ...taskSnapshot(), slotOrigins: [] }, date: '2026-11-19', time: '08:00', id: occurrenceId,
    originalDate: '2026-11-19', originalTime: '08:00', sourceId: 'source' };
  for (const [index, changes] of [
    { time: '25:00' }, { originalTime: '08:00:01' }, { sourceId: 'missing' }, { date: '2026-11-18' },
    { revision: { ...snapshot.revision, unexpected: true } },
    { revision: { ...snapshot.revision, slotOrigins: ['source|999999'] } },
    { revision: { ...snapshot.revision, slotOrigins: ['source|28800', 'source|64800'] } },
    { revision: { ...snapshot.revision, times: ['08:00', '08:00'] } },
    { revision: { ...snapshot.revision, times: ['08:00,09:00'] } },
    { revision: { ...snapshot.revision, times: Array(8).fill('08:00'), slotOrigins: [] } },
    { revision: { ...snapshot.revision, times: ['00:00', '06:00', '08:00', '10:00', '12:00', '16:00', '18:00', '23:59'],
      slotOrigins: ['source|0', 'source|21600', 'source|28800', 'source|36000', 'source|43200', 'source|57600', 'source|64800', 'source|999999'] } },
  ].entries()) await assertFails(setDoc(doc(db, `${path}/events/invalid-completion-${index}`), event('parent-a', {
    date: snapshot.date, occurrenceId, taskSnapshot: { ...snapshot, ...changes },
  })));
  await assertFails(setDoc(doc(db, `${path}/events/forged-credit`), event('parent-a', {
    date: snapshot.date, occurrenceId, taskSnapshot: snapshot, completedById: 'stranger', completedByName: 'Fremd',
  })));
});

test('task intervals accept day week and month schedules while preserving legacy validation', async () => {
  const db = dbFor('parent-a');
  for (const frequency of ['DAILY', 'WEEKS', 'MONTHS']) {
    for (const interval of [1, 2, 3, 1000]) {
      await assertSucceeds(setDoc(doc(db, `${path}/revisions/${frequency}-${interval}`),
        { ...revision('parent-a'), frequency, interval }));
    }
  }
  for (const [index, changes] of [
    { interval: 0 }, { interval: -1 }, { interval: 1001 }, { interval: 1.5 }, { interval: '2' }, { interval: null },
    { frequency: 'ONCE', interval: 2 }, { frequency: 'WEEKDAYS', weekdays: [1], interval: 2 }, { frequency: 'YEARS', interval: 1 },
  ].entries()) await assertFails(setDoc(doc(db, `${path}/revisions/bad-interval-${index}`), { ...revision('parent-a'), ...changes }));
});

test('eight-slot interval snapshots support delegated confirmations corrections and following edits', async () => {
  const db = dbFor('parent-a');
  await seedOperationSource(db);
  const times = ['00:00', '06:00', '08:00', '10:00', '12:00', '16:00', '18:00', '23:59'];
  const seconds = [0, 21600, 28800, 36000, 43200, 57600, 64800, 86340];
  const date = '2027-01-31';
  const occurrenceId = `task-1_source_${date}_28800`;
  const future = Timestamp.fromMillis(Date.now() + 86400000);
  for (const [index, frequency] of ['DAILY', 'WEEKS', 'MONTHS'].entries()) {
    const revisionSnapshot = { ...taskSnapshot(), times, slotOrigins: seconds.map(value => `source|${value}`),
      frequency, interval: 3, responsibleParentId: 'parent-b' };
    const snapshot = { revision: revisionSnapshot, date, time: '08:00', id: occurrenceId,
      originalDate: date, originalTime: '08:00', sourceId: 'source' };
    const id = `interval-${frequency}`;
    await assertSucceeds(setDoc(doc(db, `${path}/events/${id}`), event('parent-a', {
      date, occurrenceId, taskSnapshot: snapshot, completedById: 'parent-b', completedByName: 'Mama',
    })));
    await assertSucceeds(setDoc(doc(dbFor('parent-b'), `${path}/events/undo-${id}`), event('parent-b', {
      kind: 'RETRACT', targetId: id, date, occurrenceId, taskSnapshot: snapshot,
    })));
    await assertSucceeds(writeOperation(db, `edit-${frequency}`, itemOperation('parent-a', {
      action: 'EDIT', scope: 'FOLLOWING', task: revisionSnapshot, actualStartAt: future, version: index + 1,
    })));
    for (const [badIndex, interval] of [0, 1001, 1.5, '3', null].entries()) {
      await assertFails(setDoc(doc(db, `${path}/events/bad-interval-${frequency}-${badIndex}`), event('parent-a', {
        date, occurrenceId, taskSnapshot: { ...snapshot, revision: { ...revisionSnapshot, interval } },
      })));
    }
  }
});

const listOrder = (authorId, extra = {}) => ({ kind: 'SHOPPING', itemIds: ['milk', 'bread'], version: 1,
  authorId, updatedAt: serverTimestamp(), ...extra });

test('both parents share independent list orders without changing items or activity', async () => {
  const a = dbFor('parent-a');
  const b = dbFor('parent-b');
  await assertSucceeds(setDoc(doc(a, `${path}/listOrders/SHOPPING`), listOrder('parent-a')));
  await assertSucceeds(getDoc(doc(b, `${path}/listOrders/SHOPPING`)));
  await assertSucceeds(setDoc(doc(b, `${path}/listOrders/SHOPPING`), listOrder('parent-b', { itemIds: ['bread', 'milk'], version: 2 })));
  await assertSucceeds(setDoc(doc(b, `${path}/listOrders/GIFTS`), listOrder('parent-b', { kind: 'GIFTS', itemIds: ['gift'] })));
  assert.equal((await getDoc(doc(a, `${path}/listOrders/SHOPPING`))).data().version, 2);
  assert.equal((await getDoc(doc(a, `${path}/listOrders/GIFTS`))).data().version, 1);
  assert.equal((await getDocs(collection(a, `${path}/listActivity`))).size, 0);
  assert.equal((await getDocs(collection(a, `${path}/listItems`))).size, 0);
  await assertFails(deleteDoc(doc(a, `${path}/listOrders/SHOPPING`)));
});

test('list order writes validate actors versions schema and bounded unique string IDs', async () => {
  const db = dbFor('parent-a');
  const ref = doc(db, `${path}/listOrders/SHOPPING`);
  for (const extra of [
    { kind: 'GIFTS' }, { version: 0 }, { version: 2 }, { version: 1.5 }, { authorId: 'parent-b' },
    { updatedAt: null }, { extra: true }, { itemIds: null }, { itemIds: ['same', 'same'] },
    { itemIds: [''] }, { itemIds: ['a,b'] }, { itemIds: ['a/b'] }, { itemIds: ['x'.repeat(101)] },
    { itemIds: [1] }, { itemIds: [true] }, { itemIds: [null] }, { itemIds: [{ id: 'x' }] },
    { itemIds: Array.from({ length: 1001 }, (_, i) => `id-${i}`) },
  ]) await assertFails(setDoc(ref, listOrder('parent-a', extra)));
  await assertSucceeds(setDoc(ref, listOrder('parent-a', { itemIds: Array.from({ length: 1000 }, (_, i) => `id-${i}`) })));
  await assertFails(setDoc(ref, listOrder('parent-a', { version: 1 })));
  await assertFails(setDoc(ref, listOrder('parent-a', { version: 3 })));
  await assertSucceeds(setDoc(ref, listOrder('parent-a', { version: 2, itemIds: [] })));
  await assertFails(setDoc(doc(db, `${path}/listOrders/UNKNOWN`), listOrder('parent-a')));
  for (const unauthorized of [dbFor('stranger'), env.unauthenticatedContext().firestore()]) {
    await assertFails(getDocs(collection(unauthorized, `${path}/listOrders`)));
    await assertFails(setDoc(doc(unauthorized, `${path}/listOrders/GIFTS`), listOrder('stranger', { kind: 'GIFTS' })));
  }
});

test('simultaneous list reorders accept only one writer for the next version', async () => {
  const db = dbFor('parent-a');
  await setDoc(doc(db, `${path}/listOrders/SHOPPING`), listOrder('parent-a'));
  const results = await Promise.allSettled([
    setDoc(doc(db, `${path}/listOrders/SHOPPING`), listOrder('parent-a', { version: 2, itemIds: ['bread', 'milk'] })),
    setDoc(doc(dbFor('parent-b'), `${path}/listOrders/SHOPPING`), listOrder('parent-b', { version: 2, itemIds: ['milk', 'bread'] })),
  ]);
  assert.equal(results.filter(r => r.status === 'fulfilled').length, 1);
  assert.equal(results.filter(r => r.status === 'rejected').length, 1);
  const saved = (await getDoc(doc(db, `${path}/listOrders/SHOPPING`))).data();
  assert.equal(saved.version, 2);
  assert.deepEqual([...saved.itemIds].sort(), ['bread', 'milk']);
});

const registryRef = db => doc(db, `${path}/childRegistry/state`);
async function initializeChildren(db) {
  const old = await getDoc(registryRef(db));
  if (old.exists()) return old.data();
  const knownIds = [];
  for (const id of ['ferdinand', 'johann']) if ((await getDoc(doc(db, `${path}/children/${id}`))).exists()) knownIds.push(id);
  const data = { schemaVersion: 2, version: 0, knownIds, activeIds: knownIds, changedId: '' };
  await setDoc(registryRef(db), data);
  return data;
}
test('individual appointments can be edited after they start and moved into the past', async () => {
  const db = dbFor('parent-a');
  const source = appointment('parent-a');
  await setDoc(doc(db, `${path}/appointmentSeries/series`), source);
  const snapshot = { id: 'draft', details: source.details, repeat: 'ONCE', interval: 1, until: null, fromDate: source.fromDate };
  const future = Timestamp.fromMillis(Date.now() + 86400000);
  const edit = itemOperation('parent-a', {
    type: 'APPOINTMENT', itemId: 'series', sourceId: 'series', anchorId: 'appointment_series_2026-11-16',
    childId: null, recipient: 'BOTH_CHILDREN', action: 'EDIT', scope: 'SINGLE',
    appointment: snapshot, replacementStartAt: Timestamp.fromMillis(1),
  });
  await assertSucceeds(writeOperation(db, 'elapsed-appointment-edit', edit));
  await assertFails(writeOperation(db, 'elapsed-following-edit', {
    ...edit, scope: 'FOLLOWING', replacementStartAt: future, version: 2,
  }));
  await assertFails(writeOperation(db, 'missing-appointment-replacement', {
    ...edit, replacementStartAt: null, version: 2,
  }));
  await assertSucceeds(writeOperation(db, 'elapsed-appointment-move', { ...edit, replacementStartAt: future, version: 2 }));
});

async function changeChild(db, id, extra = {}, registrySeed = null) {
  const registry = registrySeed ?? (await getDoc(registryRef(db))).data();
  const old = await getDoc(doc(db, `${path}/children/${id}`));
  const child = { name: id, bearColor: 'TEAL', icon: 'FOX', archived: false,
    ...(old.exists() ? old.data() : {}), ...extra, version: old.exists() ? (old.data().version ?? 0) + 1 : 0 };
  const activeIds = registry.activeIds.filter(value => value !== id);
  if (!child.archived) activeIds.push(id);
  const batch = writeBatch(db);
  batch.set(doc(db, `${path}/children/${id}`), child);
  batch.set(registryRef(db), { schemaVersion: 2, version: registry.version + 1,
    knownIds: [...new Set([...registry.knownIds, id])].sort(), activeIds: activeIds.sort(), changedId: id });
  return batch.commit();
}

test('child migration preserves existing documents and initializes exactly the legacy IDs', async () => {
  const db = dbFor('parent-a');
  const before = (await getDoc(doc(db, `${path}/children/johann`))).data();
  await assertFails(setDoc(registryRef(db), { schemaVersion: 2, version: 0, knownIds: [], activeIds: [], changedId: '' }));
  await assertFails(initializeChildren(dbFor('stranger')));
  const initial = await initializeChildren(db);
  assert.deepEqual(initial.knownIds, ['johann']);
  assert.deepEqual((await getDoc(doc(db, `${path}/children/johann`))).data(), before);
  assert.deepEqual(await initializeChildren(dbFor('parent-b')), initial);
  await assertFails(updateDoc(doc(db, `${path}/children/johann`), { name: 'Old client write' }));
  await assertSucceeds(changeChild(db, 'johann', { name: 'Johann renamed', icon: 'TRACTOR', bearColor: 'INDIGO' }));
  assert.equal((await getDoc(doc(dbFor('parent-b'), `${path}/children/johann`))).data().name, 'Johann renamed');
  await assertFails(deleteDoc(doc(db, `${path}/children/johann`)));
});

test('child lifecycle enforces ten active profiles and preserves archived known IDs', async () => {
  const db = dbFor('parent-a');
  await initializeChildren(db);
  for (let index = 1; index <= 9; index++) await assertSucceeds(changeChild(db, `child-${index}`));
  await assertFails(changeChild(db, 'eleventh'));
  await assertSucceeds(changeChild(db, 'johann', { archived: true }));
  await assertSucceeds(changeChild(dbFor('parent-b'), 'eleventh'));
  await assertFails(changeChild(db, 'johann', { archived: false }));
  await assertSucceeds(changeChild(db, 'child-1', { archived: true }));
  await assertSucceeds(changeChild(db, 'johann', { archived: false }));
  const registry = (await getDoc(registryRef(db))).data();
  assert.equal(registry.activeIds.length, 10);
  assert.equal(registry.knownIds.length, 11);
  assert.ok(registry.knownIds.includes('child-1'));
  assert.ok(!(registry.activeIds.includes('child-1')));
  await assertFails(changeChild(db, 'haushalt'));
  await assertFails(changeChild(db, 'child-2', { icon: 'UPLOADED_URL' }));
  await assertFails(changeChild(db, 'child-2', { bearColor: 'INVALID' }));
  await assertFails(changeChild(db, 'child-2', { name: '' }));
  await assertFails(updateDoc(registryRef(db), { activeIds: [], version: registry.version + 1 }));
  await assertFails(updateDoc(doc(db, `${path}/children/child-2`), { archived: true, version: 1 }));
});

test('concurrent parents cannot consume the same final child slot or overwrite profile edits', async () => {
  const a = dbFor('parent-a'); const b = dbFor('parent-b');
  await initializeChildren(a);
  for (let index = 1; index <= 8; index++) await changeChild(a, `child-${index}`);
  const seed = (await getDoc(registryRef(a))).data();
  const results = await Promise.allSettled([changeChild(a, 'last-a', {}, seed), changeChild(b, 'last-b', {}, seed)]);
  assert.equal(results.filter(result => result.status === 'fulfilled').length, 1);
  assert.equal((await getDoc(registryRef(a))).data().activeIds.length, 10);
  const stale = (await getDoc(registryRef(a))).data();
  await changeChild(a, 'johann', { name: 'New name' });
  await assertFails(changeChild(b, 'johann', { name: 'Stale name' }, stale));
});

test('ten-child recipients and six labels stay within access and expression limits', async () => {
  const db = dbFor('parent-a');
  await initializeChildren(db);
  for (let index = 1; index <= 9; index++) await changeChild(db, `child-${index}`);
  const ids = (await getDoc(registryRef(db))).data().activeIds;
  const recipient = { kind: 'CHILDREN', childIds: ids };
  const series = { ...appointment('parent-a'), details: { ...appointment('parent-a').details, recipient } };
  await assertSucceeds(setDoc(doc(db, `${path}/appointmentSeries/dynamic`), series));
  for (const [index, childIds] of [[], [...ids, 'extra'], ['johann', 'johann'], ['unknown'], ['haushalt'], [1]].entries()) {
    await assertFails(setDoc(doc(db, `${path}/appointmentSeries/bad-recipients-${index}`), {
      ...series, details: { ...series.details, recipient: { kind: 'CHILDREN', childIds } },
    }));
  }
  const labels = [];
  for (let index = 0; index < 6; index++) {
    const label = familyLabel(`dynamic-${index}`, index < 3 ? 'OCCASION' : 'GIVER');
    labels.push(label);
    await setDoc(doc(db, `${path}/listLabels/${label.id}`), label);
  }
  const gift = familyListItem('dynamic-gift', 'GIFTS', { recipient, labelIds: labels.map(label => label.id) });
  await assertSucceeds(createFamilyList(db, 'parent-a', gift, { labels }));
  await assertSucceeds(setDoc(doc(db, `${path}/listActivity/dynamic-purchase`), listAudit('parent-a', gift, 'BOUGHT', 'dynamic-purchase', { labels })));
  await changeChild(db, 'child-1', { archived: true });
  await assertSucceeds(setDoc(doc(db, `${path}/listActivity/archived-purchase`), listAudit('parent-a', gift, 'BOUGHT', 'archived-purchase', { labels })));
  const batch = writeBatch(db);
  for (const id of ids) batch.set(doc(db, `${path}/revisions/fanout-${id}`), { ...revision('parent-a'), childId: id, taskId: `task-${id}` });
  await assertSucceeds(batch.commit());
});

test('dynamic children retain eight-slot completion correction and edit support', async () => {
  const db = dbFor('parent-a');
  await initializeChildren(db);
  await changeChild(db, 'new-child');
  await seedOperationSource(db);
  const times = ['00:00', '06:00', '08:00', '10:00', '12:00', '16:00', '18:00', '23:59'];
  const seconds = [0, 21600, 28800, 36000, 43200, 57600, 64800, 86340];
  const date = '2027-01-31'; const occurrenceId = `task-1_source_${date}_28800`;
  const task = { ...taskSnapshot(), childId: 'new-child', times, slotOrigins: seconds.map(value => `source|${value}`),
    frequency: 'MONTHS', interval: 3, responsibleParentId: 'parent-b' };
  const snapshot = { revision: task, date, time: '08:00', id: occurrenceId, originalDate: date, originalTime: '08:00', sourceId: 'source' };
  await assertSucceeds(setDoc(doc(db, `${path}/events/dynamic-completion`), event('parent-a', {
    date, occurrenceId, taskSnapshot: snapshot, completedById: 'parent-b', completedByName: 'Mama',
  })));
  await assertSucceeds(setDoc(doc(db, `${path}/events/dynamic-retract`), event('parent-a', {
    kind: 'RETRACT', targetId: 'dynamic-completion', date, occurrenceId, taskSnapshot: snapshot,
  })));
  await assertSucceeds(writeOperation(db, 'dynamic-following', itemOperation('parent-a', {
    childId: 'new-child', action: 'EDIT', scope: 'FOLLOWING', task,
    actualStartAt: Timestamp.fromMillis(Date.now() + 86400000), version: 1,
  })));
  await changeChild(db, 'new-child', { archived: true });
  await assertSucceeds(setDoc(doc(db, `${path}/events/archived-correction`), event('parent-a', {
    kind: 'RETRACT', targetId: 'dynamic-completion', date, occurrenceId, taskSnapshot: snapshot,
  })));
});

test('additional recurring completions support parent credit and immutable corrections', async () => {
  const db = dbFor('parent-a');
  await seedOperationSource(db);
  const occurrenceId = 'additional_cleaning-between-weeks';
  const snapshot = { revision: { ...taskSnapshot(), frequency: 'WEEKS', interval: 2 },
    date: '2026-11-17', time: '12:30', id: occurrenceId,
    originalDate: '2026-11-17', originalTime: '12:30', sourceId: 'source', additional: true };
  const data = event('parent-a', { occurrenceId, date: snapshot.date, taskSnapshot: snapshot,
    completedById: 'parent-b', completedByName: 'Mama' });
  await assertSucceeds(setDoc(doc(db, `${path}/events/extra-completion`), data));
  await assertSucceeds(getDoc(doc(dbFor('parent-b'), `${path}/events/extra-completion`)));
  await assertFails(setDoc(doc(dbFor('stranger'), `${path}/events/extra-unauthorized`), { ...data, authorId: 'stranger' }));
  await assertFails(updateDoc(doc(db, `${path}/events/extra-completion`), { taskSnapshot: { ...snapshot, time: '14:00' } }));
  await assertSucceeds(setDoc(doc(dbFor('parent-b'), `${path}/events/extra-correction`), event('parent-b', {
    occurrenceId, date: snapshot.date, kind: 'RETRACT', targetId: 'extra-completion', taskSnapshot: snapshot,
  })));
  for (const [index, changes] of [
    { additional: 'true' }, { id: 'scheduled-slot' }, { originalDate: '2026-11-18' },
    { originalTime: '13:00' }, { sourceId: 'missing' }, { unexpected: true },
    { revision: { ...snapshot.revision, frequency: 'ONCE', interval: 1 } },
  ].entries()) {
    const invalid = { ...snapshot, ...changes };
    await assertFails(setDoc(doc(db, `${path}/events/invalid-extra-${index}`), { ...data, occurrenceId: invalid.id, taskSnapshot: invalid }));
  }
  await assertFails(setDoc(doc(db, `${path}/events/extra-forged-parent`), { ...data, completedById: 'stranger' }));
});

test('additional snapshots with dynamic children and eight daily slots fit expression limits', async () => {
  const db = dbFor('parent-a');
  await initializeChildren(db);
  await changeChild(db, 'extra-child');
  await seedOperationSource(db);
  const times = ['00:00', '06:00', '08:00', '10:00', '12:00', '16:00', '18:00', '23:59'];
  const seconds = [0, 21600, 28800, 36000, 43200, 57600, 64800, 86340];
  const snapshot = { revision: { ...taskSnapshot(), childId: 'extra-child', times,
    slotOrigins: seconds.map(value => `source|${value}`), frequency: 'MONTHS', interval: 3, responsibleParentId: 'parent-b' },
    date: '2026-11-17', time: '12:30', id: 'additional_eight-slots',
    originalDate: '2026-11-17', originalTime: '12:30', sourceId: 'source', additional: true };
  await assertSucceeds(setDoc(doc(db, `${path}/events/eight-slot-extra`), event('parent-a', {
    occurrenceId: snapshot.id, date: snapshot.date, taskSnapshot: snapshot, completedById: 'parent-b', completedByName: 'Mama',
  })));
  await assertSucceeds(setDoc(doc(db, `${path}/events/eight-slot-extra-correction`), event('parent-a', {
    occurrenceId: snapshot.id, date: snapshot.date, taskSnapshot: snapshot, kind: 'RETRACT', targetId: 'eight-slot-extra',
  })));
});

test('overdue recurring instances can move earlier or later without permitting past following edits', async () => {
  const db = dbFor('parent-a');
  await seedOperationSource(db);
  const past = Timestamp.fromMillis(1);
  const future = Timestamp.fromMillis(Date.now() + 86400000);
  const edit = itemOperation('parent-a', { action: 'EDIT', scope: 'SINGLE',
    actualStartAt: past, task: { ...taskSnapshot(), frequency: 'ONCE' }, replacementStartAt: future });
  await assertSucceeds(writeOperation(db, 'recurring-later', edit));
  await assertSucceeds(writeOperation(db, 'recurring-earlier', { ...edit, replacementStartAt: past, version: 2 }));
  await assertFails(writeOperation(db, 'recurring-past-following', { ...edit, scope: 'FOLLOWING', version: 3 }));
  await assertFails(writeOperation(db, 'recurring-past-all', { ...edit, scope: 'ALL', version: 3 }));
  await assertFails(writeOperation(db, 'recurring-missing-time', { ...edit, replacementStartAt: null, version: 3 }));
  await assertFails(writeOperation(dbFor('stranger'), 'recurring-outsider', { ...edit, authorId: 'stranger', version: 3 }));
  assert.equal((await getDoc(doc(db, `${path}/revisions/source`))).data().frequency, 'DAILY');
});

test('regular recurring confirmations can be recorded before or after their occurrence date', async () => {
  const db = dbFor('parent-a');
  await seedOperationSource(db);
  for (const [index, date] of ['2020-01-01', '2030-01-01'].entries()) {
    const occurrenceId = `task-1_source_${date}_28800`;
    const snapshot = { revision: taskSnapshot(), date, time: '08:00', id: occurrenceId,
      originalDate: date, originalTime: '08:00', sourceId: 'source' };
    await assertSucceeds(setDoc(doc(db, `${path}/events/early-late-${index}`), event('parent-a', {
      date, occurrenceId, taskSnapshot: snapshot, completedById: 'parent-b', completedByName: 'Mama',
    })));
  }
});

test('overall task edits validate their metadata mask and remain member-only future edits', async () => {
  const db = dbFor('parent-a');
  await seedOperationSource(db);
  const data = itemOperation('parent-a', { action: 'EDIT', scope: 'ALL', actualStartAt: Timestamp.fromMillis(Date.now() + 86400000),
    task: { ...taskSnapshot(), title: 'Renamed' }, seriesFields: ['title'] });
  await assertSucceeds(writeOperation(db, 'overall-rename', data));
  for (const [index, extra] of [{ seriesFields: ['arbitrary'] }, { seriesFields: ['title', 'title'] },
    { seriesFields: 'title' }, { actualStartAt: Timestamp.fromMillis(1) }, { scope: 'SINGLE' }, { action: 'DELETE', task: null }].entries()) {
    await assertFails(writeOperation(db, `invalid-overall-${index}`, { ...data, version: 2, ...extra }));
  }
  await assertFails(writeOperation(dbFor('stranger'), 'unauthorized-overall', { ...data, authorId: 'stranger', version: 2 }));
  const times = ['00:00', '06:00', '08:00', '10:00', '12:00', '16:00', '18:00', '23:59'];
  const seconds = [0, 21600, 28800, 36000, 43200, 57600, 64800, 86340];
  await assertSucceeds(writeOperation(db, 'overall-eight-slots', { ...data, version: 2,
    seriesFields: ['title', 'notes', 'childId', 'responsibleParentId'],
    task: { ...data.task, times, slotOrigins: seconds.map(value => `source|${value}`), responsibleParentId: 'parent-b' } }));
  assert.equal((await getDoc(doc(db, `${path}/revisions/source`))).data().title, 'Testaufgabe');
});

const packingTemplate = {
  name: 'Zu Oma', items: ['Zahnbürste', 'Kuscheltier', 'Bücher, Spiele'], version: 0,
};
const packingOuting = {
  name: 'Oma am Wochenende',
  templateName: packingTemplate.name,
  items: packingTemplate.items,
  startedMillis: 1797912000000,
  checkedItems: [],
  archived: false,
};
const packingTemplateRef = db => doc(db, `${path}/packingTemplates/oma`);
const packingOutingRef = (db, id = 'weekend') => doc(db, `${path}/packingOutings/${id}`);

test('packing templates and outings are shared only with household members', async () => {
  const a = dbFor('parent-a'), b = dbFor('parent-b');
  await assertSucceeds(setDoc(packingTemplateRef(a), packingTemplate));
  await assertSucceeds(setDoc(packingOutingRef(b), packingOuting));
  for (const db of [a, b]) {
    await assertSucceeds(getDoc(packingTemplateRef(db)));
    await assertSucceeds(getDocs(collection(db, `${path}/packingOutings`)));
  }
  for (const db of [dbFor('stranger'), env.unauthenticatedContext().firestore()]) {
    await assertFails(getDoc(packingTemplateRef(db)));
    await assertFails(getDocs(collection(db, `${path}/packingOutings`)));
    await assertFails(setDoc(doc(db, `${path}/packingTemplates/other`), packingTemplate));
    await assertFails(setDoc(packingOutingRef(db, 'other'), packingOuting));
    await assertFails(updateDoc(packingOutingRef(db), { checkedItems: arrayUnion('Kuscheltier') }));
    await assertFails(deleteDoc(packingTemplateRef(db)));
  }
});

test('packing templates validate names, ordered items, and versions', async () => {
  const db = dbFor('parent-a');
  await assertSucceeds(setDoc(packingTemplateRef(db), packingTemplate));
  await assertSucceeds(updateDoc(packingTemplateRef(db), { name: 'Urlaub', version: 1 }));
  await assertFails(updateDoc(packingTemplateRef(db), { name: 'Reise', version: 1 }));
  for (const [index, fields] of [
    { name: '' }, { name: '  ' }, { name: '\u00a0' }, { name: 'Vorlage\nZeile' }, { name: 'a'.repeat(121) },
    { items: [] }, { items: [''] }, { items: ['  '] }, { items: ['\u00a0'] }, { items: ['okay', '  ', 'also okay'] },
    { items: ['Zeile\numbruch'] }, { items: ['Zeile\rumbruch'] }, { items: [1] },
    { items: ['Buch', 'Buch'] }, { items: ['x'.repeat(121)] },
    { items: Array.from({ length: 101 }, (_, i) => String(i)) },
    { version: 1 }, { extra: true },
  ].entries()) {
    await assertFails(setDoc(doc(db, `${path}/packingTemplates/invalid-${index}`), {
      ...packingTemplate, ...fields,
    }));
  }
  const boundary = Array.from({ length: 100 }, (_, i) => String(i).padStart(120, 'x'));
  await assertSucceeds(setDoc(doc(db, `${path}/packingTemplates/boundary`), {
    ...packingTemplate, name: "🧳".repeat(120), items: boundary,
  }));
});

test('packing outings start unchecked from independent snapshots that survive template edits and deletion', async () => {
  const a = dbFor('parent-a'), db = dbFor('parent-b');
  await assertSucceeds(setDoc(packingTemplateRef(a), packingTemplate));
  await assertSucceeds(setDoc(packingOutingRef(a), packingOuting));
  const cachedTemplate = (await getDoc(packingTemplateRef(a))).data();
  const cached = packingOutingRef(a, 'offline-start');
  await disableNetwork(a);
  const started = assertSucceeds(setDoc(cached, {
    ...packingOuting, templateName: cachedTemplate.name, items: cachedTemplate.items,
  }));
  const checked = assertSucceeds(updateDoc(cached, { checkedItems: arrayUnion('Kuscheltier') }));
  try {
    assert.equal((await getDocFromCache(cached)).metadata.hasPendingWrites, true);
    assert.deepEqual((await getDocFromCache(cached)).data().checkedItems, ['Kuscheltier']);
    await assertSucceeds(updateDoc(packingTemplateRef(db), { items: ['Jacke'], version: 1 }));
    await assertSucceeds(deleteDoc(packingTemplateRef(db)));
  } finally {
    await enableNetwork(a);
    await Promise.all([started, checked]);
  }
  assert.deepEqual((await getDoc(packingOutingRef(db))).data(), packingOuting);
  assert.deepEqual((await getDoc(packingOutingRef(db, 'offline-start'))).data(), {
    ...packingOuting, checkedItems: ['Kuscheltier'],
  });
  for (const [index, fields] of [
    { items: [''] }, { checkedItems: ['Kuscheltier'] }, { archived: true },
    { startedMillis: 0 }, { templateName: '' }, { extra: 'unexpected' },
  ].entries()) {
    await assertFails(setDoc(packingOutingRef(db, `invalid-${index}`), { ...packingOuting, ...fields }));
  }
});

test('concurrent packing checks merge, and archiving freezes the outing and its progress', async () => {
  const a = packingOutingRef(dbFor('parent-a')), b = packingOutingRef(dbFor('parent-b'));
  await assertSucceeds(setDoc(a, packingOuting));
  await Promise.all([
    assertSucceeds(updateDoc(a, { checkedItems: arrayUnion('Kuscheltier') })),
    assertSucceeds(updateDoc(b, { checkedItems: arrayUnion('Zahnbürste') })),
  ]);
  assert.deepEqual(new Set((await getDoc(b)).data().checkedItems), new Set(['Kuscheltier', 'Zahnbürste']));
  await assertSucceeds(updateDoc(a, { checkedItems: arrayRemove('Kuscheltier') }));
  await assertFails(updateDoc(a, { checkedItems: arrayUnion('Nicht auf der Liste') }));
  await assertFails(updateDoc(a, { checkedItems: ['Zahnbürste', 'Zahnbürste'] }));
  await assertFails(updateDoc(a, { items: ['Zahnbürste'] }));
  await assertFails(updateDoc(a, { name: 'Ein anderer Ausflug' }));
  await assertFails(updateDoc(a, { archived: true, checkedItems: [] }));
  await assertSucceeds(updateDoc(b, { archived: true }));
  await assertFails(updateDoc(a, { checkedItems: arrayRemove('Zahnbürste') }));
  await assertFails(updateDoc(a, { archived: false }));
  await assertFails(deleteDoc(a));
  assert.deepEqual((await getDoc(a)).data(), {
    ...packingOuting, checkedItems: ['Zahnbürste'], archived: true,
  });
});
