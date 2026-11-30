"""Extract WordNet 3.0 Morphy vocabulary and exception files; keep its license."""
import hashlib
import json
from pathlib import Path
import zipfile

source = Path('.gradle/reference/wordnet.zip')
output = Path('app/src/main/assets/wordnet')
output.mkdir(parents=True, exist_ok=True)
with zipfile.ZipFile(source) as archive:
    for pos in ['noun', 'verb', 'adj', 'adv']:
        lines = archive.read('wordnet/index.' + pos).decode().splitlines()
        lemmas = sorted({line.split()[0] for line in lines if line and not line.startswith(' ') and '_' not in line.split()[0]})
        (output / (pos + '.txt')).write_text('\n'.join(lemmas), encoding='utf-8')
        (output / (pos + '.exc')).write_bytes(archive.read('wordnet/' + pos + '.exc'))
    (output / 'LICENSE').write_bytes(archive.read('wordnet/LICENSE'))
(output / 'source.json').write_text(json.dumps(dict(
    source='https://raw.githubusercontent.com/nltk/nltk_data/gh-pages/packages/corpora/wordnet.zip',
    version='WordNet 3.0', sha256=hashlib.sha256(source.read_bytes()).hexdigest()), indent=2))
print('Extracted WordNet 3.0 morphology assets')
