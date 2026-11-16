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

1. `prep/make_pmid_list.py` builds the PMID list from `Paper.xml.gz` (and the BioGRID/IntAct files, which create
   Publication stubs for PMIDs the papers lack).
2. `prep/fetch_pubmed.py pmids.txt <dir>` fetches efetch XML in batches of 200 into `pubmed_NNNNNN.xml.gz` files,
   resumable (existing files are kept), 3 requests/s (10/s when `NCBI_API_KEY` is set). WS298: 35,511 PMIDs in 6 min.
3. The source reads the directory (`src.data.dir.includes = pubmed_*.xml.gz`). Each record becomes a Publication keyed on
   `pubMedId` (`Publication.key_pubmed`), merged into the Publication that `wb-acedb-paper` made from the same PMID.
   `genomic_priorities.properties` gives `wb-acedb-paper` the priority on every field both set, so PubMed fills only
   what is missing. Authors are not loaded (`pubmed.loadAuthors=false`).

PubMed book records (GeneReviews, `PubmedBookArticle`) are not loaded: 71 of the 35,511 WS298 PMIDs.
