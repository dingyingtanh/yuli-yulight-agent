import test from 'node:test';
import assert from 'node:assert/strict';
import { adjacentProject, updateProjectList } from '../src/projects.ts';

const projects = ['a', 'b', 'c'].map((id) => ({ id, title: '生成图片', revision: 2 }));

test('deleting the open project selects its next neighbor, then the previous one, then an empty canvas', () => {
  assert.equal(adjacentProject(projects, 'b'), projects[2]);
  assert.equal(adjacentProject(projects, 'c'), projects[1]);
  assert.equal(adjacentProject([projects[0]], 'a'), undefined);
});

test('a late edit response cannot restore a deleted project or overwrite a newer revision', () => {
  const remaining = projects.slice(1);
  assert.deepEqual(updateProjectList(remaining, projects[0]), remaining);
  assert.deepEqual(updateProjectList(remaining, { ...projects[1], revision: 1 }), remaining);
  const edited = { ...projects[1], revision: 3 };
  assert.deepEqual(updateProjectList(remaining, edited), [edited, projects[2]]);
});
