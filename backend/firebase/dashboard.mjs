import { projectRecords } from './compatibility-schema.mjs';
const summary = document.querySelector('#summary');
const reports = document.querySelector('#reports');
const element = (tag, text) => { const node = document.createElement(tag); node.textContent = text; return node; };
document.querySelector('#file').addEventListener('change', async event => {
  reports.replaceChildren();
  try {
    const file = event.target.files[0];
    if (!file) return;
    if (file.size > 32 * 1024 * 1024) throw new Error('Export exceeds 32 MiB');
    const rows = await projectRecords(JSON.parse(await file.text()));
    summary.textContent = `${rows.length} unique historical reports. Newest first. Missing evidence remains not_tested.`;
    for (const row of rows) {
      const section = element('section', '');
      section.append(element('h2', row.device), element('p', `${row.timestamp} · ${row.configuration} · ${row.status}`),
        element('p', `Backend: ${row.backend}; renderer: ${row.renderer}; confidence: ${row.confidence}`));
      const details = element('details', '');
      details.append(element('summary', 'Stage evidence (schema ' + row.schemaVersion + ')'));
      const list = element('ul', '');
      for (const [stage, state] of Object.entries(row.stages)) list.append(element('li', `${stage}: ${state}`));
      details.append(list); section.append(details); reports.append(section);
    }
  } catch (error) { summary.textContent = `Cannot read export: ${error.message}`; }
});
