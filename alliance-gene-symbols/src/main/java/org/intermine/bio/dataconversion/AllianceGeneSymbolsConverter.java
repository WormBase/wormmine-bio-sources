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
 * Gene symbols of other species' genes from the Alliance gene table (alliance-genes.tsv: primaryIdentifier,
 * symbol, species, dataProvider). Panther creates partner genes (HGNC:, MGI:, RGD:, FBgn..., ZDB-GENE-...)
 * with an identifier only; this source gives the same genes, by the same primaryIdentifier, a symbol.
 *
 * Every row of the input becomes a Gene, so the input must be limited to the genes the mine holds
 * (support/alliance/prepare_alliance_data.py keeps those of the orthology file and of the Panther file).
 * project.xml property alliance.partners: taxon ids to read (required).
 */
public class AllianceGeneSymbolsConverter extends BioFileConverter {

    private static final Logger LOG = Logger.getLogger(AllianceGeneSymbolsConverter.class);

    private static final String DATASET_TITLE = "Alliance gene symbols";
    private static final String DATA_SOURCE_NAME = "Alliance of Genome Resources";
    private static final String CONFIG_FILE = "alliance-gene-symbols_config.properties";
    private static final String TAXON_PREFIX = "NCBITaxon:";

    private final Set<String> taxa = new HashSet<String>();
    private final Set<String> stripPrefixes = new HashSet<String>();
    private final Set<String> synonymPrefixes = new HashSet<String>();
    private final Map<String, String> taxonRemap = new HashMap<String, String>();
    private final Set<String> seen = new HashSet<String>();

    private int rows = 0;
    private int outOfScope = 0;
    private int noSymbol = 0;
    private int stored = 0;
    private int prefixedSynonyms = 0;

    /**
     * @param writer an ItemWriter used to handle Items created
     * @param model the Model used by the object store we will write to with the ItemWriter
     */
    public AllianceGeneSymbolsConverter(ItemWriter writer, Model model) {
        super(writer, model, DATA_SOURCE_NAME, DATASET_TITLE);
        loadConfig();
    }

    /** @param partners space separated taxon ids of the species to read */
    public void setAlliancePartners(String partners) {
        if (StringUtils.isNotBlank(partners)) {
            taxa.addAll(Arrays.asList(partners.trim().split("[\\s,]+")));
        }
        LOG.info("Alliance gene symbols: alliance.partners = " + taxa);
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
            } else if ("synonym.prefixes".equals(key)) {
                synonymPrefixes.addAll(Arrays.asList(value.split("[\\s,]+")));
            } else if (key.startsWith("taxon.remap.")) {
                taxonRemap.put(key.substring("taxon.remap.".length()), value);
            }
        }
    }

    /** {@inheritDoc} */
    public void process(Reader reader) throws Exception {
        if (taxa.isEmpty()) {
            throw new IllegalStateException("alliance.partners is empty or was not applied: the property name in "
                    + "project.xml must be exactly alliance.partners");
        }
        Iterator<?> lineIter = FormattedTextParser.parseTabDelimitedReader(reader);
        Map<String, Integer> col = null;
        while (lineIter.hasNext()) {
            String[] line = (String[]) lineIter.next();
            if (line.length == 0 || line[0].startsWith("#")) {
                continue;
            }
            if (col == null) {
                if (!"primaryIdentifier".equals(line[0].trim())) {
                    throw new RuntimeException("Expected the primaryIdentifier header line, got: " + line[0]);
                }
                col = new HashMap<String, Integer>();
                for (int i = 0; i < line.length; i++) {
                    col.put(line[i].trim(), i);
                }
                for (String needed : new String[] {"symbol", "species"}) {
                    if (!col.containsKey(needed)) {
                        throw new RuntimeException("Column " + needed + " missing in the input header");
                    }
                }
                continue;
            }
            rows++;
            processRow(line, col);
        }
        LOG.info("Alliance gene symbols: rows " + rows + ", out of scope " + outOfScope + ", no symbol "
                + noSymbol + ", genes " + stored + ", prefixed identifier synonyms " + prefixedSynonyms);
    }

    private void processRow(String[] line, Map<String, Integer> col) throws ObjectStoreException {
        String species = get(line, col, "species");
        String taxon = species.startsWith(TAXON_PREFIX) ? species.substring(TAXON_PREFIX.length()) : species;
        String mapped = taxonRemap.get(taxon);
        taxon = mapped == null ? taxon : mapped;
        if (!taxa.contains(taxon)) {
            outOfScope++;
            return;
        }
        String symbol = get(line, col, "symbol");
        String id = geneIdentifier(line[0]);
        if (symbol.isEmpty() || id.isEmpty()) {
            noSymbol++;
            return;
        }
        if (!seen.add(id)) {
            return;
        }
        Item gene = createItem("Gene");
        gene.setAttribute("primaryIdentifier", id);
        gene.setAttribute("symbol", symbol);
        gene.setReference("organism", getOrganism(taxon));
        store(gene);
        stored++;
        storePrefixedSynonym(gene, line[0].trim());
    }

    /**
     * The identifier as the Alliance writes it (ZFIN:ZDB-GENE-050411-4) is stored as a Synonym of type identifier
     * when its prefix is in synonym.prefixes, so the form that was stripped from primaryIdentifier still finds the gene.
     */
    private void storePrefixedSynonym(Item gene, String curie) throws ObjectStoreException {
        int colon = curie.indexOf(':');
        if (colon <= 0 || !synonymPrefixes.contains(curie.substring(0, colon))) {
            return;
        }
        Item synonym = createItem("Synonym");
        synonym.setAttribute("value", curie);
        synonym.setAttribute("type", "identifier");
        synonym.setReference("subject", gene);
        store(synonym);
        prefixedSynonyms++;
    }

    private String geneIdentifier(String curie) {
        String id = curie.trim();
        int colon = id.indexOf(':');
        if (colon > 0 && stripPrefixes.contains(id.substring(0, colon))) {
            id = id.substring(colon + 1);
        }
        return id;
    }

    private static String get(String[] line, Map<String, Integer> col, String name) {
        Integer i = col.get(name);
        return i == null || i >= line.length ? "" : line[i].trim();
    }
}
