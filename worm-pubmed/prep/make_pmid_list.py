#!/usr/bin/env python3
"""PMID list for fetch_pubmed.py: every PubMed id of the WormBase papers, plus the ids of the other sources that create
Publication stubs and are given as extra files (BioGRID tab3: column "Publication Source"; IntAct PSI-MI XML: bibref
primaryRef).

usage: make_pmid_list.py <Paper.xml.gz> [extra input files ...] > pmids.txt
"""
import gzip, re, sys

ids = set()
with gzip.open(sys.argv[1], "rt", encoding="utf-8", errors="replace") as f:
    text = ""
    for line in f:
        if line.startswith("<Paper>"):
            m = re.search(r"<Database>MEDLINE\s*<Database_field>PMID\s*<Text>(\d+)", text)
            if m:
                ids.add(m.group(1))
            text = line
        else:
            text += line
    m = re.search(r"<Database>MEDLINE\s*<Database_field>PMID\s*<Text>(\d+)", text)
    if m:
        ids.add(m.group(1))
for path in sys.argv[2:]:
    with open(path, encoding="utf-8", errors="replace") as f:
        for line in f:
            if path.endswith(".txt"):
                cols = line.rstrip("\n").split("\t")
                if len(cols) > 14 and cols[14].startswith("PUBMED:"):
                    ids.add(cols[14][7:])
            else:
                for m in re.finditer(r'<bibref>\s*<xref>\s*<primaryRef db="pubmed"[^>]*? id="(\d+)"', line):
                    ids.add(m.group(1))
print("\n".join(sorted(ids, key=int)))
