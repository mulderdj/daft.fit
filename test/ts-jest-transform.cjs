const babel = require('@babel/core');

function findBlockEnd(src, startIdx) {
    let depth = 0;
    let inString = null;
    let escaped = false;
    for (let i = startIdx; i < src.length; i++) {
        const ch = src[i];
        if (inString) {
            if (escaped) {
                escaped = false;
            } else if (ch === '\\') {
                escaped = true;
            } else if (ch === inString) {
                inString = null;
            }
            continue;
        }
        if (ch === '"' || ch === "'" || ch === '`') {
            inString = ch;
            continue;
        }
        if (ch === '{') depth++;
        else if (ch === '}') {
            depth--;
            if (depth === 0) return i + 1;
        }
    }
    return src.length;
}

function stripTypeDeclarations(src) {
    let out = '';
    let i = 0;
    while (i < src.length) {
        const lineStart = i === 0 || src[i - 1] === '\n';
        const rest = src.slice(i);

        // Strip `import type ...;`
        if (lineStart && /^\s*import\s+type\s+/.test(rest)) {
            const semi = src.indexOf(';', i);
            i = semi >= 0 ? semi + 1 : src.length;
            continue;
        }

        // Strip `export interface Name ... { ... }` or `interface Name ... { ... }`
        const ifaceMatch = lineStart && rest.match(/^\s*(?:export\s+)?interface\s+[A-Za-z0-9_$]+(?:\s*<[^>]*>)?(?:\s+extends\s+[^{]+)?\s*\{/);
        if (ifaceMatch) {
            const braceIdx = i + ifaceMatch[0].length - 1;
            i = findBlockEnd(src, braceIdx);
            continue;
        }

        // Strip `export type Name ... = ...;` (including multi-line object unions ending with `;`)
        const typeMatch = lineStart && rest.match(/^\s*(?:export\s+)?type\s+[A-Za-z0-9_$]+(?:\s*<[^>]*>)?\s*=/);
        if (typeMatch) {
            let j = i + typeMatch[0].length;
            let braceDepth = 0;
            let parenDepth = 0;
            let bracketDepth = 0;
            let strQuote = null;
            let esc = false;
            while (j < src.length) {
                const c = src[j];
                if (strQuote) {
                    if (esc) esc = false;
                    else if (c === '\\') esc = true;
                    else if (c === strQuote) strQuote = null;
                    j++;
                    continue;
                }
                if (c === '"' || c === "'" || c === '`') { strQuote = c; j++; continue; }
                if (c === '{') braceDepth++;
                else if (c === '}') braceDepth--;
                else if (c === '(') parenDepth++;
                else if (c === ')') parenDepth--;
                else if (c === '[') bracketDepth++;
                else if (c === ']') bracketDepth--;
                else if (c === ';' && braceDepth === 0 && parenDepth === 0 && bracketDepth === 0) {
                    j++;
                    break;
                }
                j++;
            }
            i = j;
            continue;
        }

        out += src[i++];
    }
    return out;
}

function stripTypeScriptSyntax(code) {
    let out = stripTypeDeclarations(code)
        .replace(/,\s*type\s+[A-Za-z0-9_$]+/g, '')
        .replace(/\{\s*type\s+([A-Za-z0-9_$]+)\s*\}/g, '{ $1 }')
        .replace(/\s+as\s+const\b/g, '')
        .replace(/\s+(?:as|satisfies)\s+[A-Za-z0-9_$.<>[\]|&]+(?=\s*[;,)\]}\n])/g, '')
        .replace(/^\s*(?:public|private|protected)\s+(?:readonly\s+)?[A-Za-z0-9_$]+\??(?:\s*:[^;=]+)?;\s*$/gm, '')
        .replace(/^\s*readonly\s+[A-Za-z0-9_$]+\??(?:\s*:[^;=]+)?;\s*$/gm, '')
        .replace(/\b(?:public|private|protected|readonly)\s+/g, '')
        // Strip `: Type[]` / `: Array<Type>` / `: Foo<Bar>` / `: Union | Type` before `,`, `)`, `=`, `;`, or newline (NOT before `[` or `{` so object/array literals stay intact!)
        .replace(/\)\s*:\s*[A-Za-z0-9_$.<>|&\s]+?(?=\s*[{=])/g, ')')
        .replace(/([A-Za-z0-9_$]+)\??\s*:\s*(?:readonly\s+)?[A-Za-z0-9_$.<>|&]+(?:\[\])?(?=\s*[,;)\n])/g, '$1');

    return out;
}

module.exports = {
    process(sourceText, sourcePath) {
        const stripped = stripTypeScriptSyntax(sourceText);
        const result = babel.transformSync(stripped, {
            filename: sourcePath,
            plugins: ['@babel/plugin-transform-modules-commonjs'],
            sourceMaps: false,
        });
        return { code: result ? result.code : stripped };
    },
};
