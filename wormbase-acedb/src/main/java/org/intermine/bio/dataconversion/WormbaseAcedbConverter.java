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
import java.io.Reader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpression;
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
import org.w3c.dom.Element;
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
 * Prefixed keys apply to every class and are handled after the plain fields of an object are set:
 *
 * synonym.TYPE = /XPATH/...
 * one Synonym(value, type=TYPE, subject) per distinct node text; values equal to the item's
 * symbol, primaryIdentifier or name, and values already emitted for the object, are skipped
 *
 * xref.SOURCE = /XPATH/...
 * xrefprefix.SOURCE = text put in front of every identifier (optional, default none)
 * one CrossReference(identifier, source=DataSource SOURCE, subject) per distinct node text
 *
 * join.FIELD = /XPATH/...
 * joinsep.FIELD = separator (optional, default " | ")
 * all distinct node texts joined into the attribute FIELD, in document order
 *
 * Properties keys end at the first unescaped space, so write a source name with a space as
 * xref.NCBI\ Gene. Several XPaths for one TYPE or SOURCE are combined with the XPath union
 * operator. Properties iteration order is unspecified, so prefixed mappings are applied in
 * sorted key order: when two synonym types share a value, the alphabetically first type wins.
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

	private static final String SYNONYM_KEY = "synonym";
	private static final String XREF_KEY = "xref";
	private static final String JOIN_KEY = "join";
	private static final String JOIN_SEPARATOR_KEY = "joinsep";
	private static final String XREF_IDENTIFIER_PREFIX_KEY = "xrefprefix";
	private static final String DEFAULT_JOIN_SEPARATOR = " | ";
	/** Attributes whose value is a synonym of the object itself, never stored as a Synonym. */
	private static final String[] NAME_FIELDS = {"symbol", "primaryIdentifier", "name"};

    /**
     * Constructor
     * @param writer the ItemWriter used to handle the resultant items
     * @param model the Model
     */
    public WormbaseAcedbConverter(ItemWriter writer, Model _model) {
        super(writer, _model, DATA_SOURCE_NAME, DATASET_TITLE);

        wmd = new WMDebug();
        wmd.off(); // switched on by the debug source property (setDebug)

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
        List<PrefixedMapping> prefixedMappings = new ArrayList<PrefixedMapping>();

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

			if (rawPropKey.startsWith(JOIN_SEPARATOR_KEY + ".")
					|| rawPropKey.startsWith(XREF_IDENTIFIER_PREFIX_KEY + ".")) {
				continue; // read by the join.<field> or xref.<source> mapping
			}
			PrefixedMapping prefixed = parsePrefixedMapping(rawPropKey, xpath.compile(xpathQuery));
			if (prefixed != null) {
				prefixedMappings.add(prefixed);
				continue;
			}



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

        Collections.sort(prefixedMappings);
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
	        applyPrefixedMappings(doc, item, prefixedMappings);
	        wmd.debug("Storing "+currentClass+" with ID:"+ID);
//	        store(item);

	        if ("Allele".equals(currentClass)) {
	            addAlleleDerivedData(doc, item);
	        } else if ("Gene".equals(currentClass)) {
	            collectHomologues(doc, ID);
	        }

        	setRefItem(currentClass, ID, item);

	        // TODO remove in final build
//	        if(count == 100){
//		        wmd.debug("STOP AFTER 100 RECORDS FOR TESTING");
//		        break;
//	        }
    	}

    	if ("Gene".equals(currentClass)) {
    		storeHomologues();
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
    		wmd.off();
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

 
    // ---- Generic synonym.*, xref.* and join.* mappings ----

    private enum MappingKind { SYNONYM, XREF, JOIN }

    /** A synonym.*, xref.* or join.* mapping line with its compiled XPath. */
    private static final class PrefixedMapping implements Comparable<PrefixedMapping> {
        final String rawKey;
        final MappingKind kind;
        /** Synonym type, DataSource name or attribute name. */
        final String argument;
        final XPathExpression expression;
        /** join.*: separator between values; xref.*: text put in front of each identifier. */
        final String option;

        PrefixedMapping(String rawKey, MappingKind kind, String argument,
                XPathExpression expression, String option) {
            this.rawKey = rawKey;
            this.kind = kind;
            this.argument = argument;
            this.expression = expression;
            this.option = option;
        }

        public int compareTo(PrefixedMapping other) {
            return rawKey.compareTo(other.rawKey);
        }
    }

    /**
     * Returns the parsed mapping if the key starts with synonym., xref. or join., else null.
     * Validates the target against the model so a bad mapping line fails at startup.
     */
    private PrefixedMapping parsePrefixedMapping(String rawKey, XPathExpression expression)
            throws Exception {
        int dot = rawKey.indexOf('.');
        if (dot < 0) {
            return null;
        }
        String prefix = rawKey.substring(0, dot);
        String argument = rawKey.substring(dot + 1);
        MappingKind kind;
        if (SYNONYM_KEY.equals(prefix)) {
            kind = MappingKind.SYNONYM;
            requireBioEntity(rawKey);
        } else if (XREF_KEY.equals(prefix)) {
            kind = MappingKind.XREF;
            requireBioEntity(rawKey);
        } else if (JOIN_KEY.equals(prefix)) {
            kind = MappingKind.JOIN;
            FieldDescriptor fd = classCD.getFieldDescriptorByName(argument);
            if (fd == null || !fd.isAttribute()) {
                throw new Exception(rawKey + ": " + classCD.getName() + "." + argument
                        + " is not an attribute in the model");
            }
        } else {
            return null;
        }
        if (argument.trim().isEmpty()) {
            throw new Exception(rawKey + ": missing name after '" + prefix + ".'");
        }
        String option = null;
        if (kind == MappingKind.JOIN) {
            option = dataMapping.getProperty(JOIN_SEPARATOR_KEY + "." + argument,
                    DEFAULT_JOIN_SEPARATOR);
        } else if (kind == MappingKind.XREF) {
            option = dataMapping.getProperty(XREF_IDENTIFIER_PREFIX_KEY + "." + argument, "");
        }
        return new PrefixedMapping(rawKey, kind, argument, expression, option);
    }

    /** Synonym.subject and CrossReference.subject point to a BioEntity. */
    private void requireBioEntity(String rawKey) throws Exception {
        for (ClassDescriptor cd : classCD.getAllSuperDescriptors()) {
            if ("BioEntity".equals(cd.getSimpleName())) {
                return;
            }
        }
        throw new Exception(rawKey + ": " + classCD.getName()
                + " is not a BioEntity, so it cannot be the subject of a Synonym or CrossReference");
    }

    /**
     * Applies the synonym.*, xref.* and join.* mappings to a populated item. Synonyms and
     * cross references are stored at once; join values are set as attributes.
     */
    private void applyPrefixedMappings(Document doc, Item item, List<PrefixedMapping> mappings)
            throws Exception {
        if (mappings.isEmpty()) {
            return;
        }
        Set<String> ownNames = new HashSet<String>();
        for (String field : NAME_FIELDS) {
            if (classCD.getFieldDescriptorByName(field) != null && item.getAttribute(field) != null) {
                ownNames.add(item.getAttribute(field).getValue());
            }
        }
        Set<String> seenSynonyms = new HashSet<String>();
        Set<String> seenXrefs = new HashSet<String>();
        for (PrefixedMapping mapping : mappings) {
            List<String> texts = nodeTexts(mapping.expression, doc);
            switch (mapping.kind) {
            case SYNONYM:
                for (String value : texts) {
                    if (!ownNames.contains(value) && seenSynonyms.add(value)) {
                        storeSynonym(item, mapping.argument, value);
                    }
                }
                break;
            case XREF:
                for (String text : texts) {
                    String identifier = mapping.option + text;
                    if (seenXrefs.add(mapping.argument + '\t' + identifier)) {
                        storeCrossReference(item, mapping.argument, identifier);
                    }
                }
                break;
            default:
                if (!texts.isEmpty()) {
                    item.setAttribute(mapping.argument,
                            StringUtils.join(new LinkedHashSet<String>(texts), mapping.option));
                }
            }
        }
    }

    /** Trimmed, non-empty texts of the nodes the expression selects, in document order. */
    private List<String> nodeTexts(XPathExpression expression, Document doc) throws Exception {
        NodeList nodes = (NodeList) expression.evaluate(doc, XPathConstants.NODESET);
        List<String> texts = new ArrayList<String>(nodes.getLength());
        for (int i = 0; i < nodes.getLength(); i++) {
            String text = ownText(nodes.item(i));
            text = StringUtils.strip(text);
            if (!text.isEmpty()) {
                texts.add(text);
            }
        }
        return texts;
    }

    /**
     * The node's own text: its direct text and CDATA children, without the text of child elements
     * (evidence blocks hang below the value in the AceDB XML). Select the leaf element that holds
     * the value; a container element that has no text of its own gives an empty string.
     */
    private static String ownText(Node node) {
        if (node.getNodeType() != Node.ELEMENT_NODE) {
            return node.getTextContent();
        }
        StringBuilder own = new StringBuilder();
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) {
            short type = child.getNodeType();
            if (type == Node.TEXT_NODE || type == Node.CDATA_SECTION_NODE) {
                own.append(child.getNodeValue());
            }
        }
        return own.toString();
    }

    private void storeSynonym(Item subject, String type, String value) throws Exception {
        Item synonym = createItem("Synonym");
        synonym.setAttribute("value", value);
        synonym.setAttribute("type", type);
        synonym.setReference("subject", subject);
        store(synonym);
    }

    private void storeCrossReference(Item subject, String sourceName, String identifier)
            throws Exception {
        Item xref = createItem("CrossReference");
        xref.setAttribute("identifier", identifier);
        xref.setReference("source", getDataSource(sourceName));
        xref.setReference("subject", subject);
        store(xref);
    }

    // ---- Allele: fields derived from HGVSg, and one AlleleTranscriptEffect per affected transcript ----

    private static final String ELEGANS = "Caenorhabditis elegans";
    /** CHROMOSOME_II:g.1436946C>T, CHROMOSOME_III:g.5612625_5616891delinsAAAAAA ... */
    private static final Pattern HGVSG = Pattern.compile(
            "^CHROMOSOME_([IVX]+|MtDNA):g\\.(\\d+)(?:_(\\d+))?(.*)$");
    private static final Pattern SNV = Pattern.compile("^([ACGTN])>([ACGTN])$");
    private final XPath alleleXPath = XPathFactory.newInstance().newXPath();
    private final XPathExpression geneSpeciesExpr = compileXPath("/Gene/Identity/Species/Species/text()[1]");
    private final XPathExpression orthologEntriesExpr = compileXPath("/Gene/Gene_info/Ortholog/Gene");
    private final XPathExpression paralogEntriesExpr = compileXPath("/Gene/Gene_info/Paralog/Gene");

    private XPathExpression compileXPath(String expression) {
        try {
            return alleleXPath.compile(expression);
        } catch (javax.xml.xpath.XPathExpressionException e) {
            throw new IllegalStateException("Invalid XPath " + expression, e);
        }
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

    // ---- Gene: Homologue items from Gene_info/Ortholog and Gene_info/Paralog ----

    /** Tier 3 genes are named chr<N>_pilon.g<N>; they are not loaded as genes. */
    private static final Pattern TIER3_GENE = Pattern.compile("^chr\\w+_pilon\\..*");

    /** Display names of the WormBase orthology analyses; an unknown analysis is named after its tag. */
    private static final Map<String, String> ANALYSIS_NAMES = new HashMap<String, String>();
    static {
        ANALYSIS_NAMES.put("WormBase-Compara", "WormBase Compara");
        ANALYSIS_NAMES.put("EnsEMBL-Compara", "Ensembl Compara");
        ANALYSIS_NAMES.put("Hieranoid", "Hieranoid");
        ANALYSIS_NAMES.put("Hillier-set", "Hillier set");
        ANALYSIS_NAMES.put("Inparanoid", "InParanoid");
        ANALYSIS_NAMES.put("Inparanoid_7", "InParanoid 7");
        ANALYSIS_NAMES.put("Inparanoid_8", "InParanoid 8");
        ANALYSIS_NAMES.put("modENCODE_Pseudogenes", "modENCODE pseudogenes");
        ANALYSIS_NAMES.put("OMA", "OMA");
        ANALYSIS_NAMES.put("OrthoFinder", "OrthoFinder");
        ANALYSIS_NAMES.put("OrthoInspector", "OrthoInspector");
        ANALYSIS_NAMES.put("OrthoMCL", "OrthoMCL");
        ANALYSIS_NAMES.put("Panther", "PANTHER");
        ANALYSIS_NAMES.put("PhylomeDB", "PhylomeDB");
        ANALYSIS_NAMES.put("SonicParanoid", "SonicParanoid");
        ANALYSIS_NAMES.put("TreeFam", "TreeFam");
    }

    /** One Gene_info/Ortholog or Paralog entry of a C. elegans gene, held until the Gene source is read. */
    private static final class HomologueLink {
        final String geneId;
        final String homologueId;
        final String type;
        final String[] analyses;

        HomologueLink(String geneId, String homologueId, String type, String[] analyses) {
            this.geneId = geneId;
            this.homologueId = homologueId;
            this.type = type;
            this.analyses = analyses;
        }
    }

    private final List<HomologueLink> homologueLinks = new ArrayList<HomologueLink>();
    /** Gene objects read from this source: the only genes a Homologue may point at. */
    private final Set<String> loadedGeneIds = new HashSet<String>();
    private final Map<String, Item> evidenceByAnalysis = new HashMap<String, Item>();
    private int homologuesStored = 0;
    private int homologuesDroppedUnloaded = 0;

    /**
     * Notes the Ortholog and Paralog entries of a C. elegans gene. WormBase lists them in both
     * directions, so the other-species genes already carry the reverse entries; only the C. elegans
     * side is turned into Homologue items. Self links and tier 3 genes are skipped.
     */
    private void collectHomologues(Document doc, String geneId) throws Exception {
        loadedGeneIds.add(geneId);
        String species = geneSpeciesExpr.evaluate(doc).trim();
        if (!ELEGANS.equals(species) || TIER3_GENE.matcher(geneId).matches()) {
            return;
        }
        collectHomologues(doc, geneId, orthologEntriesExpr, "orthologue");
        collectHomologues(doc, geneId, paralogEntriesExpr, "paralogue");
    }

    private void collectHomologues(Document doc, String geneId, XPathExpression entriesExpr,
            String type) throws Exception {
        NodeList entries = (NodeList) entriesExpr.evaluate(doc, XPathConstants.NODESET);
        for (int i = 0; i < entries.getLength(); i++) {
            Node entry = entries.item(i);
            Node first = entry.getFirstChild();
            String targetId = first == null ? "" : first.getTextContent().trim();
            if (targetId.isEmpty() || targetId.equals(geneId) || TIER3_GENE.matcher(targetId).matches()) {
                continue;
            }
            Set<String> analyses = new LinkedHashSet<String>();
            for (Node species = entry.getFirstChild(); species != null; species = species.getNextSibling()) {
                if (!isElement(species, "Species")) {
                    continue;
                }
                for (Node from = species.getFirstChild(); from != null; from = from.getNextSibling()) {
                    if (!isElement(from, "From_analysis")) {
                        continue;
                    }
                    for (Node a = from.getFirstChild(); a != null; a = a.getNextSibling()) {
                        String analysis = isElement(a, "Analysis") ? a.getTextContent().trim() : "";
                        if (!analysis.isEmpty()) {
                            analyses.add(analysis);
                        }
                    }
                }
            }
            homologueLinks.add(new HomologueLink(geneId, targetId, type,
                    analyses.toArray(new String[analyses.size()])));
        }
    }

    private static boolean isElement(Node node, String name) {
        return node.getNodeType() == Node.ELEMENT_NODE && name.equals(((Element) node).getTagName());
    }

    /**
     * Stores one Homologue per collected link whose target is a Gene of this source. A target outside
     * the source would become a Gene without organism. Evidence is one OrthologueEvidence per analysis,
     * shared by all Homologues of that analysis (as the Panther source does).
     */
    private void storeHomologues() throws Exception {
        // Assumes one Gene source run: targets loaded by another run are dropped below.
        for (HomologueLink link : homologueLinks) {
            if (!loadedGeneIds.contains(link.homologueId)) {
                homologuesDroppedUnloaded++;
                continue;
            }
            Item homologue = createItem("Homologue");
            homologue.setAttribute("type", link.type);
            homologue.setReference("gene", getRefItem("Gene", link.geneId).getIdentifier());
            homologue.setReference("homologue", getRefItem("Gene", link.homologueId).getIdentifier());
            homologue.addToCollection("dataSets", getHomologueDataSet());
            for (String analysis : link.analyses) {
                homologue.addToCollection("evidence", getEvidence(analysis).getIdentifier());
            }
            store(homologue);
            homologuesStored++;
        }
        homologueLinks.clear();
        for (Item evidence : evidenceByAnalysis.values()) {
            store(evidence);
        }
        wmd.log("Homologues stored: " + homologuesStored + ", dropped (target not in Gene source): "
                + homologuesDroppedUnloaded);
    }

    private String homologueDataSet = null;

    private String getHomologueDataSet() {
        if (homologueDataSet == null) {
            homologueDataSet = getDataSet("WormBase orthologue and paralogue predictions",
                    getDataSource(DATA_SOURCE_NAME));
        }
        return homologueDataSet;
    }

    private Item getEvidence(String analysis) throws Exception {
        Item evidence = evidenceByAnalysis.get(analysis);
        if (evidence == null) {
            Item code = getRefItem("OrthologueEvidenceCode", analysis);
            String name = ANALYSIS_NAMES.get(analysis);
            code.setAttribute("name", name == null ? analysis : name);
            evidence = createItem("OrthologueEvidence");
            evidence.setReference("evidenceCode", code.getIdentifier());
            evidenceByAnalysis.put(analysis, evidence);
        }
        return evidence;
    }
}
