const babel = require('@babel/core');

module.exports = {
    process(sourceText, sourcePath) {
        const result = babel.transformSync(sourceText, {
            filename: sourcePath,
            parserOpts: {
                plugins: ['typescript'],
            },
            plugins: ['@babel/plugin-transform-modules-commonjs'],
            sourceMaps: false,
        });
        return { code: result ? result.code : sourceText };
    },
};
