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
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import org.apache.commons.lang.StringUtils;
import org.apache.log4j.Logger;
import org.intermine.dataconversion.ItemWriter;
import org.intermine.metadata.Model;
import org.intermine.objectstore.ObjectStoreException;
import org.intermine.util.FormattedTextParser;
import org.intermine.xml.full.Item;

/**
 * Alliance molecular interactions (molecular-interactions.tsv) as flat Interaction items, the class
 * WormBase interactions use in WormMine: one item per Alliance interaction, with the two genes in
 * interactors and the bait / prey roles in baitGenes / targetGenes.
 *
 * project.xml properties:
 * <ul>
 * <li>alliance.organisms: a row is kept when at least one gene belongs to one of these taxa
 * (empty: every row)</li>
 * <li>alliance.skipSources: space separated interactionSourceName values to leave out. WormMine sets
 * "wormbase": those rows are the WormBase interactions the wormbase-acedb sources already load.</li>
 * </ul>
 */
public class AllianceMolecularInteractionsConverter extends BioFileConverter {

    private static final Logger LOG = Logger.getLogger(AllianceMolecularInteractionsConverter.class);

    private static final String DATASET_TITLE = "Alliance molecular interactions";
    private static final String DATA_SOURCE_NAME = "Alliance of Genome Resources";
    private static final String CONFIG_FILE = "alliance-molecular-interactions_config.properties";
    private static final String TAXON_PREFIX = "NCBITaxon:";
    private static final String PMID_PREFIX = "PMID:";
    private static final String BIOGRID_PREFIX = "biogrid:";
    private static final String ROLE_BAIT = "MI:0496";
    private static final String ROLE_PREY = "MI:0498";

    private final Set<String> focusTaxa = new HashSet<String>();
    private final Set<String> skipSources = new HashSet<String>();
    private final Set<String> stripPrefixes = new HashSet<String>();
    private final Map<String, String> taxonRemap = new HashMap<String, String>();

    private final Map<String, Item> genes = new LinkedHashMap<String, Item>();
    private final Map<String, Item> publications = new HashMap<String, Item>();
    private final Set<String> seenInteractions = new HashSet<String>();
    private String dataSetRef = null;

    private int rows = 0;
    private int outOfScope = 0;
    private int skippedSource = 0;
    private int duplicate = 0;
    private int stored = 0;

    /**
     * @param writer an ItemWriter used to handle Items created
     * @param model the Model used by the object store we will write to with the ItemWriter
     */
    public AllianceMolecularInteractionsConverter(ItemWriter writer, Model model) {
        super(writer, model, DATA_SOURCE_NAME, DATASET_TITLE);
        loadConfig();
    }

    /** @param organisms space separated taxon ids of the mine's own species */
    public void setAllianceOrganisms(String organisms) {
        if (StringUtils.isNotBlank(organisms)) {
            focusTaxa.addAll(Arrays.asList(organisms.trim().split("[\\s,]+")));
        }
    }

    /** @param sources space separated interactionSourceName values to skip */
    public void setAllianceSkipSources(String sources) {
        if (StringUtils.isNotBlank(sources)) {
            skipSources.addAll(Arrays.asList(sources.trim().split("[\\s,]+")));
        }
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

    /** {@inheritDoc} */
    public void process(Reader reader) throws Exception {
        LOG.info("Processing Alliance molecular interactions...");
        Iterator<?> lineIter = FormattedTextParser.parseTabDelimitedReader(reader);
        Map<String, Integer> col = null;
        while (lineIter.hasNext()) {
            String[] line = (String[]) lineIter.next();
            if (line.length == 0 || line[0].startsWith("#")) {
                continue;
            }
            if (col == null) {
                if (!"geneId".equals(line[0].trim())) {
                    throw new RuntimeException("Expected the geneId header line, got: " + line[0]);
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
        for (Item gene : genes.values()) {
            store(gene);
        }
        for (Item pub : publications.values()) {
            store(pub);
        }
        LOG.info("Alliance molecular interactions: rows " + rows + ", out of scope " + outOfScope
                + ", skipped source " + skippedSource + ", duplicates " + duplicate
                + ", interactions " + stored + ", genes " + genes.size());
    }

    private void processRow(String[] line, Map<String, Integer> col) throws ObjectStoreException {
        String taxonA = taxon(get(line, col, "geneTaxon"));
        String taxonB = taxon(get(line, col, "partnerTaxon"));
        if (taxonA.isEmpty() || taxonB.isEmpty()
                || (!focusTaxa.isEmpty() && !focusTaxa.contains(taxonA) && !focusTaxa.contains(taxonB))) {
            outOfScope++;
            return;
        }
        if (skipSources.contains(get(line, col, "interactionSourceName"))) {
            skippedSource++;
            return;
        }
        String interactionId = get(line, col, "interactionId");
        String geneA = geneIdentifier(get(line, col, "geneId"));
        String geneB = geneIdentifier(get(line, col, "partnerGeneId"));
        if (interactionId.isEmpty() || geneA == null || geneB == null) {
            outOfScope++;
            return;
        }
        if (!seenInteractions.add(interactionId)) {
            duplicate++;
            return;
        }

        Item interaction = createItem("Interaction");
        interaction.setAttribute("primaryIdentifier", interactionId);
        interaction.setAttribute("interactionType", "Physical");
        setIfPresent(interaction, "interactionSubtype", get(line, col, "interactionTypeName"));
        setIfPresent(interaction, "detectionMethod", get(line, col, "detectionMethodName"));
        setIfPresent(interaction, "aggregationDatabase", get(line, col, "aggregationDatabaseName"));
        if (interactionId.startsWith(BIOGRID_PREFIX)) {
            interaction.setAttribute("bioGridId", interactionId.substring(BIOGRID_PREFIX.length()));
        }
        String pmid = get(line, col, "pubmedId");
        if (pmid.startsWith(PMID_PREFIX)) {
            interaction.addToCollection("publications", getPublication(pmid.substring(PMID_PREFIX.length())));
        }
        interaction.addToCollection("dataSets", getDataSet());

        String refA = getGene(geneA, taxonA);
        String refB = getGene(geneB, taxonB);
        interaction.addToCollection("interactors", refA);
        if (!refA.equals(refB)) {
            interaction.addToCollection("interactors", refB);
        }
        addRole(interaction, refA, get(line, col, "interactorARole"));
        addRole(interaction, refB, get(line, col, "interactorBRole"));
        store(interaction);
        stored++;
    }

    private static void addRole(Item interaction, String geneRef, String role) {
        if (ROLE_BAIT.equals(role)) {
            interaction.addToCollection("baitGenes", geneRef);
        } else if (ROLE_PREY.equals(role)) {
            interaction.addToCollection("targetGenes", geneRef);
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

    private static void setIfPresent(Item item, String field, String value) {
        if (!value.isEmpty() && !"-".equals(value)) {
            item.setAttribute(field, value);
        }
    }
}
