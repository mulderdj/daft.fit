const babel = require('@babel/core');

module.exports = {
    process(sourceText, sourcePath) {
        const result = babel.transformSync(sourceText, {
            filename: sourcePath,
            babelrc: false,
            configFile: false,
            plugins: [
                '@babel/plugin-transform-typescript',
                '@babel/plugin-transform-modules-commonjs',
            ],
            sourceMaps: false,
        });
        return { code: result ? result.code : sourceText };
    },
};
