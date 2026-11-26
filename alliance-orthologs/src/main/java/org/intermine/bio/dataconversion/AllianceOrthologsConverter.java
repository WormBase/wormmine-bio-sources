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

import org.apache.commons.collections.keyvalue.MultiKey;
import org.apache.commons.lang.StringUtils;
import org.apache.log4j.Logger;
import org.intermine.dataconversion.ItemWriter;
import org.intermine.metadata.Model;
import org.intermine.objectstore.ObjectStoreException;
import org.intermine.util.FormattedTextParser;
import org.intermine.xml.full.Item;

/**
 * Alliance orthology (ORTHOLOGY-ALLIANCE_COMBINED.tsv, stringent filter) as Homologue items.
 *
 * Nothing in here is organism specific. Which rows are read is set in project.xml:
 * <ul>
 * <li>alliance.organisms: taxon ids of the species the mine is about (required). The file lists every pair in
 * both directions. The row with the mine's gene first becomes the Homologue mine gene to partner gene; the
 * row with the partner first becomes the reverse Homologue (partner gene to mine gene), as in the Panther
 * source, so a query from a human or mouse gene sees its worm orthologues. alliance.reverse = false
 * stores the forward direction only.</li>
 * <li>alliance.partners: taxon ids allowed for the other gene (empty: any species outside
 * alliance.organisms). WormMine lists the non-nematode species.</li>
 * </ul>
 * How Alliance identifiers become gene identifiers (prefix stripping, taxon remapping, evidence code
 * names) is in alliance-orthologs_config.properties.
 *
 * Every Homologue carries source = Alliance, the DIOPT-style method list and counts, the best-score
 * flags, and one OrthologueEvidence per method. The pair is deliberately not a key: the same pair
 * from the WormBase Gene source or Panther stays a separate Homologue of another data set.
 */
public class AllianceOrthologsConverter extends BioFileConverter {

    private static final Logger LOG = Logger.getLogger(AllianceOrthologsConverter.class);

    private static final String DEFAULT_DATASET_TITLE = "Alliance orthology";
    private static final String DEFAULT_DATA_SOURCE_NAME = "Alliance of Genome Resources";
    private static final String DEFAULT_SOURCE_VALUE = "Alliance";
    private static final String CONFIG_FILE = "alliance-orthologs_config.properties";
    private static final String TAXON_PREFIX = "NCBITaxon:";
    private static final int MIN_ROWS_FOR_FILTER_CHECK = 10000;

    private final Set<String> focusTaxa = new HashSet<String>();
    private final Set<String> partnerTaxa = new HashSet<String>();
    private boolean storeReverse = true;
    // Alliance by default; project.xml alliance.source / alliance.dataset / alliance.datasource load a file in the
    // same layout (DIOPT, support/diopt/prepare_diopt_data.py) as a separate source, DataSet and DataSource.
    private String sourceValue = DEFAULT_SOURCE_VALUE;
    private String dataSetTitle = DEFAULT_DATASET_TITLE;
    private String dataSourceName = DEFAULT_DATA_SOURCE_NAME;
    private final Set<String> stripPrefixes = new HashSet<String>();
    private final Map<String, String> taxonRemap = new HashMap<String, String>();
    private final Map<String, String> methodAbbreviations = new HashMap<String, String>();
    private final Map<String, String> methodNames = new HashMap<String, String>();

    private final Map<String, Item> genes = new LinkedHashMap<String, Item>();
    private final Map<String, Item> evidenceByMethod = new LinkedHashMap<String, Item>();
    private final Set<MultiKey> homologuePairs = new HashSet<MultiKey>();
    private String dataSetRef = null;

    private int rowsRead = 0;
    private int rowsOutOfScope = 0;
    private int rowsWrongOrganism = 0;
    private int rowsWrongPartner = 0;
    private int rowsReverseSkipped = 0;
    private int homologuesReverse = 0;
    private int rowsDuplicate = 0;
    private int homologuesStored = 0;

    /**
     * @param writer an ItemWriter used to handle Items created
     * @param model the Model used by the object store we will write to with the ItemWriter
     */
    public AllianceOrthologsConverter(ItemWriter writer, Model model) {
        // no data source or data set named here: the base class would store a second, empty DataSet and DataSource
        // under the default names, and link it to the DataSource of alliance.datasource
        super(writer, model);
        loadConfig();
    }

    /** @param organisms space separated taxon ids of the mine's own species */
    public void setAllianceOrganisms(String organisms) {
        addTaxa(focusTaxa, organisms);
        LOG.info("Alliance orthologs: alliance.organisms = " + focusTaxa);
    }

    /** @param partners space separated taxon ids allowed for the other gene; empty for all */
    public void setAlliancePartners(String partners) {
        addTaxa(partnerTaxa, partners);
        LOG.info("Alliance orthologs: alliance.partners = " + partnerTaxa);
    }

    /** @param reverse "false" to store only the direction mine gene to partner gene (default true) */
    public void setAllianceReverse(String reverse) {
        storeReverse = !"false".equalsIgnoreCase(reverse.trim());
        LOG.info("Alliance orthologs: alliance.reverse = " + storeReverse);
    }

    /** @param source value of Homologue.source (default Alliance) */
    public void setAllianceSource(String source) {
        sourceValue = source.trim();
        LOG.info("Alliance orthologs: alliance.source = " + sourceValue);
    }

    /** @param title DataSet name (default "Alliance orthology") */
    public void setAllianceDataset(String title) {
        dataSetTitle = title.trim();
        LOG.info("Alliance orthologs: alliance.dataset = " + dataSetTitle);
    }

    /** @param name DataSource name (default "Alliance of Genome Resources") */
    public void setAllianceDatasource(String name) {
        dataSourceName = name.trim();
        LOG.info("Alliance orthologs: alliance.datasource = " + dataSourceName);
    }

    private static void addTaxa(Set<String> target, String value) {
        if (StringUtils.isNotBlank(value)) {
            target.addAll(Arrays.asList(value.trim().split("[\\s,]+")));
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
                for (String p : value.split("[\\s,]+")) {
                    if (!p.isEmpty()) {
                        stripPrefixes.add(p);
                    }
                }
            } else if (key.startsWith("taxon.remap.")) {
                taxonRemap.put(key.substring("taxon.remap.".length()), value);
            } else if (key.startsWith("methodname.")) {
                methodNames.put(key.substring("methodname.".length()), value);
            } else if (key.startsWith("method.")) {
                methodAbbreviations.put(key.substring("method.".length()), value);
            }
        }
    }

    /**
     * Columns: Gene1ID Gene1Symbol Gene1SpeciesTaxonID Gene1SpeciesName Gene2ID Gene2Symbol
     * Gene2SpeciesTaxonID Gene2SpeciesName Algorithms AlgorithmsMatch OutOfAlgorithms IsBestScore
     * IsBestRevScore. The comment block and the header line are skipped, whatever their length.
     * {@inheritDoc}
     */
    public void process(Reader reader) throws Exception {
        if (focusTaxa.isEmpty()) {
            throw new IllegalStateException("alliance.organisms is empty or was not applied: the property name in "
                    + "project.xml must be exactly alliance.organisms");
        }
        LOG.info("Processing Alliance orthologs: organisms " + focusTaxa + ", partners "
                + (partnerTaxa.isEmpty() ? "any" : partnerTaxa.toString()));
        Iterator<?> lineIter = FormattedTextParser.parseTabDelimitedReader(reader);
        boolean seenHeader = false;
        while (lineIter.hasNext()) {
            String[] line = (String[]) lineIter.next();
            if (line.length == 0 || line[0].startsWith("#")) {
                continue;
            }
            if (!seenHeader) {
                if (!"Gene1ID".equals(line[0].trim())) {
                    throw new RuntimeException("Expected the Gene1ID header line, got: " + line[0]);
                }
                seenHeader = true;
                continue;
            }
            if (line.length < 13) {
                continue;
            }
            rowsRead++;
            processRow(line);
        }
        storeGenes();
        storeEvidence();
        LOG.info("Alliance orthologs: rows " + rowsRead + ", out of scope " + rowsOutOfScope
                + " (neither gene of alliance.organisms " + rowsWrongOrganism + ", partner not in alliance.partners "
                + rowsWrongPartner + ", reverse rows skipped by alliance.reverse " + rowsReverseSkipped
                + "), duplicate pairs " + rowsDuplicate + ", homologues " + homologuesStored + " (reverse "
                + homologuesReverse + "), genes " + genes.size());
        checkFilters();
    }

    /** A filter that removes nothing from a full file means the property was ignored or the file is wrong. */
    private void checkFilters() {
        if (rowsRead < MIN_ROWS_FOR_FILTER_CHECK) {
            return;
        }
        if (homologuesStored == 0) {
            throw new IllegalStateException("Alliance orthologs: " + rowsRead + " rows read, none stored; "
                    + "check alliance.organisms " + focusTaxa + " and alliance.partners " + partnerTaxa);
        }
        if (!partnerTaxa.isEmpty() && rowsWrongPartner == 0) {
            throw new IllegalStateException("Alliance orthologs: alliance.partners " + partnerTaxa
                    + " is configured but removed no row of " + rowsRead + "; the property was probably ignored");
        }
    }

    private void processRow(String[] line) throws ObjectStoreException {
        String taxon1 = taxon(line[2]);
        String taxon2 = taxon(line[6]);
        boolean reverse = !focusTaxa.contains(taxon1);
        String partnerTaxon = reverse ? taxon1 : taxon2;
        if (!focusTaxa.contains(reverse ? taxon2 : taxon1)) {
            rowsOutOfScope++;
            rowsWrongOrganism++;
            return;
        }
        if (focusTaxa.contains(partnerTaxon)
                || (!partnerTaxa.isEmpty() && !partnerTaxa.contains(partnerTaxon))) {
            rowsOutOfScope++;
            rowsWrongPartner++;
            return;
        }
        if (reverse && !storeReverse) {
            rowsOutOfScope++;
            rowsReverseSkipped++;
            return;
        }
        // the symbol is only set for partner genes: the mine's own genes keep the WormBase symbol
        String gene1 = reverse ? getGene(line[0], taxon1, line[1]) : getGene(line[0], taxon1, null);
        String gene2 = reverse ? getGene(line[4], taxon2, null) : getGene(line[4], taxon2, line[5]);
        if (gene1 == null || gene2 == null || gene1.equals(gene2)) {
            rowsOutOfScope++;
            return;
        }
        MultiKey pair = new MultiKey(gene1, gene2);
        if (!homologuePairs.add(pair)) {
            rowsDuplicate++;
            return;
        }

        Item homologue = createItem("Homologue");
        homologue.setReference("gene", gene1);
        homologue.setReference("homologue", gene2);
        homologue.setAttribute("type", "orthologue");
        homologue.setAttribute("source", sourceValue);
        String algorithms = line[8].trim();
        homologue.setAttribute("algorithms", algorithms);
        setIfNumber(homologue, "algorithmsMatch", line[9]);
        setIfNumber(homologue, "algorithmsAttempted", line[10]);
        setYesNo(homologue, "isBestScore", line[11]);
        setYesNo(homologue, "isBestReverseScore", line[12]);
        homologue.addToCollection("dataSets", getDataSet());
        for (String method : algorithms.split("\\|")) {
            if (!method.trim().isEmpty()) {
                homologue.addToCollection("evidence", getEvidence(method.trim()).getIdentifier());
            }
        }
        store(homologue);
        homologuesStored++;
        if (reverse) {
            homologuesReverse++;
        }
    }

    private String taxon(String curie) {
        String taxon = curie.trim();
        if (taxon.startsWith(TAXON_PREFIX)) {
            taxon = taxon.substring(TAXON_PREFIX.length());
        }
        String mapped = taxonRemap.get(taxon);
        return mapped == null ? taxon : mapped;
    }

    /** Alliance CURIE to the identifier the mine uses; null for an empty one. */
    String geneIdentifier(String curie) {
        String id = curie.trim();
        int colon = id.indexOf(':');
        if (colon > 0 && stripPrefixes.contains(id.substring(0, colon))) {
            id = id.substring(colon + 1);
        }
        return id.isEmpty() ? null : id;
    }

    /** Symbol is only set for partner genes (symbol not null): the mine's own genes keep the WormBase symbol. */
    private String getGene(String curie, String taxon, String symbol) throws ObjectStoreException {
        String id = geneIdentifier(curie);
        if (id == null) {
            return null;
        }
        Item gene = genes.get(id);
        if (gene == null) {
            gene = createItem("Gene");
            gene.setAttribute("primaryIdentifier", id);
            gene.setReference("organism", getOrganism(taxon));
            gene.addToCollection("dataSets", getDataSet());
            if (symbol != null && !symbol.trim().isEmpty()) {
                gene.setAttribute("symbol", symbol.trim());
            }
            genes.put(id, gene);
        }
        return gene.getIdentifier();
    }

    private Item getEvidence(String method) throws ObjectStoreException {
        Item evidence = evidenceByMethod.get(method);
        if (evidence == null) {
            String abbreviation = methodAbbreviations.get(method);
            Item code = createItem("OrthologueEvidenceCode");
            String name = methodNames.get(method);
            code.setAttribute("abbreviation", abbreviation == null ? method : abbreviation);
            code.setAttribute("name", name == null ? method : name);
            store(code);
            evidence = createItem("OrthologueEvidence");
            evidence.setReference("evidenceCode", code);
            evidenceByMethod.put(method, evidence);
        }
        return evidence;
    }

    private String getDataSet() {
        if (dataSetRef == null) {
            dataSetRef = getDataSet(dataSetTitle, getDataSource(dataSourceName));
        }
        return dataSetRef;
    }

    private void storeGenes() throws ObjectStoreException {
        for (Item gene : genes.values()) {
            store(gene);
        }
    }

    private void storeEvidence() throws ObjectStoreException {
        for (Item evidence : evidenceByMethod.values()) {
            store(evidence);
        }
    }

    private static void setIfNumber(Item item, String field, String value) {
        String v = value.trim();
        if (v.matches("\\d+")) {
            item.setAttribute(field, v);
        }
    }

    /** DIOPT writes Yes / No. */
    private static void setYesNo(Item item, String field, String value) {
        if ("Yes".equalsIgnoreCase(value.trim())) {
            item.setAttribute(field, "true");
        } else if ("No".equalsIgnoreCase(value.trim())) {
            item.setAttribute(field, "false");
        }
    }
}
