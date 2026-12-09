package org.intermine.bio.dataconversion;

import java.io.File;
import java.io.FileReader;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;

import junit.framework.TestCase;

import org.intermine.dataconversion.MockItemWriter;
import org.intermine.metadata.Model;
import org.intermine.model.fulldata.Item;

/**
 * The data.set source property (setDataSet) names the DataSet of every BioEntity the converter stores, and a
 * Protein with genes.primaryIdentifier fills Protein.genes (Gene.proteins).
 */
public class WormbaseAcedbConverterDataSetTest extends TestCase
{
    private File resource(String name) throws Exception {
        return new File(getClass().getClassLoader().getResource(name).toURI());
    }

    /** names of the DataSets that the stored items point to */
    private Set<String> laboratoryDataSetNames(String dataSetProperty) throws Exception {
        MockItemWriter writer = new MockItemWriter(new HashMap<String, Item>());
        WormbaseAcedbConverter converter =
                new WormbaseAcedbConverter(writer, Model.getInstanceByName("genomic"));
        converter.setKeyFile(resource("wormbase-acedb_keys.properties").getAbsolutePath());
        converter.setMappingFile(resource("Protein_genes_mapping.properties").getAbsolutePath());
        converter.setSourceClass("Protein");
        if (dataSetProperty != null) {
            converter.setDataSet(dataSetProperty);
        }
        File input = resource("Protein_genes.xml");
        converter.setCurrentFile(input);
        converter.process(new FileReader(input));
        converter.close();

        HashMap<String, String> names = new HashMap<String, String>();
        Set<String> used = new HashSet<String>();
        for (org.intermine.xml.full.Item item : writer.getItems()) {
            if ("DataSet".equals(item.getClassName())) {
                names.put(item.getIdentifier(), item.getAttribute("name").getValue());
            }
        }
        int linked = 0;
        for (org.intermine.xml.full.Item item : writer.getItems()) {
            if (item.getCollection("dataSets") != null) {
                linked++;
                for (String refId : item.getCollection("dataSets").getRefIds()) {
                    used.add(names.get(refId));
                }
            }
        }
        assertTrue("no item is linked to a DataSet", linked > 0);
        return used;
    }

    public void testProteinGenes() throws Exception {
        MockItemWriter writer = new MockItemWriter(new HashMap<String, Item>());
        WormbaseAcedbConverter converter =
                new WormbaseAcedbConverter(writer, Model.getInstanceByName("genomic"));
        converter.setKeyFile(resource("wormbase-acedb_keys.properties").getAbsolutePath());
        converter.setMappingFile(resource("Protein_genes_mapping.properties").getAbsolutePath());
        converter.setSourceClass("Protein");
        File input = resource("Protein_genes.xml");
        converter.setCurrentFile(input);
        converter.process(new FileReader(input));
        converter.close();
        int withGenes = 0;
        int genes = 0;
        for (org.intermine.xml.full.Item item : writer.getItems()) {
            if ("Protein".equals(item.getClassName()) && item.getCollection("genes") != null) {
                withGenes++;
                genes += item.getCollection("genes").getRefIds().size();
            }
        }
        assertEquals(1, withGenes);
        assertEquals(2, genes);
    }

    public void testDefaultDataSet() throws Exception {
        Set<String> expected = new HashSet<String>();
        expected.add("WormBaseAcedbConverter");
        assertEquals(expected, laboratoryDataSetNames(null));
    }

    public void testDataSetFromSourceProperty() throws Exception {
        Set<String> expected = new HashSet<String>();
        expected.add("AceDB XML (Laboratory)");
        assertEquals(expected, laboratoryDataSetNames("AceDB XML (Laboratory)"));
    }

    public void testEmptyDataSetKeepsDefault() throws Exception {
        Set<String> expected = new HashSet<String>();
        expected.add("WormBaseAcedbConverter");
        assertEquals(expected, laboratoryDataSetNames("  "));
    }
}
