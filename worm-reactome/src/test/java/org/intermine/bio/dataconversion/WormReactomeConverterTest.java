package org.intermine.bio.dataconversion;

import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeMap;

import junit.framework.TestCase;

import org.intermine.dataconversion.ItemWriter;
import org.intermine.metadata.Model;
import org.intermine.xml.full.Item;
import org.intermine.xml.full.ItemHelper;

/**
 * Sample of Ensembl2Reactome_All_Levels.txt: two genes with their pathways (WBGene rows), three transcript-name rows,
 * one Homo sapiens row and one repeated gene-pathway row.
 */
public class WormReactomeConverterTest extends TestCase
{
    static class CountingWriter implements ItemWriter
    {
        final List<Item> items = new ArrayList<Item>();
        public Integer store(org.intermine.model.fulldata.Item fd) {
            items.add(ItemHelper.convert(fd));
            return items.size();
        }
        public void store(org.intermine.model.fulldata.ReferenceList r, Integer id) { }
        public void store(org.intermine.model.fulldata.Reference r, Integer id) { }
        public void store(org.intermine.model.fulldata.Attribute at, Integer id) { }
        public void storeAll(Collection<org.intermine.model.fulldata.Item> c) {
            for (org.intermine.model.fulldata.Item i : c) {
                store(i);
            }
        }
        public void close() { }
    }

    public void testSample() throws Exception {
        CountingWriter w = new CountingWriter();
        WormReactomeConverter c = new WormReactomeConverter(w, Model.getInstanceByName("genomic"));
        c.setReactomeTaxon("6239");
        File f = new File(getClass().getClassLoader().getResource("Ensembl2Reactome_sample.txt").toURI());
        c.process(new FileReader(f));
        c.close();
        TreeMap<String, Integer> perClass = new TreeMap<String, Integer>();
        int links = 0;
        Item pathway = null;
        for (Item i : w.items) {
            Integer n = perClass.get(i.getClassName());
            perClass.put(i.getClassName(), n == null ? 1 : n + 1);
            if ("Gene".equals(i.getClassName())) {
                links += i.getCollection("pathways").getRefIds().size();
                assertTrue(i.getAttribute("primaryIdentifier").getValue().startsWith("WBGene"));
            }
            if ("Pathway".equals(i.getClassName()) && "R-CEL-5617833".equals(i.getAttribute("identifier").getValue())) {
                pathway = i;
            }
        }
        assertEquals(2, (int) perClass.get("Gene"));
        // 5 rows of WBGene00006960 (one repeated) and 2 of WBGene00013258: 6 distinct pairs; the transcript-name rows
        // (2RSSE.1b.1) and the Homo sapiens row add nothing
        assertEquals(Integer.valueOf(6), perClass.get("Pathway"));
        assertEquals(6, links);
        assertNotNull(pathway);
        assertEquals("Cilium Assembly", pathway.getAttribute("name").getValue());
        assertEquals(1, pathway.getCollection("genes").getRefIds().size());
    }

    // Protein rows: two isoforms (CE16290, CE99999) of one accession in one pathway, one in a second pathway (repeated
    // once); an accession that was not replaced by a protein id and a Homo sapiens row add nothing
    public void testProteinRows() throws Exception {
        CountingWriter w = new CountingWriter();
        WormReactomeConverter c = new WormReactomeConverter(w, Model.getInstanceByName("genomic"));
        c.setReactomeTaxon("6239");
        c.setReactomeIdType("protein");
        File f = new File(getClass().getClassLoader().getResource("Protein2Reactome_sample.txt").toURI());
        c.process(new FileReader(f));
        c.close();
        int proteins = 0;
        int links = 0;
        int genes = 0;
        int pathways = 0;
        for (Item i : w.items) {
            if ("Protein".equals(i.getClassName())) {
                proteins++;
                links += i.getCollection("pathways").getRefIds().size();
                assertNull(i.getAttribute("primaryAccession"));
            } else if ("Gene".equals(i.getClassName())) {
                genes++;
            } else if ("Pathway".equals(i.getClassName())) {
                pathways++;
                assertNotNull(i.getCollection("proteins"));
            }
        }
        assertEquals(2, proteins);
        assertEquals(3, links);
        assertEquals(0, genes);
        assertEquals(2, pathways);
    }
}
