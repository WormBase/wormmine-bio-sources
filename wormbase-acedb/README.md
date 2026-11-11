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
