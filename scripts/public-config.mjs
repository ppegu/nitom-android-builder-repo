export function publicConfiguration(env = process.env) {
  const api = (env.NITOM_API_BASE_URL || '').trim().replace(/\/+$/, '');
  if (api) {
    const url = new URL(api);
    const host = url.hostname.toLowerCase();
    const privateHost =
      /^(?:localhost|127\.|10\.|192\.168\.|0\.|169\.254\.|172\.(?:1[6-9]|2[0-9]|3[01])\.)/.test(host) ||
      host.includes(':') ||
      host.endsWith('.localhost') ||
      host === 'example' ||
      host.endsWith('.example');
    if (
      url.protocol !== 'https:' ||
      url.username ||
      url.password ||
      url.search ||
      url.hash ||
      url.pathname !== '/v1' ||
      /[\s$`]/.test(api) ||
      privateHost
    )
      throw new Error('Expected public HTTPS API URL ending /v1');
  }
  const web = (env.NITOM_GOOGLE_WEB_CLIENT_ID || '').trim();
  if (web && !/^[0-9]+-[a-z0-9]+\.apps\.googleusercontent\.com$/.test(web))
    throw new Error('Expected public Google Web OAuth client ID');
  return { api, web };
}

export function assertReleaseManifestPrivacy(tree) {
  const lines = tree.split(/\r?\n/);
  const start = lines.findIndex((line) => /^\s*E: application(?:\s|$)/.test(line));
  if (start < 0) throw new Error('Compiled APK application manifest missing');
  const attributes = [];
  for (const line of lines.slice(start + 1)) {
    if (/^\s*E:/.test(line)) break;
    attributes.push(line.trim());
  }
  for (const name of ['allowBackup', 'usesCleartextTraffic', 'debuggable']) {
    const attribute = attributes.find((line) => line.includes(`:${name}(`));
    if ((!attribute && name !== 'debuggable') || (attribute && !/=(?:false|(?:\(type 0x12\))?0x0+)$/.test(attribute)))
      throw new Error(`Compiled Release manifest must disable ${name}`);
  }
  return { allowBackup: false, usesCleartextTraffic: false, debuggable: false };
}
