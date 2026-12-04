const babel = require('@babel/core');

function stripTypeScriptSyntax(code) {
    let out = code
        // Remove full `import type ...;` lines
        .replace(/^\s*import\s+type\s+[\s\S]*?;\s*$/gm, '')
        // Remove inline `type Foo` inside `{ ... }`
        .replace(/,\s*type\s+[A-Za-z0-9_$]+/g, '')
        .replace(/\{\s*type\s+([A-Za-z0-9_$]+)\s*\}/g, '{ $1 }')
        // Remove `export type ...` and `export interface ...`
        .replace(/^\s*export\s+type\s+[A-Za-z0-9_$]+(?:\s*<[^>]*>)?\s*=\s*[\s\S]*?;\s*$/gm, '')
        .replace(/^\s*export\s+interface\s+[A-Za-z0-9_$]+(?:\s*<[^>]*>)?(?:\s+extends\s+[^{]+)?\s*\{[\s\S]*?\n\}\s*$/gm, '')
        .replace(/^\s*(?:type|interface)\s+[A-Za-z0-9_$]+(?:\s*<[^>]*>)?(?:\s+extends\s+[^{]+)?\s*(?:=\s*[\s\S]*?;\s*$|\s*\{[\s\S]*?\n\}\s*$)/gm, '')
        // Strip `as const` and `as Foo` / `satisfies Foo` before `;`, `,`, `)`, `]`, `}`, or newline
        .replace(/\s+as\s+const\b/g, '')
        .replace(/\s+(?:as|satisfies)\s+[A-Za-z0-9_$.<>[\]|&]+(?=\s*[;,)\]}\n])/g, '')
        // Strip class access modifiers and `readonly`
        .replace(/^\s*(?:public|private|protected)\s+(?:readonly\s+)?[A-Za-z0-9_$]+\??(?:\s*:[^;=]+)?;\s*$/gm, '')
        .replace(/^\s*readonly\s+[A-Za-z0-9_$]+\??(?:\s*:[^;=]+)?;\s*$/gm, '')
        .replace(/\b(?:public|private|protected|readonly)\s+/g, '')
        // Strip `: Type` on `let x: Type;`, `const x: Type =`, `(arg: Type)`, and `): ReturnType {`
        .replace(/\)\s*:\s*[^={;\n]+(?=\s*[{=])/g, ')')
        .replace(/([A-Za-z0-9_$]+)\??\s*:\s*(?:readonly\s+)?[A-Za-z0-9_$.<>[\]|&]+(?=\s*[,=);)\n{])/g, '$1');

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
