module.exports = {
    "globalSetup": "<rootDir>/test/jest-global-setup.js",
    "setupFiles": [
        "<rootDir>/test/jest-setup.js"
    ],
    // server/*.spec.mjs and test/daft-backend.spec.mjs are node:test files
    "testPathIgnorePatterns": [
        "/node_modules/",
        "<rootDir>/server/",
        "<rootDir>/test/visual/",
        "<rootDir>/test/daft-backend\\.spec\\.mjs$"
    ],
    "moduleFileExtensions": ["js", "mjs", "cjs", "jsx", "ts", "tsx", "json", "node"],
    "moduleNameMapper": {
        "^(\\.{1,2}/daft-(?:protocol|fit|adapters)/.*)\\.js$": "$1.ts"
    },
    "transform": {
        "^.+\\.js$": ["babel-jest", {
            "plugins": ["@babel/plugin-transform-modules-commonjs"]
        }],
        "^.+\\.ts$": "<rootDir>/test/ts-jest-transform.cjs"
    },
    "transformIgnorePatterns": [
        "/node_modules/(?!(@material/material-color-utilities|@garmin/fitsdk|web-ant-plus|nostr-tools|@noble|@scure)/)"
    ]
};
