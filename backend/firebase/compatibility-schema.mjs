/** Read-only dashboard projection. Never treats missing evidence as a pass. */
export const STAGES = Object.freeze([
  'android_avf', 'vm_create', 'cpu', 'memory', 'uboot', 'uefi', 'fdt', 'pci',
  'virtio_block', 'gpt_esp', 'efi_loader', 'linux_kernel', 'linux_userspace',
  'storage', 'vsock', 'shutdown', 'restart', 'lifecycle_recovery',
  'virtual_display', 'software_desktop', 'virgl', 'mavk', 'windows_boot',
]);
const STATES = new Set(['pass', 'fail', 'unsupported', 'not_tested', 'timeout', 'blocked', 'not_selected']);
const slug = (value, max) => (String(value ?? '').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '') || 'unknown').slice(0, max);
export async function sha256(value) {
  const hash = await globalThis.crypto.subtle.digest('SHA-256', new TextEncoder().encode(value));
  return Array.from(new Uint8Array(hash), byte => byte.toString(16).padStart(2, '0')).join('');
}
export async function deviceId(manufacturer, model, configuration) {
  const hash = await sha256(`${manufacturer}\n${model}`);
  return `${`${manufacturer}-${model}`.slice(0, 80)}-${hash.slice(0, 16)}`;
}
export function validTestId(id) {
  return /^\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2}_\d{3}_[a-f0-9]{12}$/.test(id);
}
export function decodeFields(fields) {
  const result = {};
  for (const [key, item] of Object.entries(fields ?? {})) {
    if ('mapValue' in item) result[key] = decodeFields(item.mapValue.fields);
    else if ('stringValue' in item) result[key] = item.stringValue;
    else if ('timestampValue' in item) result[key] = item.timestampValue;
    else if ('booleanValue' in item) result[key] = item.booleanValue;
    else if ('integerValue' in item) result[key] = Number(item.integerValue);
  }
  return result;
}
export async function projectRecords(records) {
  if (!Array.isArray(records) || records.length > 100000) throw new Error('Expected at most 100000 exported documents');
  const unique = new Map();
  for (const record of records) {
    const data = record.fields ? decodeFields(record.fields) : record.data;
    if (!data || ![1, 2, 3].includes(data.schemaVersion)) continue;
    const path = String(record.path ?? record.name ?? '').replace(/^.*\/documents\//, '');
    if (!path) throw new Error('Export document is missing its path');
    const origin = data.migration?.originSha256 ?? await sha256(data.sourcePath ?? path);
    // Prefer the migrated projection over a legacy duplicate independent of export ordering.
    if (unique.has(origin) && unique.get(origin).schemaVersion >= data.schemaVersion) continue;
    const manufacturer = slug(data.manufacturer, 48);
    const model = slug(data.model, 64);
    const timestamp = String(data.submittedAt ?? '');
    if (!Number.isFinite(Date.parse(timestamp))) throw new Error('Missing original report timestamp');
    const stages = Object.fromEntries(STAGES.map(stage => [
      stage, STATES.has(data.stages?.[stage]) ? data.stages[stage] : 'not_tested',
    ]));
    unique.set(origin, {
      schemaVersion: data.schemaVersion,
      device: `${manufacturer} / ${model}`,
      configuration: String(data.configuration ?? 'legacy-unknown').slice(0, 64),
      timestamp, status: ['COMPATIBLE', 'NEEDS_WORK', 'INCOMPATIBLE', 'INSUFFICIENT_DATA'].includes(data.status)
        ? data.status : 'INSUFFICIENT_DATA',
      stages,
      backend: String(data.effectiveProfile?.recommendedBackend ?? 'unknown').slice(0, 64),
      renderer: String(data.effectiveProfile?.recommendedRenderer ?? 'unknown').slice(0, 64),
      confidence: String(data.effectiveProfile?.confidence ?? 'unknown').slice(0, 64),
    });
  }
  return [...unique.values()].sort((a, b) => Date.parse(b.timestamp) - Date.parse(a.timestamp));
}
