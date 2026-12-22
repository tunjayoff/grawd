import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import { execFile, spawnSync } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import https from 'node:https';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { createSelfSignedCertificate } from '../src/self-signed-cert.js';

const { TLS_DIR } = await import('../src/config.js');
const { computePublicKeyPin, loadOrCreateTlsIdentity } = await import('../src/tls-identity.js');

test('the generated certificate is valid and belongs to its key', () => {
  const { cert, key } = createSelfSignedCertificate('grawd', new Date('2026-03-01T00:00:00Z'));
  const x509 = new crypto.X509Certificate(cert);
  assert.ok(x509.verify(x509.publicKey), 'self-signed');
  assert.ok(x509.checkPrivateKey(crypto.createPrivateKey(key)));
  assert.deepEqual([x509.subject, x509.issuer, x509.subjectAltName, x509.ca], ['CN=grawd', 'CN=grawd', 'DNS:grawd', false]);
  assert.equal(x509.checkHost('grawd'), 'grawd');
  assert.equal(x509.publicKey.asymmetricKeyDetails.namedCurve, 'prime256v1');
  assert.equal(new Date(x509.validFrom).toISOString(), '2026-02-28T00:00:00.000Z');
  assert.equal(new Date(x509.validTo).toISOString(), '2046-03-01T00:00:00.000Z');
  // From 2050 on, X.509 switches to another date format
  const later = new crypto.X509Certificate(createSelfSignedCertificate('grawd', new Date('2031-03-01T00:00:00Z')).cert);
  assert.equal(new Date(later.validTo).toISOString(), '2051-03-01T00:00:00.000Z');
});

/** Fails on lengths that are not in the one form DER allows, which OpenSSL accepts but Android does not. */
function assertMinimalLengths(der, constructed = true) {
  for (let pos = 0; constructed && pos < der.length;) {
    const tag = der[pos];
    let length = der[pos + 1];
    let start = pos + 2;
    if (length >= 0x80) {
      const size = length & 0x7f;
      length = der.readUIntBE(start, size);
      start += size;
      assert.ok(length >= 0x80 && length >= 256 ** (size - 1), `length ${length} takes ${size} bytes`);
    }
    assertMinimalLengths(der.subarray(start, start + length), Boolean(tag & 0x20));
    pos = start + length;
  }
}

test('the certificate is strict DER', () => {
  assertMinimalLengths(new crypto.X509Certificate(createSelfSignedCertificate('grawd').cert).raw);
});

test('openssl accepts the certificate', { skip: spawnSync('openssl', ['version']).error && 'openssl is not installed' }, () => {
  const file = path.join(home, 'cert.pem');
  fs.writeFileSync(file, createSelfSignedCertificate('grawd').cert);
  const res = spawnSync('openssl', ['verify', '-x509_strict', '-check_ss_sig', '-CAfile', file, file], { encoding: 'utf8' });
  assert.equal(res.status, 0, res.stderr);
});

test('an existing identity is kept, a new one replaces nothing', () => {
  const dir = path.join(home, 'identity');
  const first = loadOrCreateTlsIdentity(dir);
  assert.deepEqual(loadOrCreateTlsIdentity(dir), first);
  assert.equal(first.pin, computePublicKeyPin(first.cert));
  assert.deepEqual(fs.readdirSync(dir).sort(), ['cert.pem', 'key.pem']);
  assert.ok(!fs.readdirSync(home).some((name) => name.startsWith('identity-new')), 'no leftovers');
});

test('the Windows installer only accepts a daemon with the stored certificate', async (t) => {
  const identity = loadOrCreateTlsIdentity(TLS_DIR);
  const script = fileURLToPath(new URL('../../windows/wait-until-healthy.js', import.meta.url));
  const listen = async ({ cert, key }) => {
    const server = https.createServer({ cert, key }, (_, res) => res.end('{"ok":true}'));
    await new Promise((resolve) => { server.listen(0, '127.0.0.1', resolve); });
    t.after(() => server.close());
    return server.address().port;
  };
  const exitCode = (port) => new Promise((resolve) => {
    execFile(process.execPath, [script, String(port), '300'], (err) => resolve(err?.code ?? 0));
  });
  assert.equal(await exitCode(await listen(identity)), 0);
  assert.equal(await exitCode(await listen(createSelfSignedCertificate('grawd'))), 1);
});
