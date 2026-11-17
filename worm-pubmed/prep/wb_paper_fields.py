#!/usr/bin/env python3
"""Which bibliographic fields the WormBase paper already has, per PMID, for worm-pubmed (pubmed.wormbaseFieldsFile).

usage: wb_paper_fields.py <Paper.xml.gz> > wb_paper_fields.tsv
output: PMID <tab> comma separated subset of title, journal, volume, pages, year, month, doi, firstAuthor, authors
(issue is not in paper_mapping.properties, so it is never listed). The tests must stay equal to the XPaths of
paper_mapping.properties: title /Paper/Reference/Title/Text, journal .../Journal/Text, volume .../Volume/Txt,
pages .../Page/Txt, year and month from .../Publication_date/Text (YYYY[-MM...]), doi Name/Text 'doi10.' prefix,
firstAuthor and authors from /Paper/Author/Author.
"""
import gzip, re, sys


def has(pattern, text):
    m = re.search(pattern, text, re.S)
    return bool(m and m.group(1).strip())


def objects(path):
    with gzip.open(path, "rt", encoding="utf-8", errors="replace") as f:
        buf = []
        for line in f:
            if line.startswith("<Paper>"):
                if buf:
                    yield "".join(buf)
                buf = [line]
            elif buf:
                buf.append(line)
        if buf:
            yield "".join(buf)


for t in objects(sys.argv[1]):
    pm = re.search(r"<Database>MEDLINE\s*<Database_field>PMID\s*<Text>(\d+)", t)
    if not pm:
        continue
    ref = re.search(r"<Reference>(.*?)</Reference>", t, re.S)
    ref = ref.group(1) if ref else ""
    date = re.search(r"<Publication_date>\s*<Text>([^<]*)</Text>", ref, re.S)
    date = date.group(1).strip() if date else ""
    f = []
    if has(r"<Title>\s*<Text>(.*?)</Text>", ref):
        f.append("title")
    if has(r"<Journal>\s*<Text>(.*?)</Text>", ref):
        f.append("journal")
    if has(r"<Volume>\s*<Txt>([^<]*)</Txt>", ref):
        f.append("volume")
    if has(r"<Page>\s*<Txt>([^<]*)</Txt>", ref):
        f.append("pages")
    if re.match(r"\d{4}", date):
        f.append("year")
    if re.match(r"\d{4}-\d{2}", date):
        f.append("month")
    if re.search(r"<Name>(?:(?!</Name>).)*?<Text>doi10\.[^\n]+?</Text>", t, re.S):
        f.append("doi")
    authors = re.search(r"<Author>\s*<Author>([^<\n]+)", t)
    if authors and authors.group(1).strip():
        f.append("firstAuthor")
        f.append("authors")
    print(pm.group(1) + "\t" + ",".join(f))
