const babel = require('@babel/core');

const stripTsPlugin = {
    visitor: {
        TSAsExpression(path) { path.replaceWith(path.node.expression); },
        TSSatisfiesExpression(path) { path.replaceWith(path.node.expression); },
        TSTypeAssertion(path) { path.replaceWith(path.node.expression); },
        TSNonNullExpression(path) { path.replaceWith(path.node.expression); },
        TSTypeAnnotation(path) { path.remove(); },
        TSTypeParameterDeclaration(path) { path.remove(); },
        TSTypeParameterInstantiation(path) { path.remove(); },
        TSInterfaceDeclaration(path) { path.remove(); },
        TSTypeAliasDeclaration(path) { path.remove(); },
        TSEnumDeclaration(path) { path.remove(); },
        TSDeclareFunction(path) { path.remove(); },
        ExportNamedDeclaration(path) {
            if (path.node.exportKind === 'type') path.remove();
        },
        ImportDeclaration(path) {
            if (path.node.importKind === 'type') {
                path.remove();
                return;
            }
            if (Array.isArray(path.node.specifiers)) {
                path.node.specifiers = path.node.specifiers.filter(
                    (s) => s.importKind !== 'type'
                );
            }
        },
    },
};

module.exports = {
    process(sourceText, sourcePath) {
        const result = babel.transformSync(sourceText, {
            filename: sourcePath,
            parserOpts: {
                plugins: ['typescript'],
            },
            plugins: [
                stripTsPlugin,
                '@babel/plugin-transform-modules-commonjs',
            ],
            sourceMaps: false,
        });
        return { code: result ? result.code : sourceText };
    },
};
