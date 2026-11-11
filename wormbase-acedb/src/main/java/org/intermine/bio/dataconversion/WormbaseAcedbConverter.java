package org.intermine.bio.dataconversion;

/*
 * Copyright (C) 2002-2011 FlyMine
 *
 * This code may be freely distributed and modified under the
 * terms of the GNU Lesser General Public Licence.  This should
 * be distributed with the code.  See the LICENSE file for more
 * information or http://www.gnu.org/copyleft/lesser.html.
 *
 */

import java.io.FileNotFoundException;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map.Entry;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpression;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;

import org.apache.commons.lang.StringUtils;
import org.intermine.dataconversion.ItemWriter;
import org.intermine.metadata.ClassDescriptor;
import org.intermine.metadata.CollectionDescriptor;
import org.intermine.metadata.FieldDescriptor;
import org.intermine.metadata.Model;
import org.intermine.metadata.ReferenceDescriptor;
// import org.intermine.util.TypeUtil;
import org.intermine.metadata.TypeUtil; //Paulo Nuin 2016
import org.intermine.xml.full.Item;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXParseException;

import wormbase.model.parser.DataMapper;
import wormbase.model.parser.FileParser;
import wormbase.model.parser.PackageUtils;
import wormbase.model.parser.WMDebug;

/**
 * Mapping file format:
 * primaryIdentifier = /Variation/text()[1]
 *
 * if.naturalVariant = /XPATH/...
 * returns true if xpath returns any nodes at all
 *
 * type casting allowed
 * (Phenotype)parents		= /XPATH/...
 *
 * @author
 */
public class WormbaseAcedbConverter extends BioFileConverter
{

	private String currentClass = null;
	private String rejectFilePath = null;
	private String keyFilePath = null;

	// Overridden by setDataSet()
	private static final String DATASET_TITLE = "WormBaseAcedbConverter"; //"Add DataSet.title here";
    private static final String DATA_SOURCE_NAME = "AceDB XML"; //"Add DataSource.name here";

    private WMDebug wmd;
    private DataMapper dataMapping = null;
    private Model model;
    private ClassDescriptor classCD; // CD of current data type being processed

    // Items that have already been referenced and stored
    // Key: "className:id", Value: Item ID (ex: "WBGene12345")
	private HashMap<String, Item> storedRefItems;

	private HashMap<String, String> keyMapping; // the primary key for each class

    /**
     * Constructor
     * @param writer the ItemWriter used to handle the resultant items
     * @param model the Model
     */
    public WormbaseAcedbConverter(ItemWriter writer, Model _model) {
        super(writer, _model, DATA_SOURCE_NAME, DATASET_TITLE);

        wmd = new WMDebug();
        //wmd.off(); // turn on for debug output // TODO toggle switch

        wmd.debug("Constructor called");

        storedRefItems = new HashMap<String, Item>();
        model = _model;
    }

    /**
     *
     * @param reader The java.io.BufferedReader that intermine passes in
     * {@inheritDoc}
     */
    public void process(Reader reader) throws Exception {
    	wmd.debug("started WormbaseAcedbConverter.process()");

    	// Checking for properties
    	if( dataMapping == null )
    		throw new Exception("mapping.file property not defined for this"+
    				" source in the project.xml");

    	if( keyMapping == null )
    		throw new Exception("key.file property not defined for this"+
    				" source in the project.xml");

    	if( currentClass == null )
    		throw new Exception("source.class property not defined for this"+
    				" source in the project.xml");

    	if( rejectFilePath == null )
    	{
			wmd.debug("rejects.file property not set, rejected XML"+
					" elements will be discarded");
    	}else{
    		wmd.log("XML rejects file set to:"+rejectFilePath);
    	}

		FileWriter rejectsFW = null;
		if(rejectFilePath != null)
			rejectsFW = new FileWriter(rejectFilePath); // creates file if exists
		FileParser fp = new FileParser(reader);



		//// Process properties file first ////
		wmd.debug("Parsing mapping file...");

		HashMap<MappingFileKey, XPathExpression> prop2XpathExpr = new HashMap<MappingFileKey, XPathExpression>();
	    // Get XPathFactory
        XPathFactory xpf = XPathFactory.newInstance();
        XPath xpath = xpf.newXPath();

        // Get enumerator of InterMine datapaths to map (ex: primaryIdentifier)
        Enumeration<Object> dataPathEnum = dataMapping.keys();

    	wmd.debug("=== Mapping file entries ===");
        String rawPropKey;
        MappingFileKey PIDKey = null;
        while( dataPathEnum.hasMoreElements() ){ // foreach property mapping
        	rawPropKey = (String) dataPathEnum.nextElement(); // ex: "symbol"
        	if(rawPropKey.length() == 0){
        		continue;
        	}

        	MappingFileKey propKey = new MappingFileKey(rawPropKey);

        	wmd.debug("=== "+propKey.getRawKey()+" ===");
        	wmd.debug("cast type: "+propKey.getCastType());
        	wmd.debug("datapath: "+propKey.getDataPath());
        	wmd.debug(rawPropKey);
        	wmd.debug("passed");
        	String xpathQuery = dataMapping.getProperty(rawPropKey); // ex: "/Transcript/text()[1]"
			wmd.debug(xpathQuery);



        	// The XPath object compiles the XPath expression
        	wmd.debug("new1 "+getClassPIDField(classCD.getSimpleName()));
	        XPathExpression expr = xpath.compile( xpathQuery );
	        wmd.debug("new2 "+getClassPIDField(classCD.getSimpleName()));
	        String str = String.valueOf(rawPropKey.equals(getClassPIDField(classCD.getSimpleName())));
	        wmd.debug(str);

	        if(rawPropKey.equals(getClassPIDField(classCD.getSimpleName()))){
	        	PIDKey = propKey;
	        	wmd.debug(propKey.getDataPath());
	        }
	        prop2XpathExpr.put(propKey, expr);
        }
    	wmd.debug("=== ==================== ===");

        Pattern strB4Dot = Pattern.compile("(.*?)\\.(.*)");

    	// foreach XML string
    	String xmlChunk;
    	int count=0; //
    	while( (xmlChunk = fp.getDataString()) != null ){

    		count++;
    		wmd.debug("###========== NEW OBJECT ==========###");

//    		if(count < 1070){
//    			System.out.println(String.valueOf(count)+":"+xmlChunk.length());
//    			continue;
//    		}

    		Document doc;
    		try{
				// Load XML into org.w3c.dom.Document
				doc = PackageUtils.loadXMLFrom(xmlChunk);
    		}catch(SAXParseException e){
    			try{
    				wmd.debug("CALLING XML SANITATION FUNCTION");
    				String repairedData = PackageUtils.sanitizeXMLTags(xmlChunk);
    				doc = PackageUtils.loadXMLFrom(repairedData);
    			}catch( SAXParseException e1 ){
	    			try{

	    				if(rejectFilePath != null){
		    				wmd.log("### SANITATION FAILED: ADDING RECORD TO REJECTS FILE ###");

		    				// Add to rejects file
			    			rejectsFW.write(xmlChunk);
			    			rejectsFW.write("\n\n");
	    				}
	    			}catch( Exception e2 ){
	    				System.out.println("Something wrong with the FileWriter");
	    				throw e2;
	    			}
	    			continue;
    			}
    		}


	        Item item = createItem(currentClass);
	        wmd.debug("New IMID: "+item.getIdentifier());

	        Iterator prop2XpathExprIter = prop2XpathExpr.keySet().iterator();
	        String ID = null;
	        String castType = null;
	        boolean assertIfExists;
	        MappingFileKey propKey;
	        boolean firstPass = true;
	        while( prop2XpathExprIter.hasNext() ){ // foreach property mapping
	        	if(!firstPass){ // Set PID first no matter what
	        		propKey = (MappingFileKey) prop2XpathExprIter.next(); // ex: "symbol", "organism.name"
	        	}else{
	        		propKey = PIDKey;
	        	}


	        	assertIfExists = false;
	        	castType = null;

	        	wmd.debug("Retrieving:["+propKey.getRawKey()+"]");

	        	// Get casted type if exists ex: (Gene)/XPath/statement/here


	        	// The XPath object compiles the XPath expression
	        	XPathExpression expr = prop2XpathExpr.get(propKey);

		        Matcher fNMatcher = strB4Dot.matcher(propKey.getDataPath());
			    String fieldName;
		        String suffix = ""; // after .
		        if( fNMatcher.find() ){
			        String prefix = fNMatcher.group(1);
			        if(prefix.equalsIgnoreCase("if")){
			        	fieldName = fNMatcher.group(2);
			        	assertIfExists = true;
			        }else{
			        	fieldName = prefix;
			        	suffix = fNMatcher.group(2);
			        	wmd.debug("suffix:"+suffix);
			        }
		        }else{
		        	fieldName = propKey.getDataPath();
		        }
	        	wmd.debug("fieldname="+fieldName);


		        // '.' indicates join, aka reference or collection

//		       	wmd.debug("This is an attribute");


		        FieldDescriptor fd = classCD.getFieldDescriptorByName(fieldName);
		        if( fd == null ){
		        	throw new Exception(classCD.getName()+"."+fieldName+" not found in model");
		        }

		        if(fd.isAttribute()){

		        	if(assertIfExists){
			        	NodeList resultNode = (NodeList) expr.evaluate(doc, XPathConstants.NODESET);

			        	wmd.debug(String.valueOf(resultNode.getLength()));

		        		if(resultNode.getLength() == 0){
		        			wmd.debug(fieldName+"=false");
		        			item.setAttribute(fieldName, "false");
		        		}else{
		        			wmd.debug(fieldName+"=true");
		        			item.setAttribute(fieldName, "true");
		        		}

		        	}else{

			        	String xPathValue = StringUtils.strip( expr.evaluate(doc) );
			        	wmd.debug("xpathvalue:"+xPathValue);
				        if(fieldName.equals(getClassPIDField(classCD.getSimpleName()))){
				        	if(firstPass){
				        		ID = xPathValue;
						        // if this record's pID exists in the hash, kill the incumbent and take it's name
						        if(itemHasBeenProcessed(currentClass, ID)){
						        	String existingRecordsIMID = getRefItem(currentClass, ID).getIdentifier();
						        	wmd.debug("found cached stand-in record, replacing "+
						        			item.getIdentifier()+" with "+existingRecordsIMID);
						        	item.setIdentifier(existingRecordsIMID);
						        }
					        	setRefItem(currentClass, ID, item);
				        	}else{
				        		continue;
				        	}

				        }

			        	// DataPath describes attribute
				        if (!StringUtils.isEmpty(xPathValue)) {
							wmd.debug("Setting attribute ["+fieldName+"] to ["+xPathValue+"]");
							item.setAttribute(fieldName, xPathValue);
						}else{
							wmd.debug("ignoring attribute ["+fieldName+"], no value");
						}

		        	}

		        }else{

		        	ReferenceDescriptor rd = (ReferenceDescriptor) fd;

		        	String refClassName;
        			if(propKey.getCastType() != null){
        				refClassName = propKey.getCastType();
        			}else{
			        	refClassName = TypeUtil.unqualifiedName(rd.getReferencedClassName());
        			}


		        	if( rd.relationType() == FieldDescriptor.ONE_ONE_RELATION ||
		        		rd.relationType() == FieldDescriptor.N_ONE_RELATION   )
		        	{
	//			        		wmd.debug("This is a reference");

		        		String xPathValue = StringUtils.strip( expr.evaluate(doc) );
			        	Item referencedItem;
		        		if(!xPathValue.isEmpty()){
	        				referencedItem = getRefItem(refClassName, xPathValue);
			        	}else{
			        		wmd.debug("ID not defined, moving on...");
			        		wmd.debug("=======================");
			        		continue;
			        	}

			        	wmd.debug("Setting current "+currentClass+"."+fd.getName()+" to: ("+refClassName+")["+xPathValue+"]" );
			        	item.setReference(rd.getName(), referencedItem.getIdentifier());

			        	if( 		rd.relationType() == FieldDescriptor.ONE_ONE_RELATION ){
					        		wmd.debug("1:1");
			        		setRevRefIfExists(item, referencedItem, rd);
			        	}else if(	rd.relationType() == FieldDescriptor.N_ONE_RELATION){
					        		wmd.debug("N:1");
			        		addToRevColIfExists(item, referencedItem, rd);
			        	}

		        	}else if( rd.isCollection() ){
				        		wmd.debug("This is a collection");
		        		CollectionDescriptor cd = (CollectionDescriptor) rd;

		        		//if(cd.relationType() == FieldDescriptor.ONE_N_RELATION ){wmd.debug("1:N");}else if(cd.relationType() == FieldDescriptor.M_N_RELATION){wmd.debug("M:N");}

			        	// Get set of IDs referenced
				        NodeList resultNodes = (NodeList) expr.evaluate(doc,  XPathConstants.NODESET);
				        String collectionIDs[] = new String[resultNodes.getLength()];
				        for(int i = 0; i < resultNodes.getLength(); i++) {

				        	// If the first child is a text node, uses that instead of resolving
				        	//   whole node (and descendants) to text
				        	Node resultNode = resultNodes.item(i);
				        	Node possibleTextNode = resultNode.getFirstChild();
				        	if(possibleTextNode == null){
				        		possibleTextNode = resultNode;
				        	}
				        	String nodeText = "";
				        	if(possibleTextNode.getNodeType() == Node.TEXT_NODE){
				        		nodeText = possibleTextNode.getTextContent();
				        	}else{
				        		nodeText = resultNode.getTextContent();
				        	}
				        	//wmd.debug("ASDF::"+String.valueOf(resultNode.getNodeType())+"--"+Node.ELEMENT_NODE); // DELETE

				        	collectionIDs[i] = StringUtils.strip(nodeText);

				        	Item referencedItem;
			        		if(!collectionIDs[i].isEmpty()){
				        		referencedItem = getRefItem(refClassName, collectionIDs[i]);
				        	}else{
				        		wmd.debug("ID not defined, moving on...");
				        		continue;
				        	}


			        		item.addToCollection(cd.getName(), referencedItem);

				            wmd.debug(cd.getName()+":["+collectionIDs[i]+"]");

			        		if( 		cd.relationType() == FieldDescriptor.ONE_N_RELATION ){
			        			setRevRefIfExists(item, referencedItem, cd);
			        		}else if(	cd.relationType() == FieldDescriptor.M_N_RELATION   ){
	//				        			wmd.debug("M:N");
			        			// UNTESTED
			        			addToRevColIfExists(item, referencedItem, rd);
			        		}
				        }
		        	}else{
		        		throw new Exception(propKey.getDataPath()+" contains a '.', "+
		        				"but is not a reference or collection");
		        	}
		        }
        		firstPass = false;
		        wmd.debug("=======================");
	        }

	        if( ID == null ){
	        	throw new Exception(getClassPIDField(classCD.getSimpleName())+
	        			" set as class ID but not defined. Record ending at line:"+fp.getCurrentLine());
	        }
	        wmd.debug("Storing "+currentClass+" with ID:"+ID);
//	        store(item);

	        if ("Allele".equals(currentClass)) {
	            addAlleleDerivedData(doc, item);
	            addAllelePhenotypeAnnotations(doc, item);
	        } else if ("RNAi".equals(currentClass)) {
	            addRnaiPhenotypeAnnotations(doc, item);
	        }

        	setRefItem(currentClass, ID, item);

	        // TODO remove in final build
//	        if(count == 100){
//		        wmd.debug("STOP AFTER 100 RECORDS FOR TESTING");
//		        break;
//	        }
    	}

    	wmd.debug("==== Flushing cached reference items ====");
    	// Store all items in storedRefItems
    	Iterator<Entry<String, Item>> keySetIter =
    			storedRefItems.entrySet().iterator();
    	while(keySetIter.hasNext()){
    		Entry<String, Item> keySet = keySetIter.next();
    		wmd.debug("Storing item:["+keySet.getKey()+"]");
    		store(keySet.getValue());
    	}

		if(rejectFilePath != null)
			rejectsFW.close();

        if (loadedTranscriptIds != null && "Allele".equals(currentClass)) {
            System.out.println("AlleleTranscriptEffect: skipped " + skippedEffects
                    + " effects on " + skippedTranscripts.size()
                    + " transcripts that are not in the loaded Transcript set");
        }
    }

    /**
     * Gets ID of referenced object if exists.  It it doesn't exist, creates it
     * and returns ID of newly created object.
     * @param fieldName The reference or collection this object is referred to in
     * @param pID Primary ID value of referenced object
     * @return InterMine item identifier for this object
     * @throws Exception
     */
	public Item getRefItem(String className, String pID) throws Exception {
//    	ReferenceDescriptor rd = classCD.getReferenceDescriptorByName(fieldName, true);
    	if( className == null ){
    		throw new Exception("getRefID className parameter is null");
    	}
    	if( pID == null ){
    		throw new Exception("getRefID pID parameter is null");
    	}

		Item referencedItem;
		if (storedRefItems.containsKey(className + ":" + pID)) {
			referencedItem = storedRefItems.get(className + ":"
					+ pID);
		} else {
			wmd.debug("new " + className + " object:" + pID);
			referencedItem = createItem(className);
			referencedItem.setAttribute(getClassPIDField(className), pID);
			storedRefItems.put(className+":"+pID, referencedItem);
		}
		return referencedItem;
	}

	/**
	 * Stores item in working buffer, overwriting any existing pairs.  Buffer
	 * is flushed once all items are dealt with.
	 * @param className
	 * @param pID
	 * @param item
	 * @throws Exception
	 */
	public void setRefItem(String className, String pID, Item item) throws Exception{
    	if( className == null ){
    		throw new Exception("getRefID className parameter is null");
    	}
    	if( pID == null ){
    		throw new Exception("getRefID pID parameter is null");
    	}
    	storedRefItems.put(className+":"+pID, item);
	}

	public boolean itemHasBeenProcessed(String className, String pID) throws Exception {
//    	ReferenceDescriptor rd = classCD.getReferenceDescriptorByName(fieldName, true);
    	if( className == null ){
    		throw new Exception("getRefID className parameter is null");
    	}
    	if( pID == null ){
    		throw new Exception("getRefID pID parameter is null");
    	}

		Item referencedItem;
		if (storedRefItems.containsKey(className + ":" + pID)) {
			return true;
		} else {
			return false;
		}
	}

	// TODO configure two part keys
	public String getClassPIDField(String className) throws Exception{
		if (keyMapping.containsKey(className)) {
			return keyMapping.get(className);
		}

		throw new Exception(
				"keyMapping hash has no \"class key value\" for "
				+ className + ". Add a " + className + ".key property in "
				+ keyFilePath);
	}

	/**
	 * This method is automatically called if "mapping.file" property set
	 * for source in project XML.
	 *
	 * Reads InterMine to AceXML data mapping configuration file
	 * @param mappingFile
	 * @throws Exception
	 */
    public void setMappingFile(String mappingFile) throws Exception{
        dataMapping = new DataMapper();
    	try {
			dataMapping.load(new FileReader(mappingFile));
		} catch (FileNotFoundException e) {
			wmd.debug("ERROR: "+mappingFile+" not found");
			throw e;
		}
    	System.out.println("Processed mapping file: "+mappingFile);
    }

    /**
	 * This method is automatically called if "key.file" property set
	 * for source in project XML.
	 *
	 * Reads key/value file loader will use.
	 * File must be in the format
	 *
	 * className.key = value
	 *
	 * For example:
	 * BioEntity.key = primaryIdentifier
	 * This line will set the primaryIdentifier field as primary key
	 * for all children of BioEntity.  Precedence granted to more
	 * specific keys.
	 *
     * @param keyFilePath
     * @throws Exception
     */
    public void setKeyFile(String keyFilePath) throws Exception{
    	System.out.println("keyFilePath");
    	this.keyFilePath = keyFilePath;
        keyMapping = new HashMap<String, String>();
    	Properties keyFileProps = new Properties();
    	try{
	    	keyFileProps.load(new FileReader(keyFilePath));
    	}catch(Exception e){
    		System.out.println("Problem loading keyfile:["+keyFilePath+"]");
    		e.printStackTrace();
    		throw e;
    	}
    	Enumeration keyEnum = keyFileProps.keys();
    	while( keyEnum.hasMoreElements() ){
    		String key = (String) keyEnum.nextElement();
    		int index = key.indexOf(".key");
			if(index > 0){
    			keyMapping.put( key.substring(0, index),
    							keyFileProps.getProperty(key));

    		}
    	}
    	System.out.println("Processed key file: ["+keyFilePath+"]");
    }

    /**
	 * This method is automatically called if "key.file" property set
	 * for source in project XML.
	 *
	*/
    public void setDataType(String dataType){

    }

    /**
     * Sets the reverse reference of referenced classes of 1:1 and N:1
     * relationships.
     * @param currentItem The item whose fields are being processed.
     * @param referencedItem The item the currentItem's reference points to
     * @param rd Descriptor for currentItem's current reference being processed
     * @param refPID The primary ID intended to be set for referencedItem
     */
    public void setRevRefIfExists(Item currentItem, Item referencedItem,
    		ReferenceDescriptor rd){
    	ReferenceDescriptor rrd = rd.getReverseReferenceDescriptor();
		if(rrd == null){
//			wmd.debug("Unidirectional, no reverse reference");
		}else{
//			wmd.debug(String.format(
//					"Setting (%s)%s.%s= current item",
//					rd.getName(), rd.getReferencedClassName(),
//					rrd.getName()));
			referencedItem.setReference(rrd.getName(), currentItem);
		}
    }

    public void addToRevColIfExists(Item currentItem, Item referencedItem,
    		ReferenceDescriptor rd){
    	CollectionDescriptor rcd = (CollectionDescriptor) rd.getReverseReferenceDescriptor();
		if(rcd == null){
//			wmd.debug("Unidirectional, no reverse reference");
		}else{
//			wmd.debug(String.format(
//					"Adding current item to (%s)%s.%s",
//					rd.getName(), rd.getReferencedClassName(),
//					rcd.getName()));
			referencedItem.addToCollection(rcd.getName(), currentItem);
		}

    }

    public void setSourceClass(String sourceClass){
    	currentClass = sourceClass;

        classCD = model.getClassDescriptorByName(currentClass);
    }

    public void setRejectsFile(String rejectsFile){
    	rejectFilePath = rejectsFile;
    }

    public void setDebug(String debug){
    	if(debug.equalsIgnoreCase("true")){
    		wmd.on();
    		wmd.log("debug: on");
    	}else{
    		wmd.log("debug: off");
    	}
    }

    /**
     * Sets the dataset for this instance
     * @param datasource
     */
    // public void setDataSet(String dataSet){
    // 	System.out.println("DataSet set to:"+dataSet); // DELETE
    // 	String dataSourceRefID = getDataSource(DATA_SOURCE_NAME);
    //     String dataSetRefID = getDataSet(dataSet, dataSourceRefID);

    // 	BioStoreHook hook = (BioStoreHook) this.storeHook;
    // 	hook.setDataSet(dataSetRefID);
    // } Paulo Nuin 2016

 
    // ---- Allele: fields derived from HGVSg, and one AlleleTranscriptEffect per affected transcript ----

    private static final String ELEGANS = "Caenorhabditis elegans";
    /** CHROMOSOME_II:g.1436946C>T, CHROMOSOME_III:g.5612625_5616891delinsAAAAAA ... */
    private static final Pattern HGVSG = Pattern.compile(
            "^CHROMOSOME_([IVX]+|MtDNA):g\\.(\\d+)(?:_(\\d+))?(.*)$");
    private static final Pattern SNV = Pattern.compile("^([ACGTN])>([ACGTN])$");
    private final XPath alleleXPath = XPathFactory.newInstance().newXPath();

    /**
     * Ids (as in the Transcript source, without the "Transcript:" prefix) of the transcripts that
     * are loaded, or null when no transcript.ids.file is configured. When set, an
     * AlleleTranscriptEffect is stored only for these transcripts: an effect on any other id would
     * create a Transcript stub that has no gene, organism or sequence.
     */
    private Set<String> loadedTranscriptIds = null;
    private int skippedEffects = 0;
    private final Set<String> skippedTranscripts = new HashSet<String>();

    /**
     * Source property transcript.ids.file (optional): a text file with one Transcript id per line,
     * for example built from the Transcript input with
     * <pre>zcat Transcript.xml.gz | grep '^&lt;Transcript&gt;' | sed 's/^&lt;Transcript&gt;//; s/[[:space:]]*$//' | sort -u</pre>
     * Only used by the Allele source. Without it every Variation/Affects/Transcript block gets an
     * AlleleTranscriptEffect.
     * @param transcriptIdsFile path of the id list
     * @throws IOException if the file cannot be read
     */
    public void setTranscriptIdsFile(String transcriptIdsFile) throws IOException {
        Set<String> ids = new HashSet<String>();
        for (String line : Files.readAllLines(Paths.get(transcriptIdsFile), StandardCharsets.UTF_8)) {
            String id = line.trim();
            if (!id.isEmpty()) {
                ids.add(id);
            }
        }
        if (ids.isEmpty()) {
            throw new IllegalArgumentException(
                    "transcript.ids.file " + transcriptIdsFile + " has no ids; every effect would be dropped");
        }
        loadedTranscriptIds = ids;
        System.out.println("Loaded " + ids.size() + " transcript ids from " + transcriptIdsFile);
    }

    /**
     * Sets chromosome, start/end, change type and ref/alt from the WormBase HGVSg string, and
     * stores an AlleleTranscriptEffect for every Variation/Affects/Transcript block.
     * The HGVSg fields are set for C. elegans only: other species use other assemblies and
     * contig names, and the Substitution bases in the XML are on the clone strand for many
     * alleles, so HGVSg (genomic + strand) is the source for refAllele/altAllele.
     */
    private void addAlleleDerivedData(Document doc, Item allele) throws Exception {
        String species = alleleXPath.evaluate("/Variation/Origin/Species/Species/text()[1]", doc).trim();
        String hgvsg = alleleXPath.evaluate("/Variation/Name/HGVSg/Txt/text()[1]", doc).trim();
        if (ELEGANS.equals(species) && !hgvsg.isEmpty()) {
            setFromHgvsg(allele, hgvsg);
        }
        NodeList transcripts = (NodeList) alleleXPath.evaluate(
                "/Variation/Affects/Transcript/Transcript", doc, XPathConstants.NODESET);
        for (int i = 0; i < transcripts.getLength(); i++) {
            Node tx = transcripts.item(i);
            Node first = tx.getFirstChild();
            String txId = first == null ? "" : first.getTextContent().trim();
            if (txId.isEmpty()) {
                continue;
            }
            if (loadedTranscriptIds != null && !loadedTranscriptIds.contains(txId)) {
                skippedEffects++;
                skippedTranscripts.add(txId);
                continue;
            }
            Item effect = createItem("AlleleTranscriptEffect");
            effect.setReference("allele", allele.getIdentifier());
            effect.setReference("transcript",
                    getRefItem("Transcript", "Transcript:" + txId).getIdentifier());
            setText(effect, "vepConsequence", tx, "VEP_consequence/Txt");
            setText(effect, "vepImpact", tx, "VEP_impact/Txt");
            setText(effect, "hgvsc", tx, "HGVSc/Txt");
            // VEP URL-encodes '=' in synonymous changes (p.Pro69%3D)
            String hgvsp = alleleXPath.evaluate("HGVSp/Txt", tx).trim().replace("%3D", "=");
            if (!hgvsp.isEmpty()) {
                effect.setAttribute("hgvsp", hgvsp);
            }
            setText(effect, "aminoAcidChange", tx, "Amino_acid_change/Txt");
            setText(effect, "codonChange", tx, "Codon_change/Txt");
            setText(effect, "cdnaPosition", tx, "cDNA_position/Txt");
            setText(effect, "cdsPosition", tx, "CDS_position/Txt");
            setText(effect, "proteinPosition", tx, "Protein_position/Txt");
            setText(effect, "exonNumber", tx, "Exon_number/Txt");
            setText(effect, "intronNumber", tx, "Intron_number/Txt");
            setScore(effect, "siftScore", tx, "SIFT/Float/text()[1]");
            setText(effect, "siftPrediction", tx, "SIFT/Float/Txt");
            setScore(effect, "polyphenScore", tx, "PolyPhen/Float/text()[1]");
            setText(effect, "polyphenPrediction", tx, "PolyPhen/Float/Txt");
            store(effect);
        }
    }

    /** Parses a C. elegans HGVSg string; leaves the fields unset if it does not match. */
    void setFromHgvsg(Item allele, String hgvsg) {
        Matcher m = HGVSG.matcher(hgvsg);
        if (!m.matches()) {
            return;
        }
        allele.setAttribute("chromosome", m.group(1));
        allele.setAttribute("chromosomeStart", m.group(2));
        allele.setAttribute("chromosomeEnd", m.group(3) != null ? m.group(3) : m.group(2));
        String change = m.group(4).toUpperCase();
        Matcher snv = SNV.matcher(change);
        if (snv.matches()) {
            allele.setAttribute("genomicChangeType", "substitution");
            allele.setAttribute("refAllele", snv.group(1));
            allele.setAttribute("altAllele", snv.group(2));
        } else if (change.startsWith("DELINS")) {
            allele.setAttribute("genomicChangeType", "delins");
            setIfBases(allele, "altAllele", change.substring(6));
        } else if (change.startsWith("DEL")) {
            allele.setAttribute("genomicChangeType", "deletion");
            setIfBases(allele, "refAllele", change.substring(3));
        } else if (change.startsWith("INS")) {
            allele.setAttribute("genomicChangeType", "insertion");
            setIfBases(allele, "altAllele", change.substring(3));
        } else if (change.startsWith("DUP")) {
            allele.setAttribute("genomicChangeType", "duplication");
        } else if (change.startsWith("INV")) {
            allele.setAttribute("genomicChangeType", "inversion");
        }
    }

    private static void setIfBases(Item item, String field, String bases) {
        if (bases.matches("[ACGTN]+")) {
            item.setAttribute(field, bases);
        }
    }

    private void setText(Item item, String field, Node context, String path) throws Exception {
        String value = alleleXPath.evaluate(path, context).trim();
        if (!value.isEmpty()) {
            item.setAttribute(field, value);
        }
    }

    private void setScore(Item item, String field, Node context, String path) throws Exception {
        String value = alleleXPath.evaluate(path, context).trim();
        if (!value.isEmpty()) {
            try {
                item.setAttribute(field, String.valueOf(Double.parseDouble(value)));
            } catch (NumberFormatException e) {
                wmd.debug("not a score for " + field + ": " + value);
            }
        }
    }

    // ---- Phenotype annotations: one item per Phenotype / Phenotype_not_observed block ----
    //
    // The blocks are selected with XPath. The qualifiers of a block are read by walking its child
    // elements: about twenty XPath evaluations per block made this step four times slower than the
    // rest of the source on the 355,141 RNAi blocks.

    /** Entity tag in EQ_annotations, tag of the node that holds the id, referenced class, reference name. */
    private static final String[][] EQ_ENTITIES = {
        {"Anatomy_term", "Anatomy_term", "AnatomyTerm", "anatomyTerm"},
        {"Life_stage", "Life_stage", "LifeStage", "lifeStage"},
        {"GO_term", "GO_term", "GOTerm", "goTerm"},
        {"Molecule_affected", "Molecule", "Molecule", "molecule"},
    };
    private static final String[] DOMINANCE_TAGS =
        {"Dominant", "Recessive", "Semi_dominant", "Haplo_insufficient"};
    private static final String[] MATERNAL_TAGS = {"Strictly_maternal", "With_maternal_effect"};

    private final XPathExpression xAlleleObserved = compile("/Variation/Description/Phenotype/Phenotype");
    private final XPathExpression xAlleleNotObserved =
            compile("/Variation/Description/Phenotype_not_observed/Phenotype");
    private final XPathExpression xRnaiObserved = compile("/RNAi/Phenotype/Phenotype");
    private final XPathExpression xRnaiNotObserved = compile("/RNAi/Phenotype_not_observed/Phenotype");

    private XPathExpression compile(String expression) {
        try {
            return alleleXPath.compile(expression);
        } catch (XPathExpressionException e) {
            throw new IllegalStateException("bad XPath " + expression, e);
        }
    }

    private static List<Node> select(XPathExpression expression, Node context) throws XPathExpressionException {
        NodeList list = (NodeList) expression.evaluate(context, XPathConstants.NODESET);
        List<Node> result = new ArrayList<Node>(list.getLength());
        for (int i = 0; i < list.getLength(); i++) {
            result.add(list.item(i));
        }
        return result;
    }

    /** Child elements of the node with one of the given tag names (all child elements if none given). */
    private static List<Node> children(Node node, String... names) {
        List<Node> result = new ArrayList<Node>();
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            if (names.length == 0 || Arrays.asList(names).contains(child.getNodeName())) {
                result.add(child);
            }
        }
        return result;
    }

    /** Elements reached from the node by following the tag names, one level per name. */
    private static List<Node> path(Node node, String... names) {
        List<Node> level = Collections.singletonList(node);
        for (String name : names) {
            List<Node> next = new ArrayList<Node>();
            for (Node n : level) {
                next.addAll(children(n, name));
            }
            level = next;
        }
        return level;
    }

    /** The value of an AceDB tag: its first text node; its child elements are evidence and sub-tags. */
    private static String value(Node node) {
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child.getNodeType() == Node.TEXT_NODE || child.getNodeType() == Node.CDATA_SECTION_NODE) {
                return child.getTextContent().trim();
            }
        }
        return "";
    }

    /** Tag names of the child elements of the nodes (limited to the given names if any), without repeats. */
    private static String childNames(List<Node> nodes, String... names) {
        Set<String> found = new LinkedHashSet<String>();
        for (Node n : nodes) {
            for (Node child : children(n, names)) {
                found.add(child.getNodeName());
            }
        }
        return StringUtils.join(found, ", ");
    }

    /** Tag names of the child elements of the nodes except the excluded ones, without repeats. */
    private static String childNamesExcept(List<Node> nodes, String... excluded) {
        List<String> skip = Arrays.asList(excluded);
        Set<String> found = new LinkedHashSet<String>();
        for (Node n : nodes) {
            for (Node child : children(n)) {
                if (!skip.contains(child.getNodeName())) {
                    found.add(child.getNodeName());
                }
            }
        }
        return StringUtils.join(found, ", ");
    }

    /**
     * Own text of a free-text tag, with the evidence children (Paper_evidence, Curator_confirmed ...)
     * left out. The inline markup elements sub and sup keep their text. White space is collapsed.
     */
    private static String ownText(Node node) {
        StringBuilder text = new StringBuilder();
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) {
            short type = child.getNodeType();
            if (type == Node.TEXT_NODE || type == Node.CDATA_SECTION_NODE
                    || (type == Node.ELEMENT_NODE && ("sub".equals(child.getNodeName())
                            || "sup".equals(child.getNodeName())))) {
                text.append(child.getTextContent());
            }
        }
        return text.toString().replaceAll("\\s+", " ").trim();
    }

    /** Own texts of the nodes, without empty values or repeats, joined by the separator. */
    private static String ownTexts(List<Node> nodes, String separator) {
        Set<String> texts = new LinkedHashSet<String>();
        for (Node n : nodes) {
            String text = ownText(n);
            if (!text.isEmpty()) {
                texts.add(text);
            }
        }
        return StringUtils.join(texts, separator);
    }

    private static void setIfNotEmpty(Item item, String field, String value) {
        if (value != null && !value.isEmpty()) {
            item.setAttribute(field, value);
        }
    }

    /** Sets an Integer attribute from the value of the node; anything but digits is reported and left unset. */
    private void setInteger(Item item, String field, Node node) {
        String value = node == null ? "" : value(node);
        if (value.isEmpty()) {
            return;
        }
        if (value.matches("\\d+")) {
            item.setAttribute(field, value);
        } else {
            wmd.log("not an integer for " + field + ": " + value);
        }
    }

    private static Node first(List<Node> nodes) {
        return nodes.isEmpty() ? null : nodes.get(0);
    }

    /**
     * Qualifiers that Variation and RNAi phenotype blocks have in common: remark, penetrance (the
     * level tags Complete, High, Incomplete and Low; the bounds of the first Range go to
     * penetranceMin and penetranceMax) and temperature sensitivity.
     */
    private void setCommonQualifiers(Item annotation, Node block) {
        setIfNotEmpty(annotation, "remark", ownTexts(path(block, "Remark", "Text"), "\n"));
        List<Node> penetrance = path(block, "Penetrance");
        setIfNotEmpty(annotation, "penetrance", childNamesExcept(penetrance, "Range"));
        Node range = first(path(block, "Penetrance", "Range", "Int"));
        if (range != null) {
            setInteger(annotation, "penetranceMin", range);
            setInteger(annotation, "penetranceMax", first(children(range, "Int")));
        }
        setIfNotEmpty(annotation, "temperatureSensitive", childNames(path(block, "Temperature_sensitive")));
    }

    /**
     * Stores one AllelePhenotypeAnnotation for every Variation/Description/Phenotype/Phenotype and
     * Variation/Description/Phenotype_not_observed/Phenotype block, linked to the allele and the
     * Phenotype, with the qualifiers of that block. The flat Allele.phenotype and
     * Allele.phenotypeNotObserved collections come from the mapping file and are unchanged.
     * Evidence papers are kept as WBPaper ids in a string until the Paper source is loaded.
     */
    private void addAllelePhenotypeAnnotations(Document doc, Item allele) throws Exception {
        storeAlleleBlocks(allele, select(xAlleleObserved, doc), true);
        storeAlleleBlocks(allele, select(xAlleleNotObserved, doc), false);
    }

    private void storeAlleleBlocks(Item allele, List<Node> blocks, boolean observed) throws Exception {
        for (Node block : blocks) {
            String phenotypeId = value(block);
            if (phenotypeId.isEmpty()) {
                wmd.log("phenotype block without id on " + allele.getIdentifier() + ", skipped");
                continue;
            }
            Item annotation = createItem("AllelePhenotypeAnnotation");
            annotation.setReference("allele", allele.getIdentifier());
            annotation.setReference("phenotype", getRefItem("Phenotype", phenotypeId).getIdentifier());
            annotation.setAttribute("observed", String.valueOf(observed));
            setCommonQualifiers(annotation, block);
            setIfNotEmpty(annotation, "variationEffect", childNames(path(block, "Variation_effect")));
            setIfNotEmpty(annotation, "dominance", childNames(Collections.singletonList(block), DOMINANCE_TAGS));
            setIfNotEmpty(annotation, "maternalEffect", maternalEffect(block));
            setIfNotEmpty(annotation, "paternalEffect", path(block, "Paternal").isEmpty() ? "" : "Paternal");
            setIfNotEmpty(annotation, "easeOfScoring", childNames(path(block, "Ease_of_scoring")));
            setIfNotEmpty(annotation, "assayGenotype", ownTexts(path(block, "Phenotype_assay", "Genotype", "Text"), "; "));
            setIfNotEmpty(annotation, "assayTemperature",
                    ownTexts(path(block, "Phenotype_assay", "Temperature", "Text"), "; "));
            setIfNotEmpty(annotation, "assayTreatment", ownTexts(path(block, "Phenotype_assay", "Treatment", "Text"), "; "));
            setIfNotEmpty(annotation, "papers", paperIds(block));
            store(annotation);
        }
    }

    /** Strictly_maternal or With_maternal_effect when given, else Maternal when the tag has no sub-tag. */
    private static String maternalEffect(Node block) {
        List<Node> maternal = path(block, "Maternal");
        String kinds = childNames(maternal, MATERNAL_TAGS);
        return kinds.isEmpty() && !maternal.isEmpty() ? "Maternal" : kinds;
    }

    /** WBPaper ids cited directly on the block (not on its qualifiers), without repeats. */
    private static String paperIds(Node block) {
        Set<String> ids = new LinkedHashSet<String>();
        for (Node paper : path(block, "Paper_evidence", "Paper")) {
            String id = value(paper);
            if (!id.isEmpty()) {
                ids.add(id);
            }
        }
        return StringUtils.join(ids, ", ");
    }

    /**
     * Stores one RNAiPhenotype for every RNAi/Phenotype/Phenotype and RNAi/Phenotype_not_observed/Phenotype
     * block, with penetrance, quantity, the affecting molecules and the EQ annotations (one
     * RNAiPhenotypeEQ per entity and PATO quality). The flat phenotypesObserved and
     * phenotypesNotObserved collections come from the mapping file and are unchanged.
     */
    private void addRnaiPhenotypeAnnotations(Document doc, Item rnai) throws Exception {
        storeRnaiBlocks(rnai, select(xRnaiObserved, doc), true);
        storeRnaiBlocks(rnai, select(xRnaiNotObserved, doc), false);
    }

    private void storeRnaiBlocks(Item rnai, List<Node> blocks, boolean observed) throws Exception {
        for (Node block : blocks) {
            String phenotypeId = value(block);
            if (phenotypeId.isEmpty()) {
                wmd.log("phenotype block without id on " + rnai.getIdentifier() + ", skipped");
                continue;
            }
            Item annotation = createItem("RNAiPhenotype");
            annotation.setReference("rnai", rnai.getIdentifier());
            annotation.setReference("phenotype", getRefItem("Phenotype", phenotypeId).getIdentifier());
            annotation.setAttribute("observed", String.valueOf(observed));
            setCommonQualifiers(annotation, block);
            Node quantity = first(path(block, "Quantity", "Int"));
            if (quantity != null) {
                setInteger(annotation, "quantity", quantity);
                setInteger(annotation, "quantityMax", first(children(quantity, "Int")));
            }
            setIfNotEmpty(annotation, "quantityDescription", ownTexts(path(block, "Quantity_description", "Text"), "\n"));
            for (Node molecule : path(block, "Affected_by", "Molecule", "Molecule")) {
                String id = value(molecule);
                if (!id.isEmpty()) {
                    annotation.addToCollection("molecules", getRefItem("Molecule", id));
                }
            }
            for (Item eq : equivalenceAnnotations(block)) {
                annotation.addToCollection("equivalenceAnnotations", eq);
                store(eq);
            }
            store(annotation);
        }
    }

    /** One RNAiPhenotypeEQ per EQ_annotations entity and PATO term; the quality is left out if there is none. */
    private List<Item> equivalenceAnnotations(Node block) throws Exception {
        List<Item> items = new ArrayList<Item>();
        for (String[] entityType : EQ_ENTITIES) {
            for (Node entity : path(block, "EQ_annotations", entityType[0], entityType[1])) {
                String id = value(entity);
                if (id.isEmpty()) {
                    continue;
                }
                String entityItemId = getRefItem(entityType[2], id).getIdentifier();
                Set<String> qualities = new LinkedHashSet<String>();
                for (Node patoTerm : children(entity, "PATO_term")) {
                    String pato = value(patoTerm);
                    if (!pato.isEmpty()) {
                        qualities.add(pato);
                    }
                }
                if (qualities.isEmpty()) {
                    qualities.add("");
                }
                for (String pato : qualities) {
                    Item eq = createItem("RNAiPhenotypeEQ");
                    eq.setReference(entityType[3], entityItemId);
                    setIfNotEmpty(eq, "patoTerm", pato);
                    items.add(eq);
                }
            }
        }
        return items;
    }
}
