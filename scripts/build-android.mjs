#!/usr/bin/env node
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { APPLICATION_ID, sha256 } from './check-export.mjs';
import { assertReleaseManifestPrivacy, publicConfiguration } from './public-config.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const ANDROID = path.join(ROOT, 'android');
const DIST = path.join(ROOT, 'dist');
function run(command, args, options = {}) {
  const result = spawnSync(command, args, { cwd: ROOT, env: process.env, stdio: 'inherit', ...options });
  if (result.status !== 0)
    throw new Error(`${path.basename(command)} failed (${result.status ?? result.error?.message})`);
  return `${result.stdout || ''}${result.stderr || ''}`;
}
function main() {
  if (
    process.env.GITHUB_ACTIONS !== 'true' ||
    process.platform !== 'linux' ||
    process.env.NITOM_PREBUILT_ANDROID !== '1'
  )
    throw new Error('Native Android builds run only in the hosted Linux workflow');
  // This must precede npm installation; the workflow runs it on the clean checkout too.
  const manifest = JSON.parse(fs.readFileSync(path.join(ROOT, 'export-manifest.json'), 'utf8'));
  for (const [relative, expected] of Object.entries(manifest.sha256))
    if (sha256(fs.readFileSync(path.join(ROOT, relative))) !== expected)
      throw new Error(`Changed exported input: ${relative}`);
  const config = publicConfiguration();
  if (process.version !== 'v22.22.2') throw new Error('Expected Node 22.22.2');
  const java = run('java', ['-version'], { stdio: 'pipe', encoding: 'utf8' });
  if (!java.includes('17.0.21.1+2')) throw new Error('Expected Temurin 17.0.21.1+2');
  const sdk = process.env.ANDROID_HOME;
  if (!sdk) throw new Error('ANDROID_HOME missing');
  const ndk = fs.readFileSync(path.join(sdk, 'ndk/27.1.12297006/source.properties'), 'utf8');
  if (!/Pkg.Revision\s*=\s*27\.1\.12297006/.test(ndk)) throw new Error('Unexpected NDK');
  const generated = path.join(ANDROID, 'app/build/generated/source/codegen');
  if (!generated.startsWith(path.join(ANDROID, 'app/build') + path.sep)) throw new Error('Unsafe generated target');
  fs.rmSync(generated, { recursive: true, force: true });
  fs.mkdirSync(path.dirname(generated), { recursive: true });
  fs.cpSync(path.join(ROOT, 'native-specs/generated'), generated, { recursive: true });
  run(
    'bash',
    [
      './gradlew',
      '--no-daemon',
      '--console=plain',
      '--no-parallel',
      '--max-workers=2',
      '--project-cache-dir',
      path.join(process.env.NITOM_CACHE, 'gradle-project/android-builder'),
      `-Djava.io.tmpdir=${path.join(process.env.NITOM_CACHE, 'tmp')}`,
      ':app:testDebugUnitTest',
      ':app:assembleRelease',
      `-Pnitom.releaseApiBaseUrl=${config.api}`,
      `-Pnitom.releaseGoogleWebClientId=${config.web}`,
    ],
    { cwd: ANDROID },
  );
  const nativeConfig = fs.readFileSync(
    path.join(ANDROID, 'app/build/generated/source/buildConfig/release/app/nitom/mobile/BuildConfig.java'),
    'utf8',
  );
  for (const [field, value] of [
    ['APPLICATION_ID', APPLICATION_ID],
    ['NITOM_API_BASE_URL', config.api],
    ['GOOGLE_WEB_CLIENT_ID', config.web],
  ])
    if (!nativeConfig.includes(`String ${field} = ${JSON.stringify(value)};`))
      throw new Error(`Generated Release BuildConfig mismatch: ${field}`);
  const tests = fs
    .readdirSync(path.join(ANDROID, 'app/build/test-results/testDebugUnitTest'))
    .filter((name) => /^TEST-.*\.xml$/.test(name));
  let count = 0;
  for (const name of tests) {
    const xml = fs.readFileSync(path.join(ANDROID, 'app/build/test-results/testDebugUnitTest', name), 'utf8');
    if (!/failures="0"/.test(xml) || !/errors="0"/.test(xml)) throw new Error('Native unit test failure');
    count += Number(xml.match(/\btests="(\d+)"/)?.[1] || 0);
  }
  if (count < 15) throw new Error(`Expected at least 15 native tests, found ${count}`);
  const apkDir = path.join(ANDROID, 'app/build/outputs/apk/release');
  const metadata = JSON.parse(fs.readFileSync(path.join(apkDir, 'output-metadata.json'), 'utf8'));
  if (metadata.applicationId !== APPLICATION_ID || metadata.variantName !== 'release' || metadata.elements.length !== 1)
    throw new Error('Unexpected Release output identity');
  const built = path.join(apkDir, metadata.elements[0].outputFile);
  const badging = run(path.join(sdk, 'build-tools/36.0.0/aapt2'), ['dump', 'badging', built], {
    stdio: 'pipe',
    encoding: 'utf8',
  });
  if (!badging.startsWith(`package: name='${APPLICATION_ID}'`)) throw new Error('APK manifest identity mismatch');
  const manifestPrivacy = assertReleaseManifestPrivacy(
    run(path.join(sdk, 'build-tools/36.0.0/aapt2'), ['dump', 'xmltree', built, '--file', 'AndroidManifest.xml'], {
      stdio: 'pipe',
      encoding: 'utf8',
    }),
  );
  fs.mkdirSync(DIST, { recursive: true });
  const exported = path.join(ROOT, 'android/prebuilt/assets/index.android.bundle');
  const target = path.join(DIST, 'Nitom-release-unsigned.apk');
  fs.copyFileSync(built, target);
  run('python3', ['scripts/verify-apk.py', target, exported, path.join(DIST, 'apk-verification.json')]);
  const signature = spawnSync(path.join(sdk, 'build-tools/36.0.0/apksigner'), ['verify', target], { encoding: 'utf8' });
  if (signature.status === 0) throw new Error('Expected unsigned native build before separate signing step');
  fs.writeFileSync(
    path.join(DIST, 'build-info.json'),
    `${JSON.stringify({ builtAt: new Date().toISOString(), commit: process.env.GITHUB_SHA || '', applicationId: APPLICATION_ID, configuration: 'Release', abi: 'arm64-v8a', signed: false, testSigning: false, nativeTests: count, manifestPrivacy, apiBaseUrl: config.api, googleWebClientId: config.web, configured: { api: Boolean(config.api), googleSignIn: Boolean(config.web) }, apkSha256: sha256(fs.readFileSync(target)), inputExportBuiltAt: manifest.builtAt, toolchain: { node: process.version, java: '17.0.21.1+2', gradle: '9.3.1', platform: '37.0', commandLineTools: '24.0', buildTools: '36.0.0', ndk: '27.1.12297006', cmake: '3.22.1', compileJobs: 2, linkJobs: 1 } }, null, 2)}\n`,
  );
  console.log(`Unsigned standalone Release built and inspected; ${count} native tests passed.`);
}
if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    main();
  } catch (error) {
    console.error(`Android build failed: ${error.message}`);
    process.exitCode = 1;
  }
}
