module.exports = {
    "globalSetup": "<rootDir>/test/jest-global-setup.js",
    "setupFiles": [
        "<rootDir>/test/jest-setup.js"
    ],
    // test/daft-*.spec.mjs and the Phase 3 spikes are node:test files
    "testPathIgnorePatterns": [
        "/node_modules/",
        "<rootDir>/test/visual/",
        "<rootDir>/test/daft-[a-z0-9-]+\\.spec\\.mjs$",
        "<rootDir>/spikes/"
    ],
    "moduleFileExtensions": ["js", "mjs", "cjs", "jsx", "ts", "tsx", "json", "node"],
    "moduleNameMapper": {
        "^((?:\\.{1,2}/)+(?:src/)?daft-protocol/.*)\\.js$": "$1.ts",
        "(?:^|/)spawn-crypto-worker\\.js$": "<rootDir>/test/workers/spawn-crypto-worker.mock.cjs",
        "^@daft/ui/(.*)$": "<rootDir>/packages/ui/$1",
        "\\.css$": "<rootDir>/test/style-mock.js"
    },
    "transform": {
        "/src/views/challenge-actions\\.js$": ["babel-jest", {
            "plugins": [`${__dirname}/test/babel-dynamic-import-require.cjs`, "@babel/plugin-transform-modules-commonjs"]
        }],
        "^.+\\.js$": ["babel-jest", {
            "plugins": ["@babel/plugin-transform-modules-commonjs"]
        }],
        "^.+\\.ts$": "<rootDir>/test/ts-jest-transform.cjs"
    },
    "transformIgnorePatterns": [
        "/node_modules/(?!(@material/material-color-utilities|@garmin/fitsdk|web-ant-plus|nostr-tools|@noble|@scure)/)"
    ]
};
