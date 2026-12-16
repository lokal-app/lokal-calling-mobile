import assert from 'node:assert/strict';
import test from 'node:test';

import { DemoUsers } from './DemoUsers.ts';

test('users keep the CMP pairs and custom partners across a restart', () => {
  const users = new DemoUsers();
  assert.equal(users.partnerOf('1003'), '1004');
  users.add('2001', 'Asha');
  users.choosePartner('1001', '2001');
  const restored = new DemoUsers(users.saved());
  assert.equal(restored.partnerOf('1001'), '2001');
  assert.equal(restored.nameOf('2001'), 'Asha');
  restored.remove('2001');
  assert.equal(restored.partnerOf('1001'), '1002');
});

test('built-in users cannot be removed or duplicated', () => {
  const users = new DemoUsers();
  assert.throws(() => users.add(' 1001 ', 'Other'), /already exists/);
  assert.throws(() => users.add(' ', 'Empty'), /user ID/);
  users.remove('1001');
  assert.equal(users.list().length, 4);
});

test('a user named like a built-in property gets a real partner, and keeps a saved one', () => {
  const users = new DemoUsers();
  users.add('toString', 'Odd');
  users.add('__proto__', 'Odder');
  assert.equal(users.partnerOf('toString'), '1001');
  users.choosePartner('__proto__', '1002');
  assert.equal(new DemoUsers(JSON.parse(JSON.stringify(users.saved()))).partnerOf('__proto__'), '1002');
});
