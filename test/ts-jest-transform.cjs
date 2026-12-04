const babel = require('@babel/core');

function stripTypeScriptSyntax(code) {
    // Remove `import type ...` and inline `type Foo` specifiers
    let out = code
        .replace(/^\s*import\s+type\s+[\s\S]*?;\s*$/gm, '')
        .replace(/,\s*type\s+[A-Za-z0-9_$]+/g, '')
        .replace(/\{\s*type\s+([A-Za-z0-9_$]+)\s*\}/g, '{ $1 }');

    // Remove `export type ...` and `export interface ...` and `declare ...`
    out = out
        .replace(/^\s*export\s+(?:type|interface)\s+[\s\S]*?(?:\n\}|;\s*$)/gm, '')
        .replace(/^\s*(?:interface|type)\s+[A-Za-z0-9_$]+(?:\s*<[^>]*>)?\s*(?:=\s*[\s\S]*?;\s*$|\s*\{[\s\S]*?\n\})/gm, '')
        .replace(/^\s*declare\s+[\s\S]*?(?:\n\}|;\s*$)/gm, '');

    // Strip `as const` / `as Type` / `satisfies Type`
    out = out
        .replace(/\s+as\s+const\b/g, '')
        .replace(/\s+as\s+[A-Za-z0-9_$.<>[\]|&\s]+?(?=[;,)\]}\n])/g, '')
        .replace(/\s+satisfies\s+[A-Za-z0-9_$.<>[\]|&\s]+?(?=[;,)\]}\n])/g, '');

    // Strip `public readonly foo;` / `readonly foo;` class fields and `public`/`private`/`protected` modifiers
    out = out
        .replace(/^\s*(?:public|private|protected)\s+(?:readonly\s+)?[A-Za-z0-9_$]+\??(?:\s*:[^;=]+)?;\s*$/gm, '')
        .replace(/^\s*readonly\s+[A-Za-z0-9_$]+\??(?:\s*:[^;=]+)?;\s*$/gm, '')
        .replace(/\b(?:public|private|protected|readonly)\s+/g, '');

    // Strip `: TypeAnnotation` on parameters, variables, and function return types
    out = out
        .replace(/\)\s*:\s*[^={;\n]+(?=\s*[{=])/g, ')')
        .replace(/([A-Za-z0-9_$]+)\??\s*:\s*(?:readonly\s+)?(?:\[[^\]]*\]|\{[^}]*\}|[^=,;)\n{}]+?)(?=\s*[,=)\n{])/g, '$1');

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
