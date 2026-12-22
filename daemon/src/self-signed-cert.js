// Node can create keys but not certificates, and Windows ships no openssl. The phone pins the public key, so
// a minimal X.509 v3 certificate is all TLS needs here.
import crypto from 'node:crypto';

const VALID_YEARS = 20;
const TAG = {
  boolean: 0x01, integer: 0x02, bitString: 0x03, octetString: 0x04, oid: 0x06, utf8String: 0x0c, utcTime: 0x17,
  generalizedTime: 0x18, sequence: 0x30, set: 0x31, version: 0xa0, extensions: 0xa3, dnsName: 0x82,
};
// Object identifiers, already DER encoded
const OID = {
  ecdsaWithSha256: '2a8648ce3d040302', // 1.2.840.10045.4.3.2
  commonName: '550403', // 2.5.4.3
  subjectAltName: '551d11', // 2.5.29.17
  basicConstraints: '551d13', // 2.5.29.19
};

function der(tag, ...parts) {
  const content = Buffer.concat(parts);
  if (content.length < 0x80) return Buffer.concat([Buffer.from([tag, content.length]), content]);
  // As few length bytes as possible: OpenSSL tolerates more, Java and Android then reject the signature
  const hex = content.length.toString(16);
  const length = Buffer.from(hex.padStart(hex.length + (hex.length % 2), '0'), 'hex');
  return Buffer.concat([Buffer.from([tag, 0x80 | length.length]), length, content]);
}

const sequence = (...parts) => der(TAG.sequence, ...parts);
const oid = (hex) => der(TAG.oid, Buffer.from(hex, 'hex'));
const bitString = (bytes) => der(TAG.bitString, Buffer.from([0]), bytes); // 0 unused bits

function time(date) {
  const digits = date.toISOString().replace(/[-:T]|\.\d+/g, ''); // YYYYMMDDHHMMSSZ
  // RFC 5280: two-digit years until 2049, four digits from 2050
  return date.getUTCFullYear() < 2050
    ? der(TAG.utcTime, Buffer.from(digits.slice(2)))
    : der(TAG.generalizedTime, Buffer.from(digits));
}

function serialNumber() {
  const bytes = crypto.randomBytes(16);
  bytes[0] = (bytes[0] & 0x7f) | 0x40; // Positive and without a leading zero byte
  return der(TAG.integer, bytes);
}

/** A P-256 key with its self-signed certificate, both in PEM. */
export function createSelfSignedCertificate(name, now = new Date()) {
  const { privateKey, publicKey } = crypto.generateKeyPairSync('ec', { namedCurve: 'P-256' });
  const notBefore = new Date(now.getTime() - 24 * 60 * 60 * 1000); // Tolerates a phone whose clock is behind
  const notAfter = new Date(now);
  notAfter.setUTCFullYear(now.getUTCFullYear() + VALID_YEARS);

  const algorithm = sequence(oid(OID.ecdsaWithSha256));
  const subject = sequence(der(TAG.set, sequence(oid(OID.commonName), der(TAG.utf8String, Buffer.from(name)))));
  const isEndEntity = der(TAG.octetString, sequence());
  const altNames = der(TAG.octetString, sequence(der(TAG.dnsName, Buffer.from(name))));
  const critical = der(TAG.boolean, Buffer.from([0xff]));

  const tbs = sequence(
    der(TAG.version, der(TAG.integer, Buffer.from([2]))), // X.509 v3
    serialNumber(),
    algorithm,
    subject, // The issuer is the certificate itself
    sequence(time(notBefore), time(notAfter)),
    subject,
    publicKey.export({ type: 'spki', format: 'der' }),
    der(TAG.extensions, sequence(
      sequence(oid(OID.basicConstraints), critical, isEndEntity),
      sequence(oid(OID.subjectAltName), altNames),
    )),
  );
  const certificate = sequence(tbs, algorithm, bitString(crypto.sign('sha256', tbs, privateKey)));
  const base64 = certificate.toString('base64').match(/.{1,64}/g).join('\n');
  return {
    cert: `-----BEGIN CERTIFICATE-----\n${base64}\n-----END CERTIFICATE-----\n`,
    key: privateKey.export({ type: 'pkcs8', format: 'pem' }),
  };
}
