# protein2ipr-worm

The `protein2ipr` source of InterMine 5.0.6 with changes for WormMine (`Protein2iprWormConverter`).

- The regions are attached to the proteins by `primaryIdentifier`. The converter reads the loaded proteins (accession and
  primaryIdentifier and isUniprotCanonical, organisms of `protein2ipr.organisms`) from the object store `osAlias`.
  Stock `protein2ipr` keys the Protein on `primaryAccession`, which would merge the WormBase proteins that share an accession.
- The coordinates in protein2ipr.dat are positions in the UniProt canonical sequence, which only one of the WormBase isoforms
  of an accession has (`uniprot-worm` sets `isUniprotCanonical` on it). That protein gets one ProteinDomainRegion with start
  and end per line. The other proteins that carry the accession get the domain link without coordinates: one region without
  start and end per protein and signature.
- `proteinFile` (tab separated accession, primaryIdentifier, optional `true` or `false` for canonical, default true) replaces
  the object store query (tests).
- The input may be gzipped (`protein2ipr.dat.gz`) and may be a subset of protein2ipr.dat.
- Signatures of unknown databases are logged, not fatal; `NF` identifiers are NCBIfam.

Load after `uniprot-worm`, the WormBase protein sources and `interpro`:

    <source name="protein2ipr-worm" type="protein2ipr-worm">
      <property name="src.data.dir" location="&datadir;/interpro"/>
      <property name="src.data.dir.includes" value="protein2ipr.dat.gz"/>
      <property name="protein2ipr.organisms" value="6239 6238 6279 34506"/>
      <property name="osAlias" value="os.production"/>
    </source>
