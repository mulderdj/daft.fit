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

        if (lineStart && /^\s*import\s+type\s+/.test(rest)) {
            const semi = src.indexOf(';', i);
            i = semi >= 0 ? semi + 1 : src.length;
            continue;
        }

        const ifaceMatch = lineStart && rest.match(/^\s*(?:export\s+)?interface\s+[A-Za-z0-9_$]+(?:\s*<[^>]*>)?(?:\s+extends\s+[^{]+)?\s*\{/);
        if (ifaceMatch) {
            const braceIdx = i + ifaceMatch[0].length - 1;
            i = findBlockEnd(src, braceIdx);
            continue;
        }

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

function stripReturnAndParamAnnotations(code) {
    let out = '';
    let i = 0;
    let inString = null;
    let esc = false;

    while (i < code.length) {
        const ch = code[i];
        if (inString) {
            out += ch;
            if (esc) esc = false;
            else if (ch === '\\') esc = true;
            else if (ch === inString) inString = null;
            i++;
            continue;
        }
        if (ch === '"' || ch === "'" || ch === '`') {
            inString = ch;
            out += ch;
            i++;
            continue;
        }

        if (ch === ')') {
            const afterClose = code.slice(i + 1).match(/^\s*:\s*/);
            if (afterClose) {
                let j = i + 1 + afterClose[0].length;
                let angle = 0;
                let paren = 0;
                let bracket = 0;
                let foundBlockOrArrow = false;
                while (j < code.length) {
                    const c = code[j];
                    if (c === '<') angle++;
                    else if (c === '>') { if (angle > 0) angle--; }
                    else if (c === '(') paren++;
                    else if (c === ')') { if (paren > 0) paren--; }
                    else if (c === '[') bracket++;
                    else if (c === ']') { if (bracket > 0) bracket--; }
                    else if (angle === 0 && paren === 0 && bracket === 0) {
                        if (c === '{' || (c === '=' && code[j + 1] === '>')) {
                            foundBlockOrArrow = true;
                            break;
                        }
                        if (c === ';') break;
                    }
                    j++;
                }
                if (foundBlockOrArrow) {
                    out += ')';
                    i = j;
                    continue;
                }
            }
        }

        const m = code.slice(i).match(/^([A-Za-z0-9_$]+)(\??)\s*:\s*/);
        if (m) {
            const beforeTrim = out.replace(/\s+$/, '');
            const lastChar = beforeTrim.slice(-1);
            const isDeclContext =
                lastChar === '' ||
                lastChar === '(' ||
                lastChar === ',' ||
                lastChar === ';' ||
                lastChar === '{' ||
                /\b(?:const|let|var)$/.test(beforeTrim);

            if (isDeclContext) {
                const ident = m[1];
                let j = i + m[0].length;
                let angle = 0;
                let paren = 0;
                let bracket = 0;
                let objBrace = 0;
                while (j < code.length) {
                    const c = code[j];
                    if (c === '<') angle++;
                    else if (c === '>') { if (angle > 0) angle--; }
                    else if (c === '(') paren++;
                    else if (c === ')') {
                        if (paren > 0) paren--;
                        else break;
                    }
                    else if (c === '[') bracket++;
                    else if (c === ']') {
                        if (bracket > 0) bracket--;
                        else break;
                    }
                    else if (c === '{') objBrace++;
                    else if (c === '}') {
                        if (objBrace > 0) objBrace--;
                        else break;
                    }
                    else if (
                        angle === 0 && paren === 0 && bracket === 0 && objBrace === 0 &&
                        (c === ',' || c === '=' || c === ';')
                    ) {
                        break;
                    }
                    j++;
                }
                out += ident;
                i = j;
                continue;
            }
        }

        out += ch;
        i++;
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
        .replace(/([A-Za-z0-9_$)\]])!(?=(?:\[|\(|[.),;]))/g, '$1');

    return stripReturnAndParamAnnotations(out);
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
