# uniprot-worm

The `uniprot` source of InterMine 5.0.6 with changes for WormMine. Classes are renamed (`UniprotWormConverter`,
`UniprotWormConfig`, `UniprotWormEntry`), the configuration is `uniprot-worm_config.properties`, the keys are
`uniprot-worm_keys.properties`.

## Why a copy

WormBase proteins have the identifier `CE00001` (C. elegans), `CBP01857` (C. briggsae), `BM00002` (B. malayi), `SRP00001`
(S. ratti) in the `wormbase-acedb` source. The stock source makes a Protein per UniProt entry, keyed on the md5 checksum of
the sequence (or the accession), so every protein would exist twice. WormBase also gives one UniProt accession to several of
its proteins (946 accessions, about 2,000 C. elegans proteins), so keying on `primaryAccession` would merge those WormBase
proteins into one.

UniProt lists the WormBase protein ids of an entry:

    <dbReference type="WormBase" id="T01C8.1b">
      <property type="protein sequence ID" value="CE31223"/>
      <property type="gene ID" value="WBGene00020142"/>

## Changes

- `[taxon].protein-id-dbref = WormBase` (config): the "protein sequence ID" values of that dbReference are the identifiers of
  the proteins of the entry. The first (sorted) id is the `primaryIdentifier` of the entry's Protein; every other id gets a copy
  of its attributes, references and collections (accession, genes, keywords, EC numbers, comments, publications), so no
  WormBase protein is lost. Components, synonyms and cross references stay on the first protein.
- UniProt canonical protein (`canonical.file`, tab separated accession, WormBase protein id, method; made by
  `support/scripts/deploy/canonical_proteins.py` in WormMine): UniProt coordinates are positions in the UniProt canonical
  sequence, and the WormBase isoforms that share an accession have other sequences. `Protein.isUniprotCanonical` is true only
  for the WormBase protein(s) whose sequence equals the UniProt canonical one (md5, length as fallback) and the UniProt
  features (`UniProtFeature`) are attached only to those. The other proteins keep accession, genes, keywords and so on.
  The property must use `value=` with the absolute path: the integrate plugin passes only `value` to the converter (`location`
  is honoured for src.data.dir and src.data.file only). The source fails when the file is not set, missing, empty or matches no
  entry, unless `canonical.optional` is `true` (then an entry that names one protein marks it canonical, an entry that names
  several marks none). It logs the file, its accession and row counts and the number of proteins marked canonical.
  An entry with WormBase ids that is not in the file has no canonical protein (sequence differs, e.g. most C. briggsae
  proteins); the proteins keep their position-less InterPro domain links. Entries without WormBase ids (UniProt-only Proteins)
  stay canonical.
- An id is given to the first entry that names it (Swiss-Prot is read before TrEMBL); an entry whose ids are all taken is
  skipped.
- Entries that name WormBase proteins have no sequence, length, md5checksum or molecular weight (WormBase owns them; an entry
  can cover proteins with different sequences) and no UniProt isoform Proteins (the isoforms are WormBase proteins).
- `[taxon].linked-only = true`: entries without a WormBase protein id are not loaded.
- The keys are `Protein.primaryIdentifier` and `Gene.primaryIdentifier`; genes are the WormBase gene ids of the "gene ID"
  property (`gene-designation`), so they merge with the genes of `wormbase-acedb`.

Everything else (features, comments, keywords, EC numbers, publications, cross references, entries without WormBase ids for
organisms that are not linked-only) is as in the stock source.

## Source in project.xml

    <source name="uniprot-worm" type="uniprot-worm">
      <property name="uniprot.organisms" value="6239 6238 6279 34506"/>
      <property name="src.data.dir" location="&datadir;/uniprot"/>
      <property name="loadfragments" value="true"/>
      <property name="canonical.file" value="&datadir;/uniprot/canonical_proteins.tsv"/>
    </source>

Input files `<taxon>_uniprot_sprot.xml` and `<taxon>_uniprot_trembl.xml` (support/scripts/deploy/uniprot.sh in WormMine).
Load after `wb-acedb-gene`, `wb-acedb-protein` and `wb-acedb-paper`. `genomic_priorities.properties` gives `Protein.primaryAccession`
to this source first.
