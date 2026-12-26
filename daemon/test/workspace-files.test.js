import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import net from 'node:net';
import path from 'node:path';
import { after, before, describe, test } from 'node:test';
import { addConversation, agyLog, appendSteps, createDatabase, resetAgy, startDaemon, waitFor } from './helpers/harness.js';

const { stripUserRequestTags } = await import('../src/store.js');
const { findMentionedFiles, normalizeQuery, searchWorkspaceFiles } = await import('../src/workspace-files.js');

const NFD = 'Tür'.normalize('NFD');

function folder(files = {}, parent = home) {
  const dir = fs.mkdtempSync(path.join(parent, 'ws-'));
  for (const [name, content] of Object.entries(files)) {
    fs.mkdirSync(path.dirname(path.join(dir, name)), { recursive: true });
    fs.writeFileSync(path.join(dir, name), content);
  }
  return dir;
}

const git = (cwd, ...args) => execFileSync('git', ['-c', 'user.name=t', '-c', 'user.email=t@example.invalid', ...args], {
  cwd, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'],
});

/** A repository in which everything has been committed. */
function repository(files) {
  const dir = folder(files);
  git(dir, 'init', '-b', 'main');
  git(dir, 'add', '-A');
  git(dir, 'commit', '-m', 'init');
  return dir;
}

const search = async (dir, query = '', limit) => (await searchWorkspaceFiles(dir, query, limit)).files.map((f) => f.path);
/** Makes everything that is remembered so far too old. */
function expireListings(t) {
  const now = Date.now();
  t.mock.method(Date, 'now', () => now + 16_000);
}
const names = (count, name) => Object.fromEntries(Array.from({ length: count }, (_, i) => [name(i), '']));

describe('in a git repository', () => {
  test('finds tracked and new files, their folders, and nothing that is ignored', async () => {
    const dir = repository({ '.gitignore': 'dist/\n*.log\n', 'src/alpha.txt': '', '.github/alpha.yml': '' });
    fs.mkdirSync(path.join(dir, 'dist'));
    fs.writeFileSync(path.join(dir, 'dist', 'alpha.js'), '');
    fs.writeFileSync(path.join(dir, 'alpha.log'), '');
    fs.writeFileSync(path.join(dir, 'alpha-new.txt'), '');
    assert.deepEqual((await search(dir, 'alpha')).sort(), ['.github/alpha.yml', 'alpha-new.txt', 'src/alpha.txt']);
    assert.deepEqual(await searchWorkspaceFiles(dir, 'src'), {
      files: [{ path: 'src/', kind: 'directory' }, { path: 'src/alpha.txt', kind: 'file' }], truncated: false,
    });
    assert.ok(!(await search(dir)).some((file) => file.startsWith('.git/')));
  });

  test('an empty query starts with what has changed last, then the top level', async () => {
    const dir = repository({ 'z/old.txt': '', 'z/staged.txt': '', 'z/edited.txt': '', 'z/deleted.txt': '', 'readme.md': '' });
    fs.writeFileSync(path.join(dir, 'z', 'staged.txt'), 'staged');
    git(dir, 'add', '-A');
    fs.writeFileSync(path.join(dir, 'z', 'edited.txt'), 'edited');
    fs.writeFileSync(path.join(dir, 'z', 'new.txt'), 'new');
    fs.rmSync(path.join(dir, 'z', 'deleted.txt'));
    ['staged.txt', 'new.txt', 'edited.txt'].forEach((name, i) => fs.utimesSync(path.join(dir, 'z', name), 1000 + i, 1000 + i));
    assert.deepEqual(await search(dir), ['z/edited.txt', 'z/new.txt', 'z/staged.txt', 'z/', 'readme.md']);
    assert.deepEqual(await search(dir, 'deleted'), [], 'still in the index, but gone');
    // Below the root of the repository, paths belong to the folder of the session
    assert.deepEqual((await search(path.join(dir, 'z'))).slice(0, 3), ['edited.txt', 'new.txt', 'staged.txt']);
  });

  test('changes are found before the first commit', async () => {
    const dir = folder({ 'a/first.txt': '' });
    git(dir, 'init');
    git(dir, 'add', '-A');
    assert.deepEqual(await search(dir), ['a/first.txt', 'a/']);
  });

  test('a folder that the repository around it ignores is still searched', async () => {
    const dir = repository({ '.gitignore': 'scratch/\n' });
    fs.mkdirSync(path.join(dir, 'scratch', 'x'), { recursive: true });
    fs.writeFileSync(path.join(dir, 'scratch', 'x', 'note.txt'), '');
    assert.deepEqual(await search(path.join(dir, 'scratch'), 'note'), ['x/note.txt']);
  });

  test('a repository inside is a folder', async () => {
    const dir = repository({ 'a.txt': '' });
    fs.mkdirSync(path.join(dir, 'inner'));
    git(path.join(dir, 'inner'), 'init');
    fs.writeFileSync(path.join(dir, 'inner', 'b.txt'), '');
    assert.deepEqual((await searchWorkspaceFiles(dir, 'inner')).files, [{ path: 'inner/', kind: 'directory' }]);
  });

  test('a listing is shared by the queries that follow each other', async (t) => {
    const dir = repository({ 'a.txt': '' });
    await search(dir, 'a');
    fs.writeFileSync(path.join(dir, 'a-later.txt'), '');
    assert.deepEqual(await search(dir, 'a'), ['a.txt']);
    expireListings(t);
    assert.deepEqual(await search(dir, 'a'), ['a.txt', 'a-later.txt']);
  });

  test('50,000 files are searched and cut to 30', async () => {
    const dir = repository({ 'seed.txt': '' });
    const blob = git(dir, 'hash-object', '-w', 'seed.txt').trim();
    const index = Array.from({ length: 50_100 }, (_, i) => `100644 ${blob}\tmany/d${i % 100}/file${i}.txt\n`).join('');
    execFileSync('git', ['update-index', '--index-info'], { cwd: dir, input: index });
    for (const i of Array(40).keys()) {
      fs.mkdirSync(path.join(dir, 'many', `d${i}`), { recursive: true });
      fs.writeFileSync(path.join(dir, 'many', `d${i}`, `file${i}.txt`), '');
    }
    // On a machine that is too busy for git to answer in time, a smaller listing stands in until it expires
    const found = await waitFor(async () => {
      const result = await searchWorkspaceFiles(dir, 'file', '999');
      return result.files.length === 30 && result;
    }, 'the listing of git', 60_000);
    assert.equal(found.truncated, true);
    assert.deepEqual(await search(dir, 'file17.txt'), ['many/d17/file17.txt']);
  });
});

describe('names', () => {
  test('are ranked: beginning of the name, within it, within the path, scattered letters', async () => {
    const dir = folder({
      'deep/er/map.js': '', 'map-view.js': '', 'bitmap.js': '', 'maps/readme.md': '', 'my-app.js': '', 'other.js': '',
    });
    assert.deepEqual(await search(dir, 'map'), ['maps/', 'map-view.js', 'deep/er/map.js', 'bitmap.js', 'maps/readme.md', 'my-app.js']);
    assert.deepEqual(await search(dir, 'MAP', '2'), ['maps/', 'map-view.js']);
    assert.equal((await searchWorkspaceFiles(dir, 'map', 2)).truncated, true);
    assert.deepEqual(await search(dir, 'nothing like it'), []);
  });

  test('a query with a folder looks into that folder first', async () => {
    const dir = folder({ 'src/a/deep.js': '', 'src/zeta.js': '', 'lib/src/alpha.js': '', 'src.txt': '' });
    assert.deepEqual(await search(dir, 'src/'), ['src/a/', 'src/zeta.js', 'src/a/deep.js', 'lib/src/', 'lib/src/alpha.js']);
    assert.deepEqual((await search(dir, 'src/z'))[0], 'src/zeta.js');
    assert.deepEqual((await search(dir, './src/z'))[0], 'src/zeta.js');
    // A file is still there once its path is complete; only a folder gives way to what is in it
    assert.deepEqual(await search(dir, 'src/zeta.js'), ['src/zeta.js']);
    assert.deepEqual(await search(dir, 'SRC/A/deep.js'), ['src/a/deep.js']);
    assert.deepEqual(await search(dir, 'src/a/'), ['src/a/deep.js']);
  });

  test('match whatever their Unicode form, accents and Turkish case', async () => {
    const dir = repository({ 'çalışma günlüğü.txt': '', [`${NFD}kçe.txt`]: '', 'IĞDIR.txt': '', 'İzmir.txt': '' });
    // On macOS, git enables core.precomposeUnicode by default so git ls-files returns NFC (which APFS opens identically)
    const nfdReturned = process.platform === 'darwin' ? `${NFD}kçe.txt`.normalize('NFC') : `${NFD}kçe.txt`;
    const expected = {
      çalış: 'çalışma günlüğü.txt', calisma: 'çalışma günlüğü.txt', 'günlüğü': 'çalışma günlüğü.txt',
      [`${NFD}k`]: nfdReturned, Türk: nfdReturned, ığdır: 'IĞDIR.txt', izmir: 'İzmir.txt', İZM: 'İzmir.txt',
    };
    for (const [query, file] of Object.entries(expected)) {
      const found = await search(dir, query);
      // Must match and be openable on this file system
      assert.deepEqual(found, [file], query);
      assert.ok(fs.existsSync(path.join(dir, found[0])), query);
    }
  });

  test('use "/" on every platform', () => {
    assert.equal(normalizeQuery('.\\Src\\Al', 'win32'), 'src/al');
    assert.equal(normalizeQuery('a\\b', 'linux'), 'a\\b', 'part of a name there');
    assert.equal(normalizeQuery('x'.repeat(5000)).length, 200);
  });
});

describe('outside of a repository', () => {
  test('hidden folders and node_modules are skipped, and links are not followed', async () => {
    const dir = folder({ '.cache/note.txt': '', 'node_modules/note.txt': '', 'a/node_modules/note.txt': '', 'a/note.txt': '', '.note': '' });
    fs.symlinkSync(path.join(dir, 'a'), path.join(dir, 'loop'));
    fs.symlinkSync(dir, path.join(dir, 'a', 'up'));
    assert.deepEqual((await search(dir, 'note')).sort(), ['.note', 'a/note.txt']);
    assert.deepEqual((await searchWorkspaceFiles(dir, 'loop')).files, [{ path: 'loop/', kind: 'directory' }]);
  });

  test('stops at a depth of 6', async () => {
    const dir = folder({ '1/2/3/4/5/deep.txt': '', '1/2/3/4/5/6/deeper.txt': '' });
    assert.deepEqual(await search(dir, 'deep'), ['1/2/3/4/5/deep.txt']);
  });

  test('stops after 20,000 entries and says so', async () => {
    const dir = folder({ 'near.txt': '', ...names(20_050, (i) => `big/f${i}`) });
    const found = await searchWorkspaceFiles(dir, 'near');
    assert.deepEqual(found, { files: [{ path: 'near.txt', kind: 'file' }], truncated: true });
  });

  test('of the home folder, and folders around it, only the top level is listed', async () => {
    fs.mkdirSync(path.join(home, 'top-folder'));
    fs.writeFileSync(path.join(home, 'top-folder', 'top-nested.txt'), '');
    fs.writeFileSync(path.join(home, 'top-file.txt'), '');
    assert.deepEqual((await search(home, 'top-')).sort(), ['top-file.txt', 'top-folder/']);
    assert.ok(!(await search(path.dirname(home), 'top-file')).some((file) => file.endsWith('top-file.txt')));
  });

  test('only files and folders count, and a folder that is gone has none', async () => {
    const dir = folder({ 'x.txt': '' });
    const server = net.createServer().listen(path.join(dir, 'x.sock'));
    await new Promise((resolve) => { server.once('listening', resolve); });
    assert.deepEqual(await search(dir, 'x'), ['x.txt']);
    await new Promise((resolve) => { server.close(resolve); });
    assert.equal(await searchWorkspaceFiles(path.join(dir, 'gone'), ''), null);
    assert.equal(await searchWorkspaceFiles(path.join(dir, 'x.txt'), ''), null);
    assert.equal(await searchWorkspaceFiles('', ''), null);
  });
});

describe('what the phone must not see', () => {
  test('links that lead out of the folder are left out, in a repository as well', async (t) => {
    const outside = folder({ 'secret-plan.txt': '' }, path.dirname(home));
    t.after(() => fs.rmSync(outside, { recursive: true, force: true }));
    const links = (dir) => {
      fs.symlinkSync(path.join(outside, 'secret-plan.txt'), path.join(dir, 'plan-out.txt'));
      fs.symlinkSync(outside, path.join(dir, 'plan-folder'));
      fs.symlinkSync(path.join(dir, 'missing'), path.join(dir, 'plan-broken'));
      fs.symlinkSync('plan.txt', path.join(dir, 'plan-inside.txt'));
    };
    const plain = folder({ 'plan.txt': '' });
    links(plain);
    const repo = repository({ 'plan.txt': '' });
    links(repo);
    git(repo, 'add', '-A');
    for (const dir of [plain, repo]) {
      assert.deepEqual((await search(dir, 'plan')).sort(), ['plan-inside.txt', 'plan.txt']);
      assert.deepEqual((await search(dir, '')).sort(), ['plan-inside.txt', 'plan.txt']);
      for (const query of ['../', '..', outside, '/etc/hosts', '~/.ssh']) assert.deepEqual(await search(dir, query), [], query);
    }
  });

  test('credentials are left out, wherever the session runs', async () => {
    for (const file of ['.ssh/id_key', '.config/grawd/key.json', '.config/app/key.json', '.netrc']) {
      fs.mkdirSync(path.dirname(path.join(home, file)), { recursive: true });
      fs.writeFileSync(path.join(home, file), '');
    }
    const project = folder({ 'my-key.txt': '' });
    fs.symlinkSync(path.join(home, '.ssh'), path.join(project, 'key-folder'));
    fs.symlinkSync(path.join(home, '.ssh', 'id_key'), path.join(project, 'key-file'));
    assert.deepEqual(await search(project, 'key'), ['my-key.txt']);
    assert.deepEqual(await search(path.join(home, '.ssh'), ''), []);
    assert.deepEqual(await search(path.join(home, '.config'), 'key'), ['app/key.json']);
    assert.deepEqual(await search(home, 'netrc'), []);
  });

  test('credentials are left out of a home folder that is a repository itself', async (t) => {
    const files = ['.ssh/id_key', '.config/grawd/key.json', '.config/app/key.json'];
    for (const file of files) {
      fs.mkdirSync(path.dirname(path.join(home, file)), { recursive: true });
      fs.writeFileSync(path.join(home, file), '');
    }
    git(home, 'init');
    t.after(() => fs.rmSync(path.join(home, '.git'), { recursive: true }));
    git(home, 'add', '-f', ...files);
    expireListings(t);
    assert.deepEqual(await search(home, '.config/'), ['.config/app/', '.config/app/key.json']);
    assert.deepEqual(await search(home, 'id_key'), []);
  });
});

describe('GET /api/sessions/:id/files', () => {
  let daemon;
  before(async () => {
    createDatabase();
    resetAgy();
    daemon = await startDaemon();
  });
  after(() => daemon.close());

  test('searches the folder of the session, and only that one', async () => {
    const mine = folder({ 'src/alpha beta.txt': '' });
    const other = folder({ 'src/alpha-other.txt': '' });
    const url = `/api/sessions/${addConversation({ cwd: mine })}/files`;
    const found = await daemon.get(`${url}?q=${encodeURIComponent('alpha b')}&cwd=${encodeURIComponent(other)}&path=${encodeURIComponent(other)}`);
    assert.equal(found.status, 200);
    assert.deepEqual(found.body, { files: [{ path: 'src/alpha beta.txt', kind: 'file' }], truncated: false });
    assert.deepEqual((await daemon.get(url)).body.files, [{ path: 'src/', kind: 'directory' }]);
    assert.equal((await daemon.get(`${url}?q=alpha&limit=nonsense`)).body.files.length, 1);
    assert.equal((await daemon.get(`${url}?q=alpha&limit=-5`)).status, 200);
    assert.equal((await daemon.get(`${url}?q=alpha`, { auth: false })).status, 401);
    assert.equal((await daemon.post(url)).status, 404);
  });

  test('a session that is unknown, or whose folder is gone, is not confused with a daemon that has no such route', async () => {
    const gone = folder();
    const id = addConversation({ cwd: gone });
    fs.rmdirSync(gone);
    for (const session of [id, crypto.randomUUID()]) {
      const refused = await daemon.get(`/api/sessions/${session}/files?q=a`);
      assert.deepEqual([refused.status, refused.body.code], [409, 'session_folder_missing']);
    }
    assert.equal((await daemon.get('/api/sessions/..%2F..%2Fetc/files?q=a')).status, 404);
  });

  test('a mentioned file reaches agy acp as a link, the text stays as it was typed', async () => {
    const cwd = folder({ 'my docs/a b.txt': '' });
    const id = addConversation({ cwd });
    const client = await daemon.connect();
    const text = 'compare @my docs/a b.txt with me@example.com';
    assert.equal((await daemon.post(`/api/sessions/${id}/prompt`, { text })).status, 202);
    const sent = await waitFor(() => agyLog('rpc').find((e) => e.method === 'session/prompt'), 'the prompt');
    assert.deepEqual(sent.params.prompt, [
      { type: 'text', text },
      { type: 'text', text: '\n\n' },
      { type: 'resource_link', uri: `file://${encodeURI(cwd)}/my%20docs/a%20b.txt`, name: 'my docs/a b.txt' },
    ]);
    assert.equal((await client.next('turn_started')).userText, text);

    // As agy 1.5.32 records it
    const recorded = `${text}\n\n@[${cwd}/my docs/a b.txt]`;
    appendSteps(id, [{ step_index: 0, type: 'USER_INPUT', source: 'USER_EXPLICIT', content: `<USER_REQUEST>\n${recorded}\n</USER_REQUEST>` }]);
    const { messages } = (await daemon.get(`/api/sessions/${id}`)).body;
    assert.equal(messages.find((m) => m.role === 'user').text, text);
    client.ws.close();
  });
});

describe('mentions in a prompt', () => {
  let cwd;
  const mentioned = async (text) => (await findMentionedFiles(cwd, text)).map((link) => link.name);
  before(() => {
    cwd = folder({ 'src/a.txt': '', 'src/c# 100%25 [x].txt': '', 'my dir/my file.txt': '', 'çalışma.txt': '', 'b.txt': '' });
    fs.symlinkSync('/etc', path.join(cwd, 'etc'));
    fs.symlinkSync(path.join(home, '.ssh'), path.join(cwd, 'keys'));
  });

  test('are found with spaces, punctuation and brackets', async () => {
    const cases = {
      'look at @src/a.txt please': ['src/a.txt'],
      '@src/a.txt, @b.txt. And\n@çalışma.txt': ['src/a.txt', 'b.txt', 'çalışma.txt'],
      'see @my dir/my file.txt and @my dir/': ['my dir/my file.txt', 'my dir/'],
      'see @[my dir/my file.txt], @./b.txt': ['my dir/my file.txt', 'b.txt'],
      'twice @b.txt @b.txt': ['b.txt'],
      '@src/c# 100%25 [x].txt?': ['src/c# 100%25 [x].txt'],
      'only @src, me@b.txt, @nobody, @ b.txt, (@b.txt), @./, @src/../b.txt': [],
    };
    for (const [text, expected] of Object.entries(cases)) assert.deepEqual(await mentioned(text), expected, text);
    const [link] = await findMentionedFiles(cwd, '@src/c# 100%25 [x].txt');
    assert.equal(decodeURIComponent(new URL(link.uri).pathname), `${cwd}/src/c# 100%25 [x].txt`);
  });

  test('never lead out of the folder or to credentials', async () => {
    fs.mkdirSync(path.join(home, '.ssh'), { recursive: true });
    fs.writeFileSync(path.join(home, '.ssh', 'id_key'), '');
    assert.deepEqual(await mentioned('@/etc/hosts @../ @etc/hosts @etc/ @keys/id_key @keys/'), []);
    assert.deepEqual((await findMentionedFiles(home, '@.ssh/id_key')), []);
  });

  test('two prompts at the same time do not mix', async () => {
    const both = await Promise.all([mentioned('@src/a.txt and @b.txt'), mentioned('@b.txt'), mentioned('x @çalışma.txt')]);
    assert.deepEqual(both, [['src/a.txt', 'b.txt'], ['b.txt'], ['çalışma.txt']]);
  });

  test('a long text without files is no burden', async () => {
    const started = Date.now();
    assert.deepEqual(await mentioned('@a '.repeat(200_000)), []);
    assert.ok(Date.now() - started < 20_000); // Took minutes when every "@" kept the rest of the text
  });

  test('only the links that Grawd added are taken off the text', () => {
    const cases = {
      'see @src/a.txt\n\n@[/w/src/a.txt]': 'see @src/a.txt',
      'see @src/ and @b.txt\n\n@[/w/src]\n@[/w/b.txt]': 'see @src/ and @b.txt',
      'see @[my a.txt]\n\n@[/w/my a.txt]': 'see @my a.txt',
      'see @src/a.txt\n\n@[C:\\w\\src\\a.txt]': 'see @src/a.txt',
      'see @src/[x].txt\n\n@[/w/src/[x].txt]': 'see @src/[x].txt',
      'typed on the PC\n\n@[/w/src/a.txt]': 'typed on the PC\n\n@/w/src/a.txt',
      '@[src/a.txt]': '@src/a.txt',
      'see @a.txt\n@[/w/a.txt]': 'see @a.txt\n@/w/a.txt',
    };
    for (const [recorded, shown] of Object.entries(cases)) {
      assert.equal(stripUserRequestTags(`<USER_REQUEST>\n${recorded}\n</USER_REQUEST>`), shown, recorded);
    }
  });
});
