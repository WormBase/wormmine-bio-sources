package org.intermine.bio.dataconversion;

import java.io.BufferedReader;
import java.io.Reader;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.apache.log4j.Logger;
import org.intermine.dataconversion.ItemWriter;
import org.intermine.metadata.Model;
import org.intermine.objectstore.ObjectStoreException;
import org.intermine.xml.full.Item;

/**
 * Loads the Reactome C. elegans pathways from Ensembl2Reactome_All_Levels.txt. In that file the C. elegans gene ids are
 * WormBase gene ids (WBGene00000001) next to transcript names; only the WBGene rows are used (the transcript rows
 * resolve to the same genes, so they add no gene-pathway pair). The Gene item carries primaryIdentifier only and
 * merges with the WormBase gene, no UniProt data is needed.
 *
 * Columns (tab separated): gene id, pathway id, URL, pathway name, evidence code, organism name.
 */
public class WormReactomeConverter extends BioFileConverter
{
    private static final Logger LOG = Logger.getLogger(WormReactomeConverter.class);
    private static final Pattern WBGENE = Pattern.compile("WBGene\\d{8}");
    private String organismName = "Caenorhabditis elegans";
    private String taxonId = "6239";
    private final Map<String, Item> pathways = new HashMap<String, Item>();
    private final Map<String, Item> genes = new HashMap<String, Item>();
    private final Set<String> seenPairs = new HashSet<String>();
    private int rows, wbgeneRows, otherIdRows, pairs;

    /**
     * @param writer the ItemWriter used to handle the resultant items
     * @param model the Model
     */
    public WormReactomeConverter(ItemWriter writer, Model model) {
        super(writer, model, "Reactome", "Reactome pathways data set",
                "https://creativecommons.org/publicdomain/zero/1.0/");
    }

    /** @param organismName organism column value to keep, default Caenorhabditis elegans */
    public void setReactomeOrganismName(String organismName) {
        this.organismName = organismName;
    }

    /** @param taxonId taxon id of the kept organism, default 6239 */
    public void setReactomeTaxonId(String taxonId) {
        this.taxonId = taxonId;
    }

    @Override
    public void process(Reader reader) throws Exception {
        BufferedReader in = new BufferedReader(reader);
        String line;
        while ((line = in.readLine()) != null) {
            if (line.isEmpty() || line.charAt(0) == '#') {
                continue;
            }
            String[] f = line.split("\t", -1);
            if (f.length != 6) {
                throw new RuntimeException("Invalid line length " + f.length + ": " + line);
            }
            if (!organismName.equals(f[5])) {
                continue;
            }
            rows++;
            if (!WBGENE.matcher(f[0]).matches()) {
                otherIdRows++;
                continue;
            }
            wbgeneRows++;
            if (!seenPairs.add(f[0] + "|" + f[1])) {
                continue;
            }
            pairs++;
            Item pathway = getPathway(f[1], f[3]);
            Item gene = getGene(f[0]);
            gene.addToCollection("pathways", pathway);
            pathway.addToCollection("genes", gene);
        }
    }

    @Override
    public void close() throws ObjectStoreException {
        for (Item item : genes.values()) {
            store(item);
        }
        for (Item item : pathways.values()) {
            store(item);
        }
        LOG.info("worm-reactome: " + rows + " " + organismName + " rows, " + wbgeneRows + " WBGene rows, "
                + otherIdRows + " transcript-name rows skipped, " + pairs + " gene-pathway pairs, "
                + genes.size() + " genes, " + pathways.size() + " pathways");
    }

    private Item getPathway(String identifier, String name) {
        Item item = pathways.get(identifier);
        if (item == null) {
            item = createItem("Pathway");
            item.setAttribute("identifier", identifier);
            item.setAttribute("name", name);
            pathways.put(identifier, item);
        }
        return item;
    }

    private Item getGene(String primaryIdentifier) throws ObjectStoreException {
        Item item = genes.get(primaryIdentifier);
        if (item == null) {
            item = createItem("Gene");
            item.setAttribute("primaryIdentifier", primaryIdentifier);
            item.setReference("organism", getOrganism(taxonId));
            genes.put(primaryIdentifier, item);
        }
        return item;
    }
}
