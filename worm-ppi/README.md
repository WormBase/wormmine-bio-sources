# worm-ppi

BioGRID (tab3) and IntAct (PSI-MI XML 2.5) physical interactions of C. elegans in the flat WormMine `Interaction` class
(the InterMine `biogrid` and `psi` sources write the core Interaction/InteractionDetail/InteractionExperiment classes,
which this model does not have). Source type `worm-ppi`, one project.xml source per database:

* `ppi.format` = `biogrid-tab3` or `intact-psi25`
* `ppi.geneIdFile` = `worm_gene_ids.tsv` from `prep/prep_ppi_inputs.py` (WBGene, sequence name, public name, NCBI gene,
  UniProt accessions). BioGRID resolves NCBI gene id, then systematic name, then official symbol; IntAct the wormbase
  xref, then UniProt, then the orf/gene name alias. An identifier must map to exactly one gene; a record is skipped when
  a participant does not resolve.
* `ppi.excludeFile` = lines `WBGeneA|WBGeneB|PMID` of records to skip because WormBase (or, for IntAct, BioGRID) has them.
* `ppi.dataSourceName`, `ppi.dataSetTitle`.

Interaction identifiers are `BioGRID:<id>` and the IntAct id (`EBI-...`, `-n` suffix for the pairs of a multi-participant
entry). Negative IntAct interactions, genetic BioGRID interactions and records with a non-worm partner are not loaded.
Bait and target genes are set where the experiment defines them (BioGRID affinity capture, two-hybrid, proximity label;
IntAct bait/prey roles).
