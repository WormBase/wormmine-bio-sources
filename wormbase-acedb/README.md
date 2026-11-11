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
removed, and are joined with a line feed (remark) or "; " (assay fields). Penetrance and quantity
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
