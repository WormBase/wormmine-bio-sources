package org.intermine.bio.dataconversion;

/*
 * Copyright (C) 2002-2026 FlyMine, AllianceMine, WormMine
 *
 * This code may be freely distributed and modified under the
 * terms of the GNU Lesser General Public Licence.  This should
 * be distributed with the code.  See the LICENSE file for more
 * information or http://www.gnu.org/copyleft/lesser.html.
 *
 */

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import org.apache.commons.collections.keyvalue.MultiKey;
import org.apache.commons.lang.StringUtils;
import org.apache.log4j.Logger;
import org.intermine.dataconversion.ItemWriter;
import org.intermine.metadata.Model;
import org.intermine.objectstore.ObjectStoreException;
import org.intermine.util.FormattedTextParser;
import org.intermine.xml.full.Item;

/**
 * Alliance disease annotations of genes (disease-alliance.tsv) as DiseaseAnnotation items: subject =
 * Gene, ontologyTerm = DiseaseOntology term, qualifier = the association type (for example
 * implicated_via_orthology), one DiseaseEvidence per evidence code and reference.
 *
 * project.xml properties:
 * <ul>
 * <li>alliance.organisms: taxon ids of the species to read (empty: all)</li>
 * <li>alliance.disease.sources: space separated values of the Source column to keep (empty: all).
 * WormMine keeps Alliance: the rows WormBase itself submitted (Source WB) are WormBase's own curation,
 * which the wormbase-acedb disease source already loads.</li>
 * </ul>
 * Only rows of DBobjectType gene are read.
 */
public class AllianceDiseaseConverter extends BioFileConverter {

    private static final Logger LOG = Logger.getLogger(AllianceDiseaseConverter.class);

    private static final String DATASET_TITLE = "Alliance disease annotations";
    private static final String DATA_SOURCE_NAME = "Alliance of Genome Resources";
    private static final String CONFIG_FILE = "alliance-disease_config.properties";
    private static final String TAXON_PREFIX = "NCBITaxon:";
    private static final String PMID_PREFIX = "PMID:";
    private static final int MIN_ROWS_FOR_FILTER_CHECK = 10000;

    private final Set<String> taxa = new HashSet<String>();
    private final Set<String> sources = new HashSet<String>();
    private final Set<String> stripPrefixes = new HashSet<String>();
    private final Map<String, String> taxonRemap = new HashMap<String, String>();

    private final Map<String, Item> genes = new LinkedHashMap<String, Item>();
    private final Map<String, Item> terms = new HashMap<String, Item>();
    private final Map<String, Item> codes = new HashMap<String, Item>();
    private final Map<String, Item> publications = new HashMap<String, Item>();
    private final Map<MultiKey, Item> annotations = new LinkedHashMap<MultiKey, Item>();
    private final Set<MultiKey> evidenceSeen = new HashSet<MultiKey>();
    private final List<Item> evidenceItems = new ArrayList<Item>();
    private String dataSetRef = null;

    private int rows = 0;
    private int outOfScope = 0;
    private int outOfSource = 0;
    private int noEvidence = 0;
    private int duplicateEvidence = 0;

    /**
     * @param writer an ItemWriter used to handle Items created
     * @param model the Model used by the object store we will write to with the ItemWriter
     */
    public AllianceDiseaseConverter(ItemWriter writer, Model model) {
        super(writer, model, DATA_SOURCE_NAME, DATASET_TITLE);
        loadConfig();
    }

    /** @param organisms space separated taxon ids to read; empty for all */
    public void setAllianceOrganisms(String organisms) {
        if (StringUtils.isNotBlank(organisms)) {
            taxa.addAll(Arrays.asList(organisms.trim().split("[\\s,]+")));
        }
        LOG.info("Alliance disease: alliance.organisms = " + taxa);
    }

    /** @param values space separated Source column values to keep; empty for all */
    public void setAllianceDiseaseSources(String values) {
        if (StringUtils.isNotBlank(values)) {
            sources.addAll(Arrays.asList(values.trim().split("[\\s,]+")));
        }
        LOG.info("Alliance disease: alliance.disease.sources = " + sources);
    }

    private void loadConfig() {
        Properties props = new Properties();
        InputStream in = getClass().getClassLoader().getResourceAsStream(CONFIG_FILE);
        if (in == null) {
            throw new RuntimeException("Cannot find " + CONFIG_FILE + " on the classpath");
        }
        try {
            props.load(in);
            in.close();
        } catch (IOException e) {
            throw new RuntimeException("Cannot read " + CONFIG_FILE, e);
        }
        for (String key : props.stringPropertyNames()) {
            String value = props.getProperty(key).trim();
            if ("strip.prefixes".equals(key)) {
                stripPrefixes.addAll(Arrays.asList(value.split("[\\s,]+")));
            } else if (key.startsWith("taxon.remap.")) {
                taxonRemap.put(key.substring("taxon.remap.".length()), value);
            }
        }
    }

    /**
     * Columns: Taxon SpeciesName DBobjectType DBObjectID DBObjectSymbol AssociationType DOID DOtermName
     * WithOrtholog InferredFromID InferredFromSymbol ExperimentalCondition Modifier EvidenceCode
     * EvidenceCodeName Reference Date Source.
     * {@inheritDoc}
     */
    public void process(Reader reader) throws Exception {
        LOG.info("Processing Alliance disease annotations...");
        Iterator<?> lineIter = FormattedTextParser.parseTabDelimitedReader(reader);
        Map<String, Integer> col = null;
        while (lineIter.hasNext()) {
            String[] line = (String[]) lineIter.next();
            if (line.length == 0 || line[0].startsWith("#")) {
                continue;
            }
            if (col == null) {
                if (!"Taxon".equals(line[0].trim())) {
                    throw new RuntimeException("Expected the Taxon header line, got: " + line[0]);
                }
                col = new HashMap<String, Integer>();
                for (int i = 0; i < line.length; i++) {
                    col.put(line[i].trim(), i);
                }
                continue;
            }
            rows++;
            processRow(line, col);
        }
        storeAll();
        checkFilters();
        LOG.info("Alliance disease: rows " + rows + ", out of scope " + outOfScope + " (Source filter "
                + outOfSource + "), no evidence code "
                + noEvidence + ", duplicate evidence " + duplicateEvidence + ", annotations "
                + annotations.size() + ", evidence " + evidenceItems.size() + ", genes " + genes.size()
                + ", terms " + terms.size());
    }

    /**
     * A Source filter that removes no row of a full file means the project.xml property was not applied
     * (it must be named alliance.disease.sources) or the file holds only the wanted source.
     */
    private void checkFilters() {
        if (!sources.isEmpty() && rows >= MIN_ROWS_FOR_FILTER_CHECK && outOfSource == 0) {
            throw new IllegalStateException("Alliance disease: alliance.disease.sources " + sources
                    + " is configured but removed no row of " + rows + "; the filter is not working");
        }
    }

    private void processRow(String[] line, Map<String, Integer> col) throws ObjectStoreException {
        String taxon = taxon(get(line, col, "Taxon"));
        if (!"gene".equalsIgnoreCase(get(line, col, "DBobjectType"))
                || (!taxa.isEmpty() && !taxa.contains(taxon))) {
            outOfScope++;
            return;
        }
        if (!sources.isEmpty() && !sources.contains(get(line, col, "Source"))) {
            outOfScope++;
            outOfSource++;
            return;
        }
        String geneId = geneIdentifier(get(line, col, "DBObjectID"));
        String doId = get(line, col, "DOID");
        String qualifier = get(line, col, "AssociationType");
        String evidenceCode = get(line, col, "EvidenceCode");
        if (geneId == null || doId.isEmpty()) {
            outOfScope++;
            return;
        }
        if (evidenceCode.isEmpty()) {
            noEvidence++;
            return;
        }

        MultiKey annotationKey = new MultiKey(geneId, doId, qualifier);
        Item annotation = annotations.get(annotationKey);
        if (annotation == null) {
            annotation = createItem("DiseaseAnnotation");
            annotation.setReference("subject", getGene(geneId, taxon));
            annotation.setReference("ontologyTerm", getTerm(doId));
            if (!qualifier.isEmpty()) {
                annotation.setAttribute("qualifier", qualifier);
            }
            annotation.addToCollection("dataSets", getDataSet());
            annotations.put(annotationKey, annotation);
        }

        String reference = get(line, col, "Reference");
        MultiKey evidenceKey = new MultiKey(geneId, doId, qualifier, evidenceCode, reference);
        if (!evidenceSeen.add(evidenceKey)) {
            duplicateEvidence++;
            return;
        }
        Item evidence = createItem("DiseaseEvidence");
        evidence.setReference("code", getCode(evidenceCode, get(line, col, "EvidenceCodeName")));
        if (reference.startsWith(PMID_PREFIX)) {
            evidence.addToCollection("publications", getPublication(reference.substring(PMID_PREFIX.length())));
        } else if (!reference.isEmpty()) {
            evidence.setAttribute("reference", reference);
        }
        String inferredFrom = get(line, col, "InferredFromID");
        if (!inferredFrom.isEmpty()) {
            evidence.setAttribute("inferredFrom", inferredFrom);
        }
        setDate(evidence, get(line, col, "Date"));
        evidenceItems.add(evidence);
        annotation.addToCollection("evidence", evidence.getIdentifier());
    }

    private void storeAll() throws ObjectStoreException {
        for (Item item : genes.values()) {
            store(item);
        }
        for (Item item : terms.values()) {
            store(item);
        }
        for (Item item : codes.values()) {
            store(item);
        }
        for (Item item : publications.values()) {
            store(item);
        }
        for (Item item : evidenceItems) {
            store(item);
        }
        for (Item item : annotations.values()) {
            store(item);
        }
    }

    /** The file writes YYYYMMDD. */
    private void setDate(Item evidence, String yyyymmdd) {
        if (yyyymmdd.isEmpty()) {
            return;
        }
        try {
            SimpleDateFormat in = new SimpleDateFormat("yyyyMMdd");
            in.setLenient(false);
            evidence.setAttribute("dateAssigned", new SimpleDateFormat("yyyy-MM-dd").format(in.parse(yyyymmdd)));
        } catch (ParseException e) {
            LOG.warn("Cannot parse date " + yyyymmdd);
        }
    }

    private String getDataSet() {
        if (dataSetRef == null) {
            dataSetRef = getDataSet(DATASET_TITLE, getDataSource(DATA_SOURCE_NAME));
        }
        return dataSetRef;
    }

    private String getGene(String id, String taxon) throws ObjectStoreException {
        Item gene = genes.get(id);
        if (gene == null) {
            gene = createItem("Gene");
            gene.setAttribute("primaryIdentifier", id);
            gene.setReference("organism", getOrganism(taxon));
            genes.put(id, gene);
        }
        return gene.getIdentifier();
    }

    private String getTerm(String doId) {
        Item term = terms.get(doId);
        if (term == null) {
            term = createItem("DiseaseOntology");
            term.setAttribute("identifier", doId);
            terms.put(doId, term);
        }
        return term.getIdentifier();
    }

    private String getCode(String code, String name) {
        Item item = codes.get(code);
        if (item == null) {
            item = createItem("DiseaseEvidenceCode");
            item.setAttribute("code", code);
            if (!name.isEmpty()) {
                item.setAttribute("name", name);
            }
            codes.put(code, item);
        }
        return item.getIdentifier();
    }

    private String getPublication(String pubMedId) {
        Item pub = publications.get(pubMedId);
        if (pub == null) {
            pub = createItem("Publication");
            pub.setAttribute("pubMedId", pubMedId);
            publications.put(pubMedId, pub);
        }
        return pub.getIdentifier();
    }

    private String taxon(String curie) {
        String taxon = curie.startsWith(TAXON_PREFIX) ? curie.substring(TAXON_PREFIX.length()) : curie;
        String mapped = taxonRemap.get(taxon);
        return mapped == null ? taxon : mapped;
    }

    private String geneIdentifier(String curie) {
        String id = curie.trim();
        int colon = id.indexOf(':');
        if (colon > 0 && stripPrefixes.contains(id.substring(0, colon))) {
            id = id.substring(colon + 1);
        }
        return id.isEmpty() ? null : id;
    }

    private static String get(String[] line, Map<String, Integer> col, String name) {
        Integer i = col.get(name);
        return i == null || i >= line.length ? "" : line[i].trim();
    }
}
