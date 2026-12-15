// import() as require() for the few modules whose tests mock what they load
// lazily: without --experimental-vm-modules Jest can't run a real import(),
// and jest.mock only reaches require().
module.exports = ({ types: t }) => ({
    visitor: {
        CallExpression(path) {
            if(path.node.callee.type !== 'Import') return;
            const resolved = t.callExpression(t.memberExpression(t.identifier('Promise'), t.identifier('resolve')), []);
            path.replaceWith(t.callExpression(t.memberExpression(resolved, t.identifier('then')), [
                t.arrowFunctionExpression([], t.callExpression(t.identifier('require'), path.node.arguments)),
            ]));
        },
    },
});
