import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';

const { validChain, endsAt, fetchRoot } = require('../electron/main.cjs');

describe('electron TLS and root helpers', () => {
    test('fetchRoot returns null for non-HTTPS origins instead of throwing', async () => {
        expect(await fetchRoot('http://127.0.0.1:8080')).toBeNull();
        expect(await fetchRoot('')).toBeNull();
    });

    test('endsAt rejects non-CA and expired root certificates', () => {
        const now = Date.now();
        const leaf = { fingerprint256: 'AA:BB', verify: () => true };
        const validRoot = {
            ca: true,
            fingerprint256: 'AA:BB',
            publicKey: {},
            validFrom: new Date(now - 86400_000).toUTCString(),
            validTo: new Date(now + 86400_000).toUTCString(),
        };
        expect(endsAt([leaf], validRoot)).toBe(true);
        expect(endsAt([leaf], { ...validRoot, ca: false })).toBe(false);
        expect(endsAt([leaf], { ...validRoot, validTo: new Date(now - 1000).toUTCString() })).toBe(false);
        expect(endsAt([leaf], { ...validRoot, validFrom: new Date(now + 86400_000).toUTCString() })).toBe(false);
    });

    test('validChain rejects an intermediate certificate with CA:FALSE', () => {
        const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'soigneur-tls-'));
        try {
            const run = args => execFileSync('openssl', args, { cwd: dir, stdio: 'pipe' });
            fs.writeFileSync(path.join(dir, 'nonca.cnf'), '[req]\ndistinguished_name=dn\nx509_extensions=v3\n[dn]\nCN=fake-ca\n[v3]\nbasicConstraints=critical,CA:FALSE\n');
            run(['req', '-x509', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1', '-nodes',
                 '-keyout', 'nonca.key', '-out', 'nonca.crt', '-days', '2', '-subj', '/CN=fake-ca', '-config', 'nonca.cnf']);
            fs.writeFileSync(path.join(dir, 'leaf.cnf'), '[req]\ndistinguished_name=dn\n[dn]\nCN=localhost\n[ext]\nsubjectAltName=DNS:localhost\n');
            run(['req', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1', '-nodes',
                 '-keyout', 'leaf.key', '-out', 'leaf.csr', '-subj', '/CN=localhost', '-config', 'leaf.cnf']);
            run(['x509', '-req', '-in', 'leaf.csr', '-CA', 'nonca.crt', '-CAkey', 'nonca.key', '-CAcreateserial',
                 '-out', 'leaf.crt', '-days', '2', '-extfile', 'leaf.cnf', '-extensions', 'ext']);

            const nonCaPem = fs.readFileSync(path.join(dir, 'nonca.crt'), 'utf8');
            const leafPem = fs.readFileSync(path.join(dir, 'leaf.crt'), 'utf8');
            expect(new crypto.X509Certificate(nonCaPem).ca).toBe(false);
            expect(validChain({ data: leafPem, issuerCert: { data: nonCaPem } }, 'localhost')).toBeNull();
        } finally {
            fs.rmSync(dir, { recursive: true, force: true });
        }
    });
});
