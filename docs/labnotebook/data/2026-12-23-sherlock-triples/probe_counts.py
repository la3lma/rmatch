"""Count work on the supplied corpora only. This does not time an implementation."""
import csv,sys,json,hashlib
from pathlib import Path
root,out=map(Path,sys.argv[1:])
spec=json.loads((root/'index.json').read_text())
def load(k):
 d=root/k
 words=[(int(s),v) for s,v in (line.split('\t') for line in (d/'patterns.tsv').read_text().splitlines())]
 return words,(d/'corpus.bin').read_bytes().decode('utf-8')
def key(a,b):
 return ((ord(a)&127)<<5)|(ord(b)&31)
def verify(k,hits):
 assert len(hits)==spec[k]['hits']
 assert hashlib.sha256(''.join(sorted(hits)).encode()).hexdigest()==spec[k]['spans']
with (out/'candidate-counts.csv').open('w',newline='') as fp:
 w=csv.writer(fp)
 w.writerow('case shortest units probes full_checks hits spans_match'.split())
 for k in ('thunderbird-events','bgl-events','hdfs-events'):
  words,t=load(k)
  assert t.isascii() and all(v.isascii() for _,v in words)
  m=min(len(v) for _,v in words)
  shift=[m-1]*4096
  choices=[[] for _ in shift]
  for label,v in words:
   for j in range(m-1):
    b=key(v[j],v[j+1])
    shift[b]=min(shift[b],m-j-2)
    if j==m-2:choices[b].append((label,v))
  i=probes=checks=0
  hits=[]
  while i<=len(t)-m:
   b=key(t[i+m-2],t[i+m-1])
   probes+=1
   if not shift[b]:
    for label,v in choices[b]:
     checks+=1
     if t.startswith(v,i): hits.append(f'{label}:{i}:{i+len(v)}\n')
   i+=max(1,shift[b])
  verify(k,hits)
  w.writerow([k,m,len(t),probes,checks,len(hits),True])
for k in ('sherlock-dense','sherlock-miss','subtitles-zh'):
 [(label,v)],t=load(k)
 # Use UTF-16 unit positions, including for non-BMP text.
 u=t.encode('utf-16le')
 t=''.join(map(chr,memoryview(u).cast('H')))
 assert len(t)==spec[k]['utf16']
 all_starts=[i for i in range(len(t)-len(v)+1) if t[i]==v[0] and t[i+len(v)-1]==v[-1]]
 hits=[f'{label}:{i}:{i+len(v)}\n' for i in all_starts if t.startswith(v,i)]
 verify(k,hits)
 print(k,len(t),{x:t.count(x) for x in v},'first and last',len(all_starts),'hits',len(hits))
 if len(v)==3:
  stride=len(t)//32
  s=t[:32*stride:stride]
  assert sum(c==v[0] for c in s)>=2 and (max(map(ord,s))>255 or s.count(v[0])>=16)
  assert all(t[i:i+2] not in [v[:2],v[1:]] for i in range(stride//2,32*stride,stride))
  n=batch=count=0
  start=0
  while start<=len(t)-2-48:
   if any(t[i:i+2] in [v[:2],v[1:]] for i in range(start+1,start+49,2)):
    n+=1;count+=1
    if count==4:
     if start-batch<16*48: break
     batch=start;count=0
   start+=48
  print('pair filter positive blocks, fallback',n,start)
