import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { createSelfSignedCertificate } from './self-signed-cert.js';

/**
 * The phone pins this value instead of trusting a CA or a host name, so one certificate stays valid
 * across Wi-Fi, Tailscale and USB addresses.
 */
export function computePublicKeyPin(certPem) {
  const spki = new crypto.X509Certificate(certPem).publicKey.export({ type: 'spki', format: 'der' });
  return crypto.createHash('sha256').update(spki).digest('base64url');
}

function readIdentity(dir) {
  const cert = fs.readFileSync(path.join(dir, 'cert.pem'), 'utf8');
  const key = fs.readFileSync(path.join(dir, 'key.pem'), 'utf8');
  if (!new crypto.X509Certificate(cert).checkPrivateKey(crypto.createPrivateKey(key))) {
    throw new Error(`TLS key and certificate in ${dir} do not match`);
  }
  return { cert, key, pin: computePublicKeyPin(cert) };
}

function generateIdentity(dir) {
  const staging = fs.mkdtempSync(`${dir}-new-`);
  try {
    const { cert, key } = createSelfSignedCertificate('grawd');
    fs.writeFileSync(path.join(staging, 'key.pem'), key, { mode: 0o600 });
    fs.writeFileSync(path.join(staging, 'cert.pem'), cert);
    // Renaming a complete directory means a concurrent first start can never observe a half-written pair
    fs.renameSync(staging, dir);
  } catch (err) {
    fs.rmSync(staging, { recursive: true, force: true });
    // Another process was faster. The error code of that rename differs between platforms.
    if (!fs.existsSync(dir)) throw err;
  }
}

export function loadOrCreateTlsIdentity(dir) {
  if (!fs.existsSync(dir)) {
    fs.mkdirSync(path.dirname(dir), { recursive: true, mode: 0o700 });
    generateIdentity(dir);
  }
  return readIdentity(dir);
}
