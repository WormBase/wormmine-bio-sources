package org.intermine.bio.dataconversion;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

import junit.framework.TestCase;

import org.intermine.dataconversion.ItemWriter;
import org.intermine.metadata.InterMineModelParser;
import org.intermine.metadata.Model;
import org.intermine.metadata.ReferenceDescriptor;
import org.intermine.xml.full.Item;
import org.intermine.xml.full.ItemFactory;

/**
 * The reverse collection of a referenced stub (Gene.alleles) must come out exactly as with
 * Item.addToCollection: ids in the order added, each once. Long lists take the set path of
 * addToRevColIfExists, so the cases cover the switch from list search to set, repeated ids,
 * and a list changed by someone else while the set exists.
 */
public class WormbaseAcedbConverterRevColTest extends TestCase
{
    private static final String MODEL =
            "<model name=\"revcol\" package=\"org.test\">"
            + "<class name=\"Allele\" is-interface=\"true\">"
            + "<reference name=\"gene\" referenced-type=\"Gene\" reverse-reference=\"alleles\"/></class>"
            + "<class name=\"Gene\" is-interface=\"true\">"
            + "<collection name=\"alleles\" referenced-type=\"Allele\" reverse-reference=\"gene\"/></class>"
            // classes the BioFileConverter constructor creates
            + "<class name=\"Ontology\" is-interface=\"true\"><attribute name=\"name\" type=\"java.lang.String\"/><attribute name=\"url\" type=\"java.lang.String\"/><attribute name=\"description\" type=\"java.lang.String\"/></class>"
            + "<class name=\"DataSource\" is-interface=\"true\"><attribute name=\"name\" type=\"java.lang.String\"/><attribute name=\"url\" type=\"java.lang.String\"/><attribute name=\"description\" type=\"java.lang.String\"/></class>"
            + "<class name=\"DataSet\" is-interface=\"true\"><attribute name=\"name\" type=\"java.lang.String\"/><attribute name=\"url\" type=\"java.lang.String\"/><attribute name=\"description\" type=\"java.lang.String\"/>"
            + "<reference name=\"dataSource\" referenced-type=\"DataSource\"/></class>"
            + "</model>";

    private Model model;
    private ItemFactory factory;
    private WormbaseAcedbConverter converter;
    private ReferenceDescriptor geneRef;

    protected void setUp() throws Exception {
        model = new InterMineModelParser().process(new StringReader(MODEL));
        factory = new ItemFactory(model);
        converter = new WormbaseAcedbConverter(new NullWriter(), model);
        geneRef = (ReferenceDescriptor) model.getClassDescriptorByName("org.test.Allele")
                .getFieldDescriptorByName("gene");
    }

    private Item allele(int n) {
        Item a = factory.makeItem("0_" + n, "Allele", "");
        return a;
    }

    private void checkSequence(int[] sequence) throws Exception {
        Item gene = factory.makeItem("1_1", "Gene", "");
        Item expected = factory.makeItem("1_1", "Gene", "");
        for (int n : sequence) {
            Item a = allele(n);
            converter.addToRevColIfExists(a, gene, geneRef);
            expected.addToCollection("alleles", a);
        }
        List<String> want = expected.getCollection("alleles").getRefIds();
        assertEquals(want, gene.getCollection("alleles").getRefIds());
    }

    public void testShortListKeepsOrderAndDropsRepeats() throws Exception {
        checkSequence(new int[] {5, 3, 5, 9, 3, 1});
    }

    public void testLongListWithRepeatsAcrossTheThreshold() throws Exception {
        int[] seq = new int[5000];
        for (int i = 0; i < seq.length; i++) {
            seq[i] = (i * 7919) % 1500;
        }
        checkSequence(seq);
    }

    public void testListChangedElsewhereIsNotDuplicated() throws Exception {
        Item gene = factory.makeItem("1_1", "Gene", "");
        List<String> expected = new ArrayList<String>();
        for (int n = 0; n < 100; n++) {
            converter.addToRevColIfExists(allele(n), gene, geneRef);
            expected.add("0_" + n);
        }
        // other code appends to and replaces the list while the converter holds a set for it
        gene.getCollection("alleles").getRefIds().add("0_500");
        expected.add("0_500");
        converter.addToRevColIfExists(allele(500), gene, geneRef);
        converter.addToRevColIfExists(allele(100), gene, geneRef);
        expected.add("0_100");
        List<String> replaced = new ArrayList<String>(gene.getCollection("alleles").getRefIds());
        replaced.add("0_700");
        gene.getCollection("alleles").setRefIds(replaced);
        expected.add("0_700");
        converter.addToRevColIfExists(allele(700), gene, geneRef);
        converter.addToRevColIfExists(allele(3), gene, geneRef);
        converter.addToRevColIfExists(allele(701), gene, geneRef);
        expected.add("0_701");
        assertEquals(expected, gene.getCollection("alleles").getRefIds());
    }

    public void testTwoStubsDoNotShareIds() throws Exception {
        Item g1 = factory.makeItem("1_1", "Gene", "");
        Item g2 = factory.makeItem("1_2", "Gene", "");
        for (int n = 0; n < 200; n++) {
            converter.addToRevColIfExists(allele(n), g1, geneRef);
        }
        for (int n = 100; n < 300; n++) {
            converter.addToRevColIfExists(allele(n), g2, geneRef);
        }
        assertEquals(200, g1.getCollection("alleles").getRefIds().size());
        assertEquals(200, g2.getCollection("alleles").getRefIds().size());
        assertEquals("0_100", g2.getCollection("alleles").getRefIds().get(0));
    }

    private static class NullWriter implements ItemWriter {
        public Integer store(org.intermine.model.fulldata.Item item) { return 0; }
        public void store(org.intermine.model.fulldata.ReferenceList r, Integer id) { }
        public void store(org.intermine.model.fulldata.Reference r, Integer id) { }
        public void store(org.intermine.model.fulldata.Attribute a, Integer id) { }
        public void storeAll(java.util.Collection<org.intermine.model.fulldata.Item> items) { }
        public void close() { }
    }
}
