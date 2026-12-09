#!/usr/bin/env node
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export const APPLICATION_ID = 'app.nitom.mobile';
export const GRADLE_DISTRIBUTION_SHA256 = 'b266d5ff6b90eada6dc3b20cb090e3731302e553a27c5d3e4df1f0d76beaff06';
export const GRADLE_WRAPPER_SHA256 = 'b3a875ddc1f044746e1b1a55f645584505f4a10438c1afea9f15e92a7c42ec13';
const STATIC = new Set([
  '.gitattributes',
  '.gitignore',
  '.npmrc',
  '.github/workflows/build-android.yml',
  'README.md',
  'package.json',
  'package-lock.json',
  'export-manifest.json',
  'tools/run.mjs',
  'scripts/build-android.mjs',
  'scripts/sign-test-apk.mjs',
  'scripts/public-config.mjs',
  'scripts/check-export.mjs',
  'scripts/verify-apk.py',
  'android/build.gradle',
  'android/settings.gradle',
  'android/gradle.properties',
  'android/gradlew',
  'android/gradlew.bat',
  'android/gradle/wrapper/gradle-wrapper.jar',
  'android/gradle/wrapper/gradle-wrapper.properties',
  'android/prebuilt.gradle',
  'android/prebuilt-root.gradle',
  'android/app/build.gradle',
  'android/app/proguard-rules.pro',
]);
const SECRET = [
  /-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----/,
  /\bgh[pousr]_[A-Za-z0-9]{36,}\b/,
  /\bgithub_pat_[A-Za-z0-9_]{40,}\b/,
  /\b(?:AKIA|ASIA)[A-Z0-9]{16}\b/,
  /\bAIza[0-9A-Za-z_-]{35}\b/,
  /["'](?:private_key|client_secret|refresh_token)["']\s*:\s*["'][^"']{12,}["']/i,
];
export function sha256(bytes) {
  return createHash('sha256').update(bytes).digest('hex');
}
export function assertNoCredentials(text, file) {
  if (SECRET.some((pattern) => pattern.test(text))) throw new Error(`Credential pattern found in ${file}`);
}
export function allowedExportPath(file) {
  if (file.includes('\\') || file.split('/').some((part) => part === '..' || part === '.')) return false;
  if (STATIC.has(file)) return true;
  if (/^android\/app\/src\/(?:main|debug)\/AndroidManifest\.xml$/.test(file)) return true;
  if (/^android\/app\/src\/(?:main|debug)\/res\/[A-Za-z0-9_./-]+\.(?:xml|png|webp|jpg)$/.test(file)) return true;
  if (/^android\/app\/src\/main\/assets\/fonts\/[A-Za-z0-9_.-]+\.(?:ttf|otf|txt)$/.test(file)) return true;
  if (/^android\/app\/src\/(?:main|test)\/java\/app\/nitom\/mobile\/[A-Za-z0-9_./-]+\.(?:kt|java)$/.test(file))
    return true;
  if (file === 'android/prebuilt/assets/index.android.bundle') return true;
  if (
    /^android\/prebuilt\/(?:res|assets)\/[A-Za-z0-9_./@-]+\.(?:png|jpg|jpeg|webp|gif|ttf|otf|mp4|m4a|mp3|wav|xml)$/.test(
      file,
    )
  )
    return true;
  return /^native-specs\/generated\/[A-Za-z0-9_./-]+\.(?:java|cpp|h|txt)$/.test(file);
}
export function listExportFiles(root) {
  const files = [];
  function walk(dir, prefix = '') {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      if (!prefix && entry.name === '.git') continue;
      const rel = `${prefix}${entry.name}`;
      if (entry.isSymbolicLink()) throw new Error(`Symlink forbidden: ${rel}`);
      if (entry.isDirectory()) walk(path.join(dir, entry.name), `${rel}/`);
      else if (entry.isFile()) files.push(rel);
      else throw new Error(`Non-regular file forbidden: ${rel}`);
    }
  }
  walk(root);
  return files.sort();
}
export function auditExport(root, { checkManifest = true } = {}) {
  root = fs.realpathSync(root);
  const files = listExportFiles(root);
  const hashes = {};
  const obsolete = ['in', 'nitom', 'app'];
  for (const file of files) {
    if (
      !allowedExportPath(file) ||
      /\.(?:keystore|jks|p12|pem|map|tsx?|jsx?)$/i.test(file) ||
      /(?:^|\/)\.env(?:\.|$)/i.test(file)
    )
      throw new Error(`Not on the public export allowlist: ${file}`);
    const bytes = fs.readFileSync(path.join(root, file));
    const text = bytes.toString('utf8');
    assertNoCredentials(text, file);
    if (/[A-Z]:[\\/](?:Users|Nitom)[\\/]|\/Users\/[^/]+\/|\/home\/runner\/work\/|\/__w\//.test(text))
      throw new Error(`Local absolute path in ${file}`);
    if ([obsolete.join('.'), obsolete.join('/')].some((value) => text.includes(value)))
      throw new Error(`Superseded package in ${file}`);
    if (file === 'android/gradlew' && text.includes('\r')) throw new Error('Gradle POSIX wrapper must use LF');
    if (file === 'android/prebuilt/assets/index.android.bundle') {
      if (bytes.length < 64 || bytes.readBigUInt64LE(0) !== 0x1f1903c103bc1fc6n)
        throw new Error('Expected compiled Hermes bytecode');
      for (const marker of [
        '/_local/google-id-token',
        'dev.listener@nitom.example',
        'KitGalleryScreen',
        'sourceMappingURL=',
      ])
        if (text.includes(marker)) throw new Error(`Development/source marker in bundle: ${marker}`);
    }
    if (file !== 'export-manifest.json') hashes[file] = sha256(bytes);
  }
  for (const required of [
    ...STATIC,
    'android/prebuilt/assets/index.android.bundle',
    'android/gradle/wrapper/gradle-wrapper.jar',
    'native-specs/generated/java/app/nitom/mobile/specs/NativeAppInfoSpec.java',
    'native-specs/generated/java/app/nitom/mobile/specs/NativeGoogleSignInSpec.java',
    'native-specs/generated/java/app/nitom/mobile/specs/NativePlaybackSpec.java',
    'native-specs/generated/jni/CMakeLists.txt',
    'native-specs/generated/jni/NitomSpec-generated.cpp',
    'native-specs/generated/jni/react/renderer/components/NitomSpec/ComponentDescriptors.h',
    'android/app/src/main/java/app/nitom/mobile/MainApplication.kt',
    'android/app/src/test/java/app/nitom/mobile/playback/PlaybackPolicyTest.kt',
    'android/app/src/test/java/app/nitom/mobile/playback/PlaybackPreloadPolicyTest.kt',
    'android/app/src/test/java/app/nitom/mobile/playback/PlaybackVisualPolicyTest.kt',
  ].filter((file) => checkManifest || file !== 'export-manifest.json'))
    if (!files.includes(required)) throw new Error(`Required export file missing: ${required}`);
  if (hashes['android/gradle/wrapper/gradle-wrapper.jar'] !== GRADLE_WRAPPER_SHA256)
    throw new Error('Unexpected Gradle wrapper JAR');
  const wrapper = fs.readFileSync(path.join(root, 'android/gradle/wrapper/gradle-wrapper.properties'), 'utf8');
  if (
    !wrapper.includes('gradle-9.3.1-bin.zip') ||
    !wrapper.includes(`distributionSha256Sum=${GRADLE_DISTRIBUTION_SHA256}`)
  )
    throw new Error('Unpinned Gradle distribution');
  const appGradle = fs.readFileSync(path.join(root, 'android/app/build.gradle'), 'utf8');
  if (/signingConfigs|debug\.keystore|storePassword|keyPassword/.test(appGradle))
    throw new Error('Signing configuration must stay outside the native build');
  if (
    !appGradle.includes('applicationId "app.nitom.mobile"') ||
    !appGradle.includes('apply from: rootProject.file("prebuilt.gradle")')
  )
    throw new Error('Unexpected prebuilt Android host configuration');
  const pkg = JSON.parse(fs.readFileSync(path.join(root, 'package.json'), 'utf8'));
  if (pkg.scripts?.postinstall || pkg.scripts?.prepare) throw new Error('Project install hooks forbidden');
  const expectedCodegen = {
    name: 'NitomSpec',
    type: 'modules',
    includesGeneratedCode: true,
    jsSrcsDir: 'native-specs',
    android: { javaPackageName: `${APPLICATION_ID}.specs` },
  };
  if (JSON.stringify(pkg.codegenConfig) !== JSON.stringify(expectedCodegen))
    throw new Error('Expected generated-only Android interface metadata');
  for (const [name, version] of Object.entries({ ...pkg.dependencies, ...pkg.devDependencies }))
    if (name.startsWith('@nitom/') || /^(?:file:|link:|workspace:)/.test(version))
      throw new Error(`Private source dependency: ${name}`);
  const lock = JSON.parse(fs.readFileSync(path.join(root, 'package-lock.json'), 'utf8'));
  for (const [key, value] of Object.entries(lock.packages || {})) {
    if (key && !key.startsWith('node_modules/')) throw new Error(`External lockfile path: ${key}`);
    if (String(value.resolved || '').includes('../') || String(value.resolved || '').includes('@nitom/'))
      throw new Error(`Private lock resolution: ${key}`);
  }
  if (checkManifest) {
    const manifest = JSON.parse(fs.readFileSync(path.join(root, 'export-manifest.json'), 'utf8'));
    if (
      manifest.format !== 1 ||
      manifest.platform !== 'android' ||
      manifest.applicationId !== APPLICATION_ID ||
      JSON.stringify(hashes) !== JSON.stringify(manifest.sha256)
    )
      throw new Error('Export manifest/file set mismatch');
  }
  return { files: files.length, hashes };
}
if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    const result = auditExport(path.resolve(process.argv[2] || '../android-builder'));
    console.log(
      `Public Android export audit passed: ${result.files} files; allowlist, hashes and source/credential checks passed.`,
    );
  } catch (error) {
    console.error(`Android export rejected: ${error.message}`);
    process.exitCode = 1;
  }
}
