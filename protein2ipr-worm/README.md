# protein2ipr-worm

The `protein2ipr` source of InterMine 5.0.6 with changes for WormMine (`Protein2iprWormConverter`).

- The regions are attached to the proteins by `primaryIdentifier`. The converter reads the loaded proteins (accession and
  primaryIdentifier, organisms of `protein2ipr.organisms`) from the object store `osAlias`, and stores one
  ProteinDomainRegion per line and per protein that carries the accession. Stock `protein2ipr` keys the Protein on
  `primaryAccession`, which would merge the WormBase proteins that share an accession.
- `proteinFile` (tab separated accession and primaryIdentifier) replaces the object store query (tests).
- The input may be gzipped (`protein2ipr.dat.gz`) and may be a subset of protein2ipr.dat.
- Signatures of unknown databases are logged, not fatal; `NF` identifiers are NCBIfam.

Load after `uniprot-worm`, the WormBase protein sources and `interpro`:

    <source name="protein2ipr-worm" type="protein2ipr-worm">
      <property name="src.data.dir" location="&datadir;/interpro"/>
      <property name="src.data.dir.includes" value="protein2ipr.dat.gz"/>
      <property name="protein2ipr.organisms" value="6239 6238 6279 34506"/>
      <property name="osAlias" value="os.production"/>
    </source>
