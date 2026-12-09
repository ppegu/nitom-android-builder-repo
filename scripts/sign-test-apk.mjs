#!/usr/bin/env node
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { sha256 } from './check-export.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const DIST = path.join(ROOT, 'dist');
const CACHE = process.env.NITOM_CACHE || path.join(ROOT, '.cache');
const EXPECTED_SHA1 = '5e8f16062ea3cd2c4a0d547876baa6f38cabf625';
let signingDirectory;
try {
  if (
    process.env.GITHUB_ACTIONS !== 'true' ||
    process.platform !== 'linux' ||
    process.env.GITHUB_REF !== 'refs/heads/master'
  )
    throw new Error('Test signing requires trusted master workflow dispatch');
  for (const name of [
    'NITOM_ANDROID_TEST_KEYSTORE_BASE64',
    'NITOM_ANDROID_TEST_KEYSTORE_PASSWORD',
    'NITOM_ANDROID_TEST_KEY_ALIAS',
    'NITOM_ANDROID_TEST_KEY_PASSWORD',
  ])
    if (!process.env[name]) throw new Error(`Missing encrypted Actions secret: ${name}`);
  const encoded = process.env.NITOM_ANDROID_TEST_KEYSTORE_BASE64.replace(/\s/g, '');
  if (!/^[A-Za-z0-9+/]+={0,2}$/.test(encoded)) throw new Error('Invalid test-keystore base64');
  fs.mkdirSync(CACHE, { recursive: true });
  signingDirectory = fs.mkdtempSync(path.join(CACHE, 'test-signing-'));
  const key = path.join(signingDirectory, 'test-key.jks');
  fs.writeFileSync(key, Buffer.from(encoded, 'base64'), { mode: 0o600, flag: 'wx' });
  const signer = path.join(process.env.ANDROID_HOME, 'build-tools/36.0.0/apksigner');
  const unsigned = path.join(DIST, 'Nitom-release-unsigned.apk');
  const signed = path.join(DIST, 'Nitom-staging-test.apk');
  const signing = spawnSync(
    signer,
    [
      'sign',
      '--ks',
      key,
      '--ks-pass',
      'env:NITOM_ANDROID_TEST_KEYSTORE_PASSWORD',
      '--key-pass',
      'env:NITOM_ANDROID_TEST_KEY_PASSWORD',
      '--ks-key-alias',
      process.env.NITOM_ANDROID_TEST_KEY_ALIAS,
      '--out',
      signed,
      unsigned,
    ],
    { cwd: ROOT, stdio: 'inherit' },
  );
  if (signing.status !== 0) throw new Error('SDK test signing failed');
  const verify = spawnSync(signer, ['verify', '--print-certs', signed], { encoding: 'utf8' });
  if (verify.status !== 0) throw new Error('Signed APK signature verification failed');
  const sha1 = verify.stdout.match(/certificate SHA-1 digest:\s*([a-f0-9]+)/i)?.[1]?.toLowerCase();
  if (sha1 !== EXPECTED_SHA1)
    throw new Error('Test certificate does not match the registered Android OAuth fingerprint');
  const inspected = spawnSync(
    'python3',
    [
      path.join(ROOT, 'scripts/verify-apk.py'),
      signed,
      path.join(ROOT, 'android/prebuilt/assets/index.android.bundle'),
      path.join(DIST, 'apk-verification.json'),
    ],
    { cwd: ROOT, stdio: 'inherit' },
  );
  if (inspected.status !== 0) throw new Error('Signed APK payload inspection failed');
  const infoFile = path.join(DIST, 'build-info.json');
  const info = JSON.parse(fs.readFileSync(infoFile, 'utf8'));
  fs.writeFileSync(
    infoFile,
    `${JSON.stringify({ ...info, signed: true, testSigning: true, certificateSha1: sha1, unsignedBuildSha256: info.apkSha256, apkSha256: sha256(fs.readFileSync(signed)) }, null, 2)}\n`,
  );
  fs.rmSync(unsigned);
  console.log(`Test-signed APK verified; OAuth certificate SHA-1 ${sha1}. Signing key is excluded from artifacts.`);
} catch (error) {
  console.error(`Android test signing failed: ${error.message}`);
  process.exitCode = 1;
} finally {
  if (signingDirectory?.startsWith(path.join(CACHE, 'test-signing-')))
    fs.rmSync(signingDirectory, { recursive: true, force: true });
}
