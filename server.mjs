import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';

const PORT = Number(process.env.PORT) || 3000;
const ROOT = process.cwd();

function collectJavaFiles(dir, baseDir, out = []) {
  if (!fs.existsSync(dir)) return out;
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      collectJavaFiles(full, baseDir, out);
    } else if (entry.name.endsWith('.java')) {
      const content = fs.readFileSync(full, 'utf8');
      const lines = content.split(/\r?\n/).length;
      out.push({
        path: path.relative(baseDir, full).replace(/\\/g, '/'),
        lines,
      });
    }
  }
  return out;
}

function escapeHtml(value) {
  return String(value)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

function readModVersionInfo() {
  const propsPath = path.join(ROOT, 'gradle.properties');
  const info = {};
  if (!fs.existsSync(propsPath)) return info;
  const lines = fs.readFileSync(propsPath, 'utf8').split(/\r?\n/);
  for (const line of lines) {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith('#')) continue;
    const eq = trimmed.indexOf('=');
    if (eq > 0) {
      info[trimmed.slice(0, eq).trim()] = trimmed.slice(eq + 1).trim();
    }
  }
  return info;
}

function renderIndex() {
  const mainFiles = collectJavaFiles(path.join(ROOT, 'src/main/java'), ROOT)
    .sort((a, b) => a.path.localeCompare(b.path));
  const testFiles = collectJavaFiles(path.join(ROOT, 'src/test/java'), ROOT)
    .sort((a, b) => a.path.localeCompare(b.path));
  const totalLines = [...mainFiles, ...testFiles].reduce((sum, f) => sum + f.lines, 0);
  const props = readModVersionInfo();

  const mcVersion = props.minecraft_version || '—';
  const loaderVersion = props.loader_version || '—';
  const modVersion = props.mod_version || '—';

  const renderGroup = (files) => files
    .map(
      (f) => `<tr><td class="path">${escapeHtml(f.path)}</td><td class="num">${f.lines.toLocaleString()}</td></tr>`
    )
    .join('\n');

  return `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>Sleek Client — Fabric Mod Workspace</title>
  <style>
    :root {
      color-scheme: dark;
      --bg: #0f1318;
      --surface: #171d25;
      --border: #26303d;
      --text: #e6ecf2;
      --muted: #93a1b1;
      --accent: #6aa7ff;
    }
    * { box-sizing: border-box; }
    body {
      margin: 0;
      font-family: ui-sans-serif, system-ui, -apple-system, Segoe UI, Roboto, sans-serif;
      background: var(--bg);
      color: var(--text);
      line-height: 1.5;
    }
    main {
      max-width: 920px;
      margin: 0 auto;
      padding: 40px 24px 64px;
    }
    h1 {
      margin: 0 0 8px;
      font-size: 28px;
      letter-spacing: -0.02em;
    }
    p.lead {
      margin: 0 0 24px;
      color: var(--muted);
      font-size: 15px;
    }
    .grid {
      display: grid;
      grid-template-columns: repeat(auto-fit, minmax(170px, 1fr));
      gap: 12px;
      margin-bottom: 24px;
    }
    .card {
      background: var(--surface);
      border: 1px solid var(--border);
      border-radius: 10px;
      padding: 14px 16px;
    }
    .label {
      font-size: 12px;
      color: var(--muted);
      margin-bottom: 4px;
    }
    .val {
      font-size: 20px;
      font-weight: 600;
    }
    .notice {
      background: var(--surface);
      border: 1px solid var(--border);
      border-left: 3px solid var(--accent);
      border-radius: 8px;
      padding: 14px 16px;
      margin-bottom: 28px;
      font-size: 14px;
    }
    code {
      background: #0b0e12;
      border: 1px solid var(--border);
      border-radius: 5px;
      padding: 2px 6px;
      font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
      font-size: 13px;
    }
    section {
      margin-top: 24px;
    }
    h2 {
      font-size: 16px;
      margin: 0 0 10px;
    }
    .table-wrap {
      background: var(--surface);
      border: 1px solid var(--border);
      border-radius: 10px;
      overflow: hidden;
    }
    table {
      width: 100%;
      border-collapse: collapse;
      font-size: 13px;
    }
    td {
      padding: 7px 14px;
      border-bottom: 1px solid #1f2732;
    }
    tr:last-child td { border-bottom: none; }
    td.path {
      font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
      color: var(--text);
    }
    td.num {
      text-align: right;
      color: var(--muted);
      font-variant-numeric: tabular-nums;
      width: 90px;
    }
  </style>
</head>
<body>
  <main>
    <h1>Sleek Client</h1>
    <p class="lead">Java / Fabric Minecraft mod workspace overview served on port ${PORT}.</p>

    <div class="grid">
      <div class="card"><div class="label">Minecraft</div><div class="val">${escapeHtml(mcVersion)}</div></div>
      <div class="card"><div class="label">Fabric Loader</div><div class="val">${escapeHtml(loaderVersion)}</div></div>
      <div class="card"><div class="label">Mod Version</div><div class="val">${escapeHtml(modVersion)}</div></div>
      <div class="card"><div class="label">Java Files</div><div class="val">${mainFiles.length + testFiles.length}</div></div>
      <div class="card"><div class="label">Total Lines</div><div class="val">${totalLines.toLocaleString()}</div></div>
    </div>

    <div class="notice">
      This repository is a Java / Fabric mod (not a browser app). JDK and Gradle are not installed in this preview container; to compile and run the JUnit tests locally, run <code>./gradlew test build</code>.
    </div>

    <section>
      <h2>Test Sources (${testFiles.length})</h2>
      <div class="table-wrap"><table>${renderGroup(testFiles)}</table></div>
    </section>

    <section>
      <h2>Main Sources (${mainFiles.length})</h2>
      <div class="table-wrap"><table>${renderGroup(mainFiles)}</table></div>
    </section>
  </main>
</body>
</html>`;
}

const server = http.createServer((req, res) => {
  const urlPath = (req.url || '/').split('?')[0];
  if (urlPath === '/health') {
    res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(JSON.stringify({ ok: true }));
    return;
  }
  const html = renderIndex();
  res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(html);
});

server.listen(PORT, '0.0.0.0', () => {
  console.log(`Sleek Client workspace overview listening on http://0.0.0.0:${PORT}`);
});
