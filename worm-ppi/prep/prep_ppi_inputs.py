#!/usr/bin/env python3
"""Inputs of the worm-ppi source, built from the WormBase dumps and the BioGRID tab3 file.

usage: prep_ppi_inputs.py <WS dump dir (Gene/Paper/Interaction .xml.gz)> <BioGRID C. elegans tab3.txt> <out dir> [gene_ids.txt]

The optional gene_ids.txt (one WBGene id per line, the list the Gene source loads) restricts the gene table, so that no
interaction refers to a gene the mine does not have (an organism-less Gene stub otherwise).

writes
  worm_gene_ids.tsv         C. elegans genes: WBGene, sequence name, public name, NCBI gene id, UniProt accessions
  exclude_biogrid.txt       WBGeneA|WBGeneB|PMID of every WormBase physical interaction (pair sorted)
  exclude_intact.txt        the same plus every BioGRID record that will be loaded (IntAct skips what BioGRID has)
The BioGRID gene resolution here must stay equal to WormPpiConverter (NCBI gene id, then systematic name, then
official symbol, only when the identifier maps to exactly one gene).
"""
import csv, gzip, itertools, os, re, sys
from collections import defaultdict

dump, biogrid, out = sys.argv[1:4]
only = set(open(sys.argv[4]).read().split()) if len(sys.argv) > 4 else None
os.makedirs(out, exist_ok=True)


def objects(path, tag):
    with gzip.open(path, "rt", encoding="utf-8", errors="replace") as f:
        buf = []
        for line in f:
            if line.startswith("<" + tag + ">"):
                if buf:
                    yield "".join(buf)
                buf = [line]
            elif buf:
                buf.append(line)
        if buf:
            yield "".join(buf)


def first(pattern, text):
    m = re.search(pattern, text, re.S)
    return m.group(1).strip() if m else ""


genes = {}
by_entrez, by_seq, by_pub = defaultdict(set), defaultdict(set), defaultdict(set)
for t in objects(os.path.join(dump, "Gene.xml.gz"), "Gene"):
    m = re.match(r"<Gene>(WBGene\d+)", t)
    if not m or first(r"<Identity>.*?<Species>([^<\n]+)", t) != "Caenorhabditis elegans":
        continue
    g = m.group(1)
    if only is not None and g not in only:
        continue
    seq = first(r"<Sequence_name>\s*<Gene_name>([^<]+)", t)
    pub = first(r"<Public_name>\s*<Gene_name>([^<]+)", t)
    ncbi = first(r"<Database>NCBI\s*<Database_field>gene\s*<Text>(\d+)", t)
    up = sorted(set(re.findall(
        r"<Database>(?:SwissProt|TrEMBL|UniProt|UniProt_GCRP)\s*<Database_field>UniProtAcc\s*<Text>([^<]+)", t)))
    genes[g] = (seq, pub, ncbi, ",".join(up))
    for d, k in ((by_entrez, ncbi), (by_seq, seq), (by_pub, pub)):
        if k:
            d[k].add(g)
with open(os.path.join(out, "worm_gene_ids.tsv"), "w") as o:
    for g, (seq, pub, ncbi, up) in sorted(genes.items()):
        o.write("\t".join([g, seq, pub, ncbi, up]) + "\n")
print("genes", len(genes))

pmid = {}
for t in objects(os.path.join(dump, "Paper.xml.gz"), "Paper"):
    m = re.match(r"<Paper>(WBPaper\d+)", t)
    p = re.search(r"<Database>MEDLINE\s*<Database_field>PMID\s*<Text>(\d+)", t)
    if m and p:
        pmid[m.group(1)] = p.group(1)

wb = set()
n = 0
for t in objects(os.path.join(dump, "Interaction.xml.gz"), "Interaction"):
    ty = re.search(r"<Interaction_type>\s*<(\w+)>", t)
    if not ty or ty.group(1) != "Physical" or "<Interactor>" not in t:
        continue
    n += 1
    gs = sorted(set(re.findall(r"<Gene>(WBGene\d+)", t.split("<Interactor>")[1].split("</Interactor>")[0])))
    ps = {pmid.get(p, "") for p in re.findall(r"<Paper>\s*<Paper>(WBPaper\d+)", t)} or {""}
    pairs = list(itertools.combinations(gs, 2)) or ([(gs[0], gs[0])] if gs else [])
    for a, b in pairs:
        for p in ps:
            wb.add("%s|%s|%s" % (a, b, p))
with open(os.path.join(out, "exclude_biogrid.txt"), "w") as o:
    o.write("\n".join(sorted(wb)) + "\n")
print("WormBase physical interactions", n, "exclude keys", len(wb))


def uniq(d, k):
    return next(iter(d[k])) if k and len(d.get(k, ())) == 1 else None


bg = set()
for r in csv.reader(open(biogrid), delimiter="\t"):
    if r[0].startswith("#") or r[12] != "physical" or r[15] != "6239" or r[16] != "6239":
        continue
    a = uniq(by_entrez, r[1]) or uniq(by_seq, r[5]) or uniq(by_pub, r[7])
    b = uniq(by_entrez, r[2]) or uniq(by_seq, r[6]) or uniq(by_pub, r[8])
    if not a or not b:
        continue
    p = r[14][7:] if r[14].startswith("PUBMED:") else ""
    k = "%s|%s|%s" % (min(a, b), max(a, b), p)
    if k not in wb:
        bg.add(k)
with open(os.path.join(out, "exclude_intact.txt"), "w") as o:
    o.write("\n".join(sorted(wb | bg)) + "\n")
print("BioGRID keys that will load", len(bg))
