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
 * Alliance automated gene descriptions (gene-descriptions.tsv) as partial Gene items that merge into
 * the genes of the mine by primaryIdentifier.
 *
 * project.xml properties:
 * <ul>
 * <li>alliance.organisms: taxon ids of the species to read (empty: all)</li>
 * <li>alliance.descriptionFields: space separated column names to load (default: all eight)</li>
 * </ul>
 * Identifier prefixes and the dataProvider to taxon table are in alliance-gene-descriptions_config.properties.
 */
public class AllianceGeneDescriptionsConverter extends BioFileConverter {

    private static final Logger LOG = Logger.getLogger(AllianceGeneDescriptionsConverter.class);

    private static final String DATASET_TITLE = "Alliance gene descriptions";
    private static final String DATA_SOURCE_NAME = "Alliance of Genome Resources";
    private static final String CONFIG_FILE = "alliance-gene-descriptions_config.properties";
    private static final String HEADER_FIRST_COLUMN = "geneId";
    private static final int MIN_ROWS_FOR_FILTER_CHECK = 10000;

    private static final String COL_GENE_ID = "geneId";
    private static final String COL_PROVIDER = "dataProvider";
    /** Column name in the file = Gene attribute name. */
    private static final String[] DESCRIPTION_COLUMNS = {"autoDescription", "goDescription",
        "goFunctionDescription", "goProcessDescription", "goComponentDescription", "doDescription",
        "expressionDescription", "orthologyDescription"};

    private final Set<String> taxa = new HashSet<String>();
    private final Set<String> fields = new HashSet<String>(Arrays.asList(DESCRIPTION_COLUMNS));
    private final Set<String> stripPrefixes = new HashSet<String>();
    private final Map<String, String> providerTaxon = new HashMap<String, String>();

    private boolean fieldsConfigured = false;
    private int rows = 0;
    private int outOfScope = 0;
    private int stored = 0;
    private int textsLeftOut = 0;

    /**
     * @param writer an ItemWriter used to handle Items created
     * @param model the Model used by the object store we will write to with the ItemWriter
     */
    public AllianceGeneDescriptionsConverter(ItemWriter writer, Model model) {
        super(writer, model, DATA_SOURCE_NAME, DATASET_TITLE);
        loadConfig();
    }

    /** @param organisms space separated taxon ids to read; empty for all */
    public void setAllianceOrganisms(String organisms) {
        if (StringUtils.isNotBlank(organisms)) {
            taxa.addAll(Arrays.asList(organisms.trim().split("[\\s,]+")));
        }
        LOG.info("Alliance gene descriptions: alliance.organisms = " + taxa);
    }

    /** @param columns space separated description columns to load */
    public void setAllianceDescriptionFields(String columns) {
        if (StringUtils.isNotBlank(columns)) {
            fields.clear();
            for (String column : columns.trim().split("[\\s,]+")) {
                if (!Arrays.asList(DESCRIPTION_COLUMNS).contains(column)) {
                    throw new IllegalArgumentException("Unknown description column " + column);
                }
                fields.add(column);
            }
        }
        fieldsConfigured = StringUtils.isNotBlank(columns);
        LOG.info("Alliance gene descriptions: alliance.description.fields = " + fields);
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
            } else if (key.startsWith("provider.")) {
                providerTaxon.put(key.substring("provider.".length()), value);
            }
        }
    }

    /** {@inheritDoc} */
    public void process(Reader reader) throws Exception {
        LOG.info("Processing Alliance gene descriptions...");
        Iterator<?> lineIter = FormattedTextParser.parseTabDelimitedReader(reader);
        Map<String, Integer> columnIndex = null;
        while (lineIter.hasNext()) {
            String[] line = (String[]) lineIter.next();
            if (line.length == 0 || line[0].startsWith("#")) {
                continue;
            }
            if (columnIndex == null) {
                if (!HEADER_FIRST_COLUMN.equals(line[0].trim())) {
                    throw new RuntimeException("Expected the geneId header line, got: " + line[0]);
                }
                columnIndex = new LinkedHashMap<String, Integer>();
                for (int i = 0; i < line.length; i++) {
                    columnIndex.put(line[i].trim(), i);
                }
                for (String column : fields) {
                    if (!columnIndex.containsKey(column)) {
                        throw new IllegalStateException("alliance.description.fields names " + column
                                + ", which is not a column of the input file");
                    }
                }
                continue;
            }
            rows++;
            processRow(line, columnIndex);
        }
        LOG.info("Alliance gene descriptions: rows " + rows + ", out of scope " + outOfScope
                + ", texts left out by alliance.description.fields " + textsLeftOut + ", genes stored " + stored);
        if (fieldsConfigured && fields.size() < DESCRIPTION_COLUMNS.length && rows >= MIN_ROWS_FOR_FILTER_CHECK
                && textsLeftOut == 0) {
            throw new IllegalStateException("alliance.description.fields " + fields + " is configured but left out "
                    + "no text of " + rows + " rows; the filter is not working");
        }
    }

    private void processRow(String[] line, Map<String, Integer> columnIndex) throws ObjectStoreException {
        String provider = value(line, columnIndex, COL_PROVIDER);
        String taxon = providerTaxon.get(provider);
        if (taxon == null) {
            throw new IllegalStateException("dataProvider " + provider
                    + " is not in provider.* of " + CONFIG_FILE);
        }
        if (!taxa.isEmpty() && !taxa.contains(taxon)) {
            outOfScope++;
            return;
        }
        String id = geneIdentifier(value(line, columnIndex, COL_GENE_ID));
        if (id == null) {
            return;
        }
        Item gene = createItem("Gene");
        boolean any = false;
        for (String column : DESCRIPTION_COLUMNS) {
            String text = value(line, columnIndex, column);
            if (text.isEmpty() || "-".equals(text)) {
                continue;
            }
            if (fields.contains(column)) {
                gene.setAttribute(column, text);
                any = true;
            } else {
                textsLeftOut++;
            }
        }
        if (!any) {
            return;
        }
        gene.setAttribute("primaryIdentifier", id);
        gene.setReference("organism", getOrganism(taxon));
        store(gene);
        stored++;
    }

    private static String value(String[] line, Map<String, Integer> columnIndex, String column) {
        Integer i = columnIndex.get(column);
        return i == null || i >= line.length ? "" : line[i].trim();
    }

    private String geneIdentifier(String curie) {
        String id = curie.trim();
        int colon = id.indexOf(':');
        if (colon > 0 && stripPrefixes.contains(id.substring(0, colon))) {
            id = id.substring(colon + 1);
        }
        return id.isEmpty() ? null : id;
    }
}
