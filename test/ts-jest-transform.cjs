const ts = require('typescript');
module.exports = {
    process(sourceText, sourcePath) {
        const compiler = ts.transpileModule ? ts : (ts.default || ts);
        const modKind = (compiler.ModuleKind && compiler.ModuleKind.CommonJS !== undefined)
            ? compiler.ModuleKind.CommonJS
            : 1;
        const scriptTarget = (compiler.ScriptTarget && compiler.ScriptTarget.ES2022 !== undefined)
            ? compiler.ScriptTarget.ES2022
            : 9;
        const { outputText } = compiler.transpileModule(sourceText, {
            fileName: sourcePath,
            compilerOptions: {
                module: modKind,
                target: scriptTarget,
                esModuleInterop: true,
            },
        });
        return { code: outputText };
    },
};
