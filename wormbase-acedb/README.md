Sample source invocation:

	<source name="wb-acedb-gene" type="wormbase-acedb" dump="true">
		<property name="src.data.dir" location="&datadir;/wormbase-acedb/gene/XML" />
		<!--
			This file maps intermine data classes to an XPath query.
		-->
		<property name="mapping.file"	
			value="&datadir;/wormbase-acedb/gene/mapping/wormbase-acedb-gene.properties"/> 
		<!-- 
		File specifying the primary keys to use for this source
		Usually this source's keys.properties file.  Keys must end in ".key"
		-->
		<property name="key.file" 
			value="../../bio/sources/wormbase-acedb/resources/wormbase-acedb_keys.properties"/>
		
		<!-- 
		This property specifies the intermine class type this source loads.
		Must use proper CamelCase
		-->
		<property name="source.class" value="Gene"/>
		
		<!--
		Optional.
		This specifies where the XML rejects file should go.  This file stores all XML records
		which could not be parsed
		-->
		<property name="rejects.file" 
			value="&datadir;/wormbase-acedb/gene/wormbase-acedb-gene-rejects.xml"/>
			
		
		<property name="data.set" value="AceDB XML (Gene)"/>
	</source> 


===Mapping file format===

Sample: 
primaryIdentifier		= /Variation/text()[1]
symbol					= /Variation/Name[1]/Public_name[1]/Variation_name[1]/text()[1]
if.naturalVariant		= /XPATH/... 

gene.primaryIdentifier 	= /Variation/Affects[1]/Gene[1]/Gene[1]/text()[1]

phenotypesObserved.primaryIdentifier 	= /Variation/Description[1]/Phenotype[1]/Phenotype



===Synonyms, cross references and joined values===

Three key prefixes work in every mapping file, for every source class. The XPath must select the
elements that hold the values; the text used is the element's own text (evidence children such as
Paper_evidence are ignored), trimmed, and empty texts are dropped.

synonym.<type>	= XPath
	One Synonym(value, type, subject) item per distinct text. Values equal to the object's symbol,
	primaryIdentifier or name are skipped, and a value is stored once per object even if several
	synonym.* lines select it (the alphabetically first type wins). The source class must be a BioEntity.
	Synonym.type is added in wormbase-acedb_additions.xml.

xref.<DataSource>	= XPath
xrefprefix.<DataSource>	= text put in front of every identifier (optional)
	One CrossReference(identifier, source, subject) per distinct (source, identifier). The DataSource
	item is created once per name (key: name). The source class must be a BioEntity.
	Gene and CDS carry Enzyme Commission numbers (for example 3.1.1.7) under the dump tag KEGG/KEGG_id;
	they are loaded as xref.EC, DataSource "EC". Molecule KEGG COMPOUND ids stay xref.KEGG\ Compound.

join.<field>	= XPath
joinsep.<field>	= separator (optional, default " | ")
	All distinct texts, in document order, joined into the attribute <field>. Do not also give <field>
	a plain mapping line.
	Convention: every free-text remark field (remark on Allele, Strain, CDS, RNAi, GeneClass) uses the
	default separator " | ", with no joinsep line. Lists of short values (Strain otherName, madeBy,
	sampledBy, associatedOrganisms) set joinsep to "; ". Remarks are joined on one line, never on a
	newline, so they display the same in the report page and in exports.

Keys end at the first unescaped space: write a name with a space as xref.NCBI\ Gene, and a separator
with leading or trailing space as  | . Several XPaths for one type or source are combined
with the union operator. Keep each expression under the JDK limit of 100 XPath operators.

Sample (Gene):
	synonym.Other_name	= /Gene/Identity/Name/Other_name/Gene_name
	xref.NCBI\ Gene	= /Gene/Identity/DB_info/Database/Database[normalize-space(text()[1])='NCBI']/Database_field[normalize-space(text()[1])='gene']/Text

===Sources and load order (WS298)===

One keys file (wormbase-acedb_keys.properties) and one additions file (wormbase-acedb_additions.xml) serve all
sources. The source.class values and the mapping files (WormMine support/properties_xpath):

	Organism (species), Publication (paper, paper_entities), Gene, Transcript, CDS, Protein, Allele (variation),
	Phenotype, ExpressionPattern, AnatomyTerm, LifeStage, ExpressionCluster, GeneClass, Laboratory, RNAi,
	Molecule, Strain, Operon, Transgene, Construct, DiseaseModelAnnotation,
	Interaction (curated: interaction_mapping, predicted: interaction_mapping_predicted),
	Rearrangement, Antibody, Person, HomologyGroup, Feature

Order in project.xml: the Paper source (Publication) loads right after the species source and before go-annotation
and every source with a publications line. Publication has two keys, wormbaseId (converter key) and pubMedId
(integration only); a Paper object that loaded late could match two existing rows. wb-acedb-paper-links reads the
same Paper file with paper_entities_mapping.properties and adds the Gene links from the Paper side. Transgene
loads before Construct and DiseaseModelAnnotation; the predicted interactions load last and can be left out.

The last five sources (WS298 extras) read the output of split_deploy/{rearrangement,antibody,person,homology_group,feature}.sh and
load after their link targets: rearrangement after strain and gene (Strain.rearrangements and Gene.rearrangementsInside/Outside are
the reverse sides), antibody after gene, expr_pattern and laboratory, person after laboratory and paper, homology_group after protein
(HomologyGroup.proteins is filtered by the prep to C. elegans proteins that the Protein source loads), feature after gene.
Feature is a Feature extends SequenceFeature: sequenceOntologyTerm.identifier creates an SOTerm reference, which needs
SOTerm.key = identifier in the keys file (the so.obo terms carry the SO id). Person is cut down to public research data by
prep_person.py (no e-mail, phone, street or old address, no contact notes); Rearrangement, Antibody and Feature use the plain
text prep and the gene-reference filter.

Reverse references are declared on both sides in the additions file. A reference to an item of another source
(Gene, Allele, Phenotype ...) creates a stub that carries only the key; the owning source fills it in at integration.
The prep scripts remove references to genes that the Gene source does not load, so no Gene stub is left without
an organism.

===Phenotype annotation items (Allele and RNAi sources)===

Besides the fields in the mapping file, the converter stores one item per phenotype block:

- source.class Allele: one AllelePhenotypeAnnotation for every
  /Variation/Description/Phenotype/Phenotype (observed = true) and
  /Variation/Description/Phenotype_not_observed/Phenotype (observed = false) block.
  Fields: variationEffect, dominance, penetrance, penetranceMin, penetranceMax,
  temperatureSensitive, maternalEffect, paternalEffect, easeOfScoring, remark, assayGenotype, assayTemperature,
  assayTreatment, papers (WBPaper ids as text until the Paper source is loaded).
- source.class RNAi: one RNAiPhenotype for every /RNAi/Phenotype/Phenotype (observed = true) and
  /RNAi/Phenotype_not_observed/Phenotype (observed = false) block.
  Fields: remark, penetrance, penetranceMin, penetranceMax, quantity, quantityMax,
  quantityDescription, temperatureSensitive, molecules, equivalenceAnnotations (RNAiPhenotypeEQ,
  one per EQ_annotations entity and PATO term).

penetrance holds the level tags (Complete, High, Incomplete, Low), not Range. Both classes use
observed = true for Phenotype and false for Phenotype_not_observed. paternalEffect is "Paternal"
when the block has that tag; the dominance field no longer carries it.

Multi-valued tags are joined with ", ". Remarks and assay texts have white space collapsed, repeats
removed, and are joined with " | " (remark and quantityDescription, as in every remark field) or "; " (assay fields). Penetrance and quantity
bounds come from the first Range of the block. The flat Allele.phenotype, Allele.phenotypeNotObserved,
RNAi.phenotypesObserved and RNAi.phenotypesNotObserved collections still come from the mapping file.
These items need no mapping lines and no extra source property. GOTerm.key is in the keys file.

===Optional source property transcript.ids.file (Allele source)===

By default every Variation/Affects/Transcript block becomes an AlleleTranscriptEffect and the
Transcript it names is created as a stub if the Transcript source does not have it (WS298: 165 ids,
1,532 allele-transcript pairs, for example CBG00237 and B0250.13). To store effects only for loaded
transcripts, give the Allele source a file with one Transcript id per line, as written in the
Transcript source (no "Transcript:" prefix):

	<property name="transcript.ids.file" value="&datadir;/wormbase-acedb/variation/transcript_ids.txt"/>

Build the file from the Transcript input:

	zcat Transcript.xml.gz | grep '^<Transcript>' | sed 's/^<Transcript>//; s/[[:space:]]*$//' | sort -u > transcript_ids.txt

The converter reads the file once, fails on an empty file, and prints how many effects and distinct
transcripts it skipped when the source ends. Without the property nothing changes.
