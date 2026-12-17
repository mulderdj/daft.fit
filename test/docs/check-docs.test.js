/**
 * @jest-environment node
 */
// scripts/check-docs.mjs on small repositories made for the purpose: it must pass on
// right docs and fail on each kind of mistake.
const {execFileSync, spawnSync} = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const SCRIPT = path.join(__dirname, '..', '..', 'scripts', 'check-docs.mjs');
const HEADER = '<!-- audience: contributor | sources: src/a.js | checked: 2026-01-02 -->\n';
const BASE = {
    'package.json': '{"scripts": {"build": "x", "test:daft": "x"}}',
    'README.md': '# Home\n\n[docs](docs/README.md)\n',
    'docs/README.md': `${HEADER}# Docs\n\n[page](page.md#two-words)\n`,
    'docs/page.md': `${HEADER}# Page\n\n## Two words\n`,
    '.gitignore': 'src/out/\n',
    'src/a.js': '1;\n',
    'src/b.js': '1;\n',
    'a.png': 'x',
    'b.png': 'x',
};
const made = [];

function repo(changes = {}, later = {}) {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'check-docs-'));
    made.push(dir);
    for(const [name, text] of Object.entries({...BASE, ...changes})) {
        if(text === null) continue;
        fs.mkdirSync(path.dirname(path.join(dir, name)), {recursive: true});
        fs.writeFileSync(path.join(dir, name), text);
    }
    // the hook or CI that runs the tests may have set GIT_DIR and the like
    const env = {
        ...Object.fromEntries(Object.entries(process.env).filter(([k]) => !k.startsWith('GIT_'))),
        // nor the hooks and settings of whoever runs them
        GIT_CONFIG_GLOBAL: os.devNull, GIT_CONFIG_NOSYSTEM: '1',
    };
    const commit = date => {
        const git = (...a) => execFileSync('git', a, {cwd: dir, env: {...env, GIT_COMMITTER_DATE: date, GIT_AUTHOR_DATE: date}});
        git('init', '-q');
        git('add', '-A');
        git('-c', 'user.name=t', '-c', 'user.email=t@example.org', 'commit', '-qm', 'x');
    };
    commit('2026-01-01T12:00:00Z');
    if(Object.keys(later).length) {
        for(const [name, text] of Object.entries(later)) fs.writeFileSync(path.join(dir, name), text);
        commit('2026-01-05T12:00:00Z');
    }
    return {dir, env};
}

function run(changes, args = [], later) {
    const {dir, env} = repo(changes, later);
    const r = spawnSync(process.execPath, [SCRIPT, '--root', dir, ...args], {encoding: 'utf8', env});
    return {code: r.status, out: r.stdout + r.stderr};
}

const page = body => ({'docs/page.md': `${HEADER}# Page\n\n## Two words\n\n${body}\n`});

afterAll(() => {
    for(const dir of made) fs.rmSync(dir, {recursive: true, force: true});
});

describe('docs check', () => {
    test('passes on right docs', () => {
        const r = run(page([
            '[a](../src/a.js) [b](../src) [web](https://example.org/x) [self](#two-words) [ref][r]',
            '',
            '[r]: README.md',
            '',
            '`src/a.js:12` `./src/a.js#L4` `src/{a, b}.js` `src/*.js` `src/` `src/<name>.js` `src/out` `src/out/`',
            '`b.js` `other/thing` `npm run test:daft` `npm run test:*` and npm run commands in general.',
            '',
            '<!-- [x](gone.md) --> \\[x\\](gone.md) [t](page.md (title)) <img srcset="../a.png 1x, ../b.png 2x" src=../a.png>',
            '',
            '10. step',
            '',
            '    ```md',
            '    [x](gone.md) `src/gone.js`',
            '    ```',
            '',
            '```sh',
            '[not a link](nowhere.md) `src/none.js`',
            '```',
        ].join('\n')));
        expect(r.out).toContain('0 errors, 0 warnings');
        expect(r.code).toBe(0);
    });

    test.each([
        ['a missing file', '[x](gone.md)', "docs/page.md:6  link to a file that doesn't exist: gone.md"],
        ['a missing picture', '<img src="img/gone.png">', "link to a file that doesn't exist: img/gone.png"],
        ['a missing anchor', '[x](README.md#nothing)', 'no heading for the anchor: README.md#nothing'],
        ['a link in a reference', '[x][y]\n\n[y]: gone.md', "link to a file that doesn't exist: gone.md"],
        ['a missing path', '`src/gone.js:3`', "path that doesn't exist: src/gone.js"],
        ['one missing path of two', '`src/{a,gone}.js`', "path that doesn't exist: src/gone.js"],
        ['a pattern that finds nothing', '`src/*.css`', "path that doesn't exist: src/*.css"],
        ['a missing path given short', '`ble/gone.js`', "path that doesn't exist: ble/gone.js"],
        ['a folder link without that anchor', '[x](./#nothing)', 'no heading for the anchor: ./#nothing'],
        ['one missing picture of two', '<img srcset="../a.png 1x, gone.png 2x">', "doesn't exist: gone.png"],
        ['a mistake after a block in a list', '1. ```sh\n   ls\n   ```\n\n[x](gone.md)', 'docs/page.md:10  link to'],
        ['a mistake after code that wraps', '`a\nb` [x](gone.md) `src/a.js`', 'docs/page.md:7  link to'],
        ['a block that is never closed', '```sh\nls', 'docs/page.md:6  code block that is never closed'],
        ['a missing script', '```sh\nnpm run gone\n```', 'no such script: npm run gone'],
    ])('fails on %s', (_, body, message) => {
        const r = run(page(body));
        expect(r.out).toContain(message);
        expect(r.code).toBe(1);
    });

    test.each([
        ['no header', '# Page\n\n## Two words\n', 'no page header'],
        ['an unknown audience', `${HEADER.replace('contributor', 'everyone')}## Two words\n`, 'audience is one or more of'],
        ['a source that is gone', `${HEADER.replace('a.js', 'gone.js')}## Two words\n`, "source that doesn't exist: src/gone.js"],
        ['a date in the future', `${HEADER.replace('2026', '2962')}## Two words\n`, 'checked is in the future'],
        ['a date that is none', `${HEADER.replace('01-02', '02-31')}## Two words\n`, 'checked is a date'],
    ])('fails on a page with %s', (_, text, message) => {
        const r = run({'docs/page.md': text});
        expect(r.out).toContain(message);
        expect(r.code).toBe(1);
    });

    test.each([
        ['## The `<id>` field', 'the-id-field'],
        ['## _Very_ important', 'very-important'],
        ['## `snake_case` and other_case', 'snake_case-and-other_case'],
        ['## See [the app][app]', 'see-the-app'],
        ['## Één – §1.5: "quoted"', 'één--15-quoted'],
        ['## Same\n\n## Same', 'same-1'],
        ['Underlined\n---', 'underlined'],
        ['<a id="by-hand"></a>', 'by-hand'],
    ])('finds the anchor of %s', (heading, anchor) => {
        expect(run(page(`[x](#${anchor})\n\n${heading}`)).out).toContain('0 errors');
    });

    test('a heading in a comment or a code block is no anchor', () => {
        const r = run(page('[x](#old) [y](#shell)\n\n<!--\n## Old\n-->\n\n```sh\r\n# shell\r\n```'));
        expect(r.out).toContain('2 errors');
    });

    test('old docs: only links are checked', () => {
        const old = 'docs/superpowers/old.md';
        expect(run({[old]: '`src/gone.js` npm run gone'}).code).toBe(0);
        expect(run({[old]: '[x](gone.md)'}).code).toBe(1);
    });

    test('archived pages say so', () => {
        const old = 'docs/archive/old.md';
        expect(run({[old]: '> Archived. See [docs](../README.md).\n\n`src/gone.js`'}).code).toBe(0);
        expect(run({[old]: '# Old'}).out).toContain('says "Archived"');
    });

    test('warns about pages and pictures nobody links to', () => {
        const r = run({'docs/lost.md': `${HEADER}# Lost\n`, 'docs/img/lost.png': 'x'});
        expect(r.out).toContain("docs/lost.md:1  can't be reached from docs/README.md");
        expect(r.out).toContain('docs/img/lost.png  picture that no page uses');
        expect(r.code).toBe(0);
    });

    test('--stale lists pages whose sources changed later, and never fails', () => {
        const late = run({}, ['--stale'], {'src/a.js': '2;\n'});
        expect(late.out).toContain('docs/page.md  checked 2026-01-02');
        expect(late.out).toContain('src/a.js  changed 2026-01-05');
        expect(late.code).toBe(0);
        expect(run({}, ['--stale']).out).toContain('No page is older than its sources');
        // a page that changed in the same commit
        const together = {'src/a.js': '2;\n', 'docs/page.md': `${HEADER}# Page 2\n`, 'docs/README.md': `${HEADER}# Docs 2\n`};
        expect(run({}, ['--stale'], together).out).toContain('No page is older than its sources');
    });
});
