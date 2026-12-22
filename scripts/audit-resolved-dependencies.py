#!/usr/bin/env python3
"""Query OSV for resolved Maven project, plugin and distribution components.

Collect plugin/project files with the commands documented in the maintenance
report. This script inventories data; a clean result is not a security proof.
"""
import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import ssl
from http.client import HTTPSConnection
import defusedxml.ElementTree as ET
import zipfile

ap = argparse.ArgumentParser(description=__doc__)
ap.add_argument('--plugins', type=Path, required=True)
ap.add_argument('--project-tree', type=Path, action='append', required=True)
ap.add_argument('--pom', type=Path, action='append', required=True)
ap.add_argument('--maven-home', type=Path, required=True)
ap.add_argument('--maven-extra-metadata', type=Path, required=True, help='Hash-verified Maven coordinates for jars lacking pom.properties')
ap.add_argument('--extra-components', type=Path, help='Explicitly identified provisioned components, with provenance')
ap.add_argument('--output', type=Path, required=True)
args = ap.parse_args()
components = {}
inputs = {}
def add(g, a, v, origin):
    if g != 'no.rmz':
        components.setdefault((g, a, v), set()).add(origin)
def track(p):
    inputs[str(p)] = hashlib.sha256(p.read_bytes()).hexdigest()
def walk(n, origin):
    add(n['groupId'], n['artifactId'], n['version'], origin + ':' + n.get('scope', ''))
    for c in n.get('children', []):
        walk(c, origin)
for p in args.project_tree:
    track(p)
    n = json.loads(p.read_text())
    walk(n, 'project:' + n['artifactId'])
configured = set()
ns = {'m': 'http://maven.apache.org/POM/4.0.0'}
for p in args.pom:
    track(p)
    for n in ET.parse(p, forbid_dtd=True, forbid_entities=True, forbid_external=True).findall('.//m:plugin', ns):
        configured.add(n.findtext('m:groupId', default='org.apache.maven.plugins', namespaces=ns) + ':' + n.findtext('m:artifactId', namespaces=ns))
track(args.plugins)
plugin = None
resolved_plugins = set()
for line in args.plugins.read_text().splitlines():
    m = re.fullmatch(r'(\s+)([^:\s]+):([^:\s]+):(jar|pom):([^:\s]+)(?::/.*)?', line.rstrip())
    if not m:
        continue
    indent, g, a, typ, v = m.groups()
    if len(indent) == 3:
        plugin = g + ':' + a + ':' + v
        resolved_plugins.add(g + ':' + a)
    assert plugin, 'dependency without plugin header'
    add(g, a, v, 'plugin:' + plugin)
assert len(resolved_plugins) >= 10, 'Incomplete or unsupported plugin inventory'
missing = configured - resolved_plugins
assert not missing, 'Configured plugins missing from resolver inventory: ' + repr(missing)
track(args.maven_extra_metadata)
extra_metadata = json.loads(args.maven_extra_metadata.read_text())
unidentified = []
maven_jars = sorted((args.maven_home/'lib').rglob('*.jar')) + sorted((args.maven_home/'boot').glob('*.jar'))
assert len(maven_jars) >= 30, 'Missing or incomplete Maven distribution'
for p in maven_jars:
    track(p)
    found = False
    with zipfile.ZipFile(p) as z:
        for entry in z.namelist():
            if entry.startswith('META-INF/maven/') and entry.endswith('/pom.properties'):
                props = dict(t.strip().split('=', 1) for t in z.read(entry).decode().splitlines() if '=' in t and not t.lstrip().startswith('#'))
                add(props['groupId'], props['artifactId'], props['version'], 'maven-runtime:' + p.name)
                found = True
    if not found:
        meta = extra_metadata.get(p.name)
        if meta:
            assert hashlib.sha256(p.read_bytes()).hexdigest() == meta['sha256'], 'Maven component hash changed: ' + p.name
            add(meta['groupId'], meta['artifactId'], meta['version'], 'maven-runtime:' + p.name)
        else:
            unidentified.append(p.name)
assert not unidentified, 'Maven jars without component metadata: ' + repr(unidentified)
if args.extra_components:
    track(args.extra_components)
    for entry in json.loads(args.extra_components.read_text()):
        add(entry['groupId'], entry['artifactId'], entry['version'], entry['origin'])
keys = sorted(components)
queries = [{'package': {'ecosystem': 'Maven', 'name': g + ':' + a}, 'version': v} for g,a,v in keys]
try:
    import certifi
    context = ssl.create_default_context(cafile=certifi.where())
except ImportError:
    context = ssl.create_default_context()
context.set_alpn_protocols(['http/1.1'])
connection = HTTPSConnection('api.osv.dev', timeout=90, context=context)
try:
    connection.request('POST', '/v1/querybatch', body=json.dumps({'queries':queries}).encode(),
                       headers={'Content-Type':'application/json'})
    response = connection.getresponse()
    if response.status != 200:
        raise RuntimeError('OSV query failed with HTTP status ' + str(response.status))
    result = json.load(response)
finally:
    connection.close()
assert len(result['results']) == len(keys)
rows=[]
for key, r in zip(keys, result['results']):
    assert not r.get('next_page_token'), 'Paginated OSV result requires follow-up'
    origins=sorted(components[key])
    active=any(not o.startswith('plugin:') or ':'.join(o.split(':')[1:3]) in configured for o in origins)
    rows.append({'groupId':key[0], 'artifactId':key[1], 'version':key[2], 'origins':origins, 'configured_or_runtime':active, 'advisories':r.get('vulns',[])})
findings=[r for r in rows if r['advisories']]
report={'queried_utc':datetime.now(timezone.utc).isoformat(),'source':'https://api.osv.dev/v1/querybatch','inputs_sha256':inputs,'configured_plugins':sorted(configured),'component_versions':len(rows),'configured_or_runtime_findings':[r for r in findings if r['configured_or_runtime']],'unused_implicit_plugin_findings':[r for r in findings if not r['configured_or_runtime']],'findings':findings,'inventory':rows}
args.output.parent.mkdir(parents=True,exist_ok=True)
args.output.write_text(json.dumps(report,indent=2)+'\n')
print(json.dumps({'component_versions':len(rows),'configured_or_runtime_findings':report['configured_or_runtime_findings'],'unused_implicit_affected_versions':len(report['unused_implicit_plugin_findings'])},indent=2))
