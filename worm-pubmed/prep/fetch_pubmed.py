#!/usr/bin/env python3
"""Cache PubMed efetch XML for a PMID list (one per line). Resumable: one gz file per batch under OUTDIR.
usage: fetch_pubmed.py pmids.txt OUTDIR [batch=200] [limit_batches]
Rate limit: 3 requests/s without an API key (NCBI_API_KEY env, never printed), 10/s with one."""
import sys,os,time,gzip,urllib.request,urllib.parse
pm,out=sys.argv[1],sys.argv[2]
bs=int(sys.argv[3]) if len(sys.argv)>3 else 200
lim=int(sys.argv[4]) if len(sys.argv)>4 else 10**9
os.makedirs(out,exist_ok=True)
ids=[l.strip() for l in open(pm) if l.strip().isdigit()]
key=os.environ.get("NCBI_API_KEY","")
gap=0.11 if key else 0.36
t0=time.time(); done=0; nb=0
for i in range(0,len(ids),bs):
    fn="%s/pubmed_%06d.xml.gz"%(out,i//bs)
    if os.path.exists(fn): continue
    if nb>=lim: break
    params={"tool":"wormmine","db":"pubmed","retmode":"xml","rettype":"abstract","id":",".join(ids[i:i+bs])}
    if key: params["api_key"]=key
    data=urllib.parse.urlencode(params).encode()
    for attempt in range(6):
        try:
            with urllib.request.urlopen(urllib.request.Request("https://eutils.ncbi.nlm.nih.gov/entrez/eutils/efetch.fcgi",data=data),timeout=120) as r:
                body=r.read()
            if b"</PubmedArticleSet>" not in body[-200:]: raise IOError("truncated")
            break
        except Exception as e:
            print("retry",i//bs,attempt,type(e).__name__,flush=True); time.sleep(2*(attempt+1))
    else:
        print("FAILED batch",i//bs); sys.exit(1)
    with gzip.open(fn+".tmp","wb") as f: f.write(body)
    os.rename(fn+".tmp",fn)
    nb+=1; done+=len(ids[i:i+bs]); time.sleep(gap)
    if nb%10==0: print("batches",nb,"pmids",done,"elapsed %.0fs"%(time.time()-t0),flush=True)
print("done batches",nb,"pmids",done,"elapsed %.0fs"%(time.time()-t0))
