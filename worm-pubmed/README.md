# worm-pubmed

Loads PubMed records for the WormBase papers: abstract, DOI, MeSH headings, and any bibliographic field the WormBase
paper lacks. Replaces the InterMine `update-publications` source for this mine.

## Why not `update-publications`

`EntrezPublicationsRetriever` (5.0.6) is not usable as it is:

* It reads the Publications out of the production object store and fetches only those with a null `title`, `year` or
  `firstAuthor`. WormBase papers have all three, so no abstract or MeSH term would ever be loaded for them.
* Its cache is a Berkeley DB in `java.io.tmpdir`, lost with the container, and it fetches during the build (35,511
  PMIDs, 178 POST requests of 200).
* It always adds PubMed authors, a collection that is merged as a union with the WormBase authors (a different
  spelling gives a second Author on the paper).

## How it works

1. `support/pubreact/make_pmid_list.py (WormMine)` builds the PMID list from `Paper.xml.gz` (and the BioGRID/IntAct files, which create
   Publication stubs for PMIDs the papers lack).
2. `support/pubreact/fetch_pubmed.py pmids.txt <dir>` fetches efetch XML in batches of 200 into `pubmed_NNNNNN.xml.gz` files,
   resumable (existing files are kept), 3 requests/s (10/s when `NCBI_API_KEY` is set). WS298: 35,511 PMIDs in 6 min.
3. `support/pubreact/wb_paper_fields.py Paper.xml.gz > wb_paper_fields.tsv` lists, per PMID, the fields the WormBase paper already
   has (it reproduces the XPaths of `paper_mapping.properties`; on the WS298 scratch load it agrees with the loaded
   Publication rows on all 35,512 papers for title, journal, year, month, volume, pages, DOI and first author).
4. The source reads the directory (`src.data.dir.includes = pubmed_*.xml.gz`). Each record becomes a Publication keyed on
   `pubMedId` (`Publication.key_pubmed`), merged into the Publication that `wb-acedb-paper` made from the same PMID.

## Fill-only without priorities

The object store integration cannot fill missing fields through `genomic_priorities.properties`: the data tracker
records every field of a stored item as set by its source, null or not, so a source with a priority entry wins a field
even with no value (tested: with `Publication.volume = wb-acedb-paper, *` none of the 6,585 papers without a volume got
one from PubMed). Without an entry, two different non-null values abort the load with "Conflicting values for field".
So the converter itself leaves out every field in `wb_paper_fields.tsv`, and no priority entries are needed.

Authors: `pubmed.authors` is `missing` (default, PubMed authors only for papers without WormBase authors), `true`
or `false`; the Author collection is a union, a different spelling would add second authors.

PubMed book records (GeneReviews, `PubmedBookArticle`) are not loaded: 71 of the 35,511 WS298 PMIDs.
