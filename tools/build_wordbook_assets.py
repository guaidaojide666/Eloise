from pathlib import Path
import csv,json,re,hashlib,collections
import argparse
parser=argparse.ArgumentParser(description='Rebuild Eloise wordbooks from pinned ECDICT CSV; no network or private data.')
parser.add_argument('--source-dir',type=Path,default=Path('.gradle/wordbooks'))
args=parser.parse_args();root=Path(__file__).resolve().parents[1]
p=args.source_dir;csvfile=p/'ecdict.csv'
assert (p/'revision.txt').read_text().strip()=='39cfb9672c0906b63569e0453c2e6abfb9ab182a'
assert hashlib.sha256(csvfile.read_bytes()).hexdigest()=='d1ecbdf9ee2b920afb6f430ca6b6bb9f559588cf0dff86e04bd255f9390843cc'
assert hashlib.sha256((p/'LICENSE').read_bytes()).hexdigest()=='f8552dd246f61a4e064569eae6194a01c6b3d63b03bf27c6ca863593c549ed0f'
with csvfile.open(encoding='utf-8-sig',newline='')as f:
 rows=list(csv.DictReader(f))
print('Rows',len(rows),'tags',collections.Counter(t for r in rows for t in r.get('tag','').split()))
out=(root/'app/src/main/assets/wordbooks');out.mkdir(exist_ok=True)
sets={'cet4':{'cet4'},'cet6':{'cet4','cet6'},'ielts':{'ielts'},'toefl':{'toefl'},'graduate':{'ky'}}
report={}
for name,tags in sets.items():
 entries={}
 for row in rows:
  word=row['word'].lower().strip()
  if not tags.intersection(row.get('tag','').split())or not re.fullmatch("[a-z]+(?:['-][a-z]+)*",word)or len(word)>60:continue
  meaning=row.get('translation','').replace('\\n','；').replace('\n','；').replace('\t',' ').strip()[:500]
  entries.setdefault(word,{'word':word,'meaning':meaning})
 data=sorted(entries.values(),key=lambda r:r['word']);raw=(json.dumps(data,ensure_ascii=False,separators=(',',':'))+'\n').encode()
 (out/(name+'.json')).write_bytes(raw);report[name]={'count':len(data),'bytes':len(raw),'sha256':hashlib.sha256(raw).hexdigest()}
 print(name,report[name])
lic=(root/'app/src/main/assets/licenses/ecdict');lic.mkdir(exist_ok=True);(lic/'LICENSE.txt').write_bytes((p/'LICENSE').read_bytes())
source={'project':'https://github.com/skywind3000/ECDICT','revision':(p/'revision.txt').read_text().strip(),'sourceCsvSha256':hashlib.sha256(csvfile.read_bytes()).hexdigest(),'sourceCsvBytes':csvfile.stat().st_size,'licenseSha256':hashlib.sha256((p/'LICENSE').read_bytes()).hexdigest(),'outputs':report,'filters':'lowercase single English words, internal apostrophe/hyphen allowed; Chinese translation max500; CET6 includes CET4 and CET6 tags; not official current exam syllabi'}
(out/'sources.json').write_text(json.dumps(source,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
