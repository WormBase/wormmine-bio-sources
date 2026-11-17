package org.intermine.bio.dataconversion;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import junit.framework.TestCase;

import org.intermine.dataconversion.ItemWriter;
import org.intermine.metadata.Model;
import org.intermine.xml.full.Item;
import org.intermine.xml.full.ItemHelper;

/**
 * Samples cut from BioGRID 5.0.263 (C. elegans tab3) and IntAct 2026-10-17 (caeel PSI-MI XML) with a gene table of the
 * genes they use. The BioGRID sample has 16 rows: 12 physical (two of them listed in the exclude file, as if WormBase
 * had them), one genetic, one worm-human, one with an unknown gene and one repeat of a loaded pair under another
 * BioGRID id. The IntAct sample has 6 interactions: two UniProt pairs, a worm-human pair, a pair with a gene that is not
 * in the gene table (WBGene00013271 is not in WS298), a three-participant entry and a negative one.
 */
public class WormPpiConverterTest extends TestCase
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

    private File resource(String name) throws Exception {
        return new File(getClass().getClassLoader().getResource(name).toURI());
    }

    private WormPpiConverter run(CountingWriter w, String format, String input, String exclude) throws Exception {
        WormPpiConverter c = new WormPpiConverter(w, Model.getInstanceByName("genomic"));
        c.setPpiFormat(format);
        c.setPpiGenes(resource("worm_gene_ids_sample.tsv").getAbsolutePath());
        if (exclude != null) {
            c.setPpiExclude(exclude);
        }
        c.setPpiSource("Test source");
        c.setPpiDataset("Test data set");
        File f = resource(input);
        c.setCurrentFile(f);
        c.process(new FileReader(f));
        c.close();
        return c;
    }

    private static Set<String> interactionIds(CountingWriter w) {
        Set<String> ids = new HashSet<String>();
        for (Item i : w.items) {
            if ("Interaction".equals(i.getClassName())) {
                ids.add(i.getAttribute("primaryIdentifier").getValue());
            }
        }
        return ids;
    }

    private static Item interaction(CountingWriter w, String id) {
        for (Item i : w.items) {
            if ("Interaction".equals(i.getClassName()) && id.equals(i.getAttribute("primaryIdentifier").getValue())) {
                return i;
            }
        }
        return null;
    }

    public void testBiogrid() throws Exception {
        CountingWriter w = new CountingWriter();
        WormPpiConverter c = run(w, "biogrid-tab3", "biogrid_sample.tab3.txt",
                resource("exclude_sample.txt").getAbsolutePath());
        Map<String, Integer> s = c.getStats();
        assertEquals(16, (int) s.get("biogrid.rows"));
        assertEquals(1, (int) s.get("biogrid.skipped.notPhysical"));
        assertEquals(1, (int) s.get("biogrid.skipped.notWormWorm"));
        assertEquals(1, (int) s.get("biogrid.skipped.unresolvedGene"));
        assertEquals(2, (int) s.get("biogrid.skipped.inWormBase"));
        assertEquals(11, (int) s.get("biogrid.interactions"));
        Set<String> ids = interactionIds(w);
        assertEquals(11, ids.size());
        assertFalse("listed in the exclude file", ids.contains("BioGRID:63578"));
        assertFalse("listed in the exclude file", ids.contains("BioGRID:240152"));
        assertTrue(ids.contains("BioGRID:9999991"));

        Item y2h = interaction(w, "BioGRID:63579");
        assertEquals("Physical", y2h.getAttribute("interactionType").getValue());
        assertEquals("ProteinProtein", y2h.getAttribute("interactionSubtype").getValue());
        assertEquals("Two-hybrid", y2h.getAttribute("detectionMethod").getValue());
        assertEquals("High throughput", y2h.getAttribute("throughput").getValue());
        assertEquals("63579", y2h.getAttribute("bioGridId").getValue());
        assertEquals(2, y2h.getCollection("interactors").getRefIds().size());
        assertEquals(1, y2h.getCollection("baitGenes").getRefIds().size());
        assertEquals(1, y2h.getCollection("targetGenes").getRefIds().size());
        assertEquals("ProteinRNA", interaction(w, "BioGRID:519553").getAttribute("interactionSubtype").getValue());
        assertFalse("Reconstituted Complex has no bait", interaction(w, "BioGRID:244486").hasCollection("baitGenes"));
    }

    public void testIntact() throws Exception {
        CountingWriter w = new CountingWriter();
        WormPpiConverter c = run(w, "intact-psi25", "intact_sample.xml", null);
        Map<String, Integer> s = c.getStats();
        assertEquals(6, (int) s.get("intact.interactions"));
        assertEquals(1, (int) s.get("intact.skipped.negative"));
        assertEquals(2, (int) s.get("intact.skipped.participantNotResolvedWormProtein"));
        assertEquals(1, (int) s.get("intact.multiParticipantExpanded"));
        assertEquals(4, (int) s.get("intact.interactions.loaded"));
        Set<String> ids = interactionIds(w);
        assertTrue(ids.contains("EBI-2367600"));
        assertTrue(ids.contains("EBI-2422440"));
        assertTrue("bait times two preys", ids.contains("EBI-1000663-1") && ids.contains("EBI-1000663-2"));
        assertEquals(4, ids.size());
        Item i = interaction(w, "EBI-2367600");
        assertEquals("two hybrid pooling", i.getAttribute("detectionMethod").getValue());
        assertEquals("physical association", i.getAttribute("detectionMethodDetail").getValue());
        assertEquals(1, i.getCollection("publications").getRefIds().size());
        assertEquals(1, i.getCollection("baitGenes").getRefIds().size());
        assertEquals(1, i.getCollection("targetGenes").getRefIds().size());
    }

    public void testIntactExcludeFile() throws Exception {
        File ex = File.createTempFile("exclude", ".txt");
        Writer out = new OutputStreamWriter(new FileOutputStream(ex), "UTF-8");
        try {
            out.write("WBGene00003979|WBGene00004027|19123269\n");
        } finally {
            out.close();
        }
        try {
            CountingWriter w = new CountingWriter();
            WormPpiConverter c = run(w, "intact-psi25", "intact_sample.xml", ex.getAbsolutePath());
            assertEquals(1, (int) c.getStats().get("intact.skipped.inWormBaseOrBioGRID"));
            assertEquals(3, interactionIds(w).size());
            assertFalse(interactionIds(w).contains("EBI-2367600"));
        } finally {
            ex.delete();
        }
    }

    private static String publicationOf(String experimentBody) throws Exception {
        javax.xml.parsers.DocumentBuilderFactory f = javax.xml.parsers.DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        String xml = "<experimentDescription xmlns=\"http://psi.hupo.org/mi/mif\" id=\"1\">" + experimentBody
                + "</experimentDescription>";
        org.w3c.dom.Element e = f.newDocumentBuilder()
                .parse(new org.xml.sax.InputSource(new java.io.StringReader(xml))).getDocumentElement();
        return WormPpiConverter.experimentPublication(e);
    }

    public void testExperimentPublicationFallbacks() throws Exception {
        String unassigned = "<bibref><xref><primaryRef db=\"pubmed\" id=\"unassigned1274\" "
                + "refType=\"primary-reference\"/>%s</xref></bibref>";
        // the primaryRef of the bibref is a PubMed id
        assertEquals("14681455", publicationOf(String.format(unassigned, "").replace("unassigned1274", "14681455")));
        // unassigned, secondaryRef of the bibref is a PubMed id
        assertEquals("111", publicationOf(String.format(unassigned,
                "<secondaryRef db=\"pubmed\" id=\"111\" refType=\"primary-reference\"/>")));
        // unassigned, the experiment's own xref carries the primary-reference PubMed id (IntAct 'unassigned1274')
        assertEquals("26780296", publicationOf(String.format(unassigned, "")
                + "<xref><primaryRef db=\"intact\" id=\"EBI-1\" refType=\"identity\"/>"
                + "<secondaryRef db=\"pubmed\" id=\"26780296\" refType=\"primary-reference\"/></xref>"));
        // a see-also PubMed id is another paper: the DOI of the primary-reference is used
        assertEquals("doi:10.1016/j.cell.2012.11.042", publicationOf(String.format(unassigned, "")
                + "<xref><primaryRef db=\"doi\" id=\"doi:10.1016/J.Cell.2012.11.042\" refType=\"primary-reference\"/>"
                + "<secondaryRef db=\"pubmed\" id=\"18692475\" refType=\"see-also\"/></xref>"));
        // nothing usable
        assertEquals("", publicationOf(String.format(unassigned, "")));
    }
}
