# worm-reactome

Reactome pathways for C. elegans genes from `Ensembl2Reactome_All_Levels.txt` (https://reactome.org/download/current/).
For C. elegans that file lists WormBase gene ids (WBGene00000001) and transcript names (AC3.2.1); only the WBGene rows
are used, the transcript rows lead to the same genes. The Gene item carries `primaryIdentifier` only and merges with the
WormBase gene, so the source needs neither UniProt data nor the `uniprot` source. It sets `Pathway.genes`
(`Gene.pathways` is the reverse), not `Protein.pathways`.

Pathway items merge on `identifier` (`Pathway.key_identifier`); the InterMine `reactome` source has no Pathway key, so
do not load both without adding the key there.

Property `reactome.taxonId` (default 6239) and `reactome.organismName` (default Caenorhabditis elegans) choose the rows.
Filter the file with `grep -a "Caenorhabditis elegans"` to keep the data directory small (all species: 93 MB).
