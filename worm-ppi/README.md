# worm-ppi

BioGRID (tab3) and IntAct (PSI-MI XML 2.5) physical interactions of C. elegans in the flat WormMine `Interaction` class
(the InterMine `biogrid` and `psi` sources write the core Interaction/InteractionDetail/InteractionExperiment classes,
which this model does not have). Source type `worm-ppi`, one project.xml source per database:

* `ppi.format` = `biogrid-tab3` or `intact-psi25`
* `ppi.genes` = `worm_gene_ids.tsv` from `support/pubreact/prep_ppi_inputs.py` (WormMine) (WBGene, sequence name, public name, NCBI gene,
  UniProt accessions). BioGRID resolves NCBI gene id, then systematic name, then official symbol; IntAct the wormbase
  xref, then UniProt, then the orf/gene name alias. An identifier must map to exactly one gene; a record is skipped when
  a participant does not resolve.
* `ppi.exclude` = lines `WBGeneA|WBGeneB|PMID` of records to skip because WormBase (or, for IntAct, BioGRID) has them.
* `ppi.doi.pmid` (IntAct, optional) = lines `doi<TAB>PMID<TAB>title` made by `support/pubreact/intact_doi_pmid.py`. An experiment whose paper IntAct gives by DOI only gets the PubMed id of that DOI (the Publication then merges with the PubMed record and worm-pubmed fills it); a DOI without PMID keeps a DOI-only Publication with the title of the file (given only for DOIs no WormBase paper has).
* `ppi.source`, `ppi.dataset`.

Interaction identifiers are `BioGRID:<id>` and the IntAct id (`EBI-...`, `-n` suffix for the pairs of a multi-participant
entry). Negative IntAct interactions, genetic BioGRID interactions and records with a non-worm partner are not loaded.
Bait and target genes are set where the experiment defines them (BioGRID affinity capture, two-hybrid, proximity label;
IntAct bait/prey roles).
