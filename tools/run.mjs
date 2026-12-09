#!/usr/bin/env node
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export function runnerDirectories(root) {
  const parent = path.dirname(root);
  let workspace = root;
  try {
    const config = JSON.parse(fs.readFileSync(path.join(parent, 'nitom.workspace.json'), 'utf8'));
    if (Object.values(config.projects ?? {}).some((relative) => path.resolve(parent, relative) === root))
      workspace = parent;
  } catch {
    // An independent public checkout keeps its caches within the checkout.
  }
  const cache = path.join(workspace, '.cache');
  return {
    NITOM_ROOT: root,
    NITOM_CACHE: cache,
    npm_config_cache: path.join(cache, 'npm'),
    GRADLE_USER_HOME: path.join(cache, 'gradle'),
    ANDROID_HOME: path.join(cache, 'android-sdk'),
    ANDROID_SDK_ROOT: path.join(cache, 'android-sdk'),
    ANDROID_USER_HOME: path.join(cache, 'android'),
    'ORG_GRADLE_PROJECT_kotlin.project.persistent.dir': path.join(cache, 'kotlin/android-builder'),
    TMPDIR: path.join(cache, 'tmp'),
    TMP: path.join(cache, 'tmp'),
    TEMP: path.join(cache, 'tmp'),
  };
}
if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
  const directories = runnerDirectories(root);
  for (const [name, value] of Object.entries(directories))
    if (name !== 'NITOM_ROOT') fs.mkdirSync(value, { recursive: true });
  const [command, ...args] = process.argv.slice(2);
  if (!command) throw new Error('Expected a command');
  const child = spawn(command, args, { cwd: root, env: { ...process.env, ...directories }, stdio: 'inherit' });
  child.on('error', (error) => {
    console.error(error.message);
    process.exitCode = 1;
  });
  child.on('exit', (code) => {
    process.exitCode = code ?? 1;
  });
}
