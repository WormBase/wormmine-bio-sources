package org.intermine.bio.dataconversion;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import junit.framework.TestCase;

import org.intermine.dataconversion.ItemWriter;
import org.intermine.metadata.Model;
import org.intermine.xml.full.Item;
import org.intermine.xml.full.ItemHelper;

/**
 * pubmed_sample.xml: three real records (PMID 3374, 8804, 8805), one with inline markup, a MedlineDate, a structured
 * abstract, MeSH qualifiers and a collective author (90000001), one with an over-long abstract and the DOI in
 * ELocationID (90000002), a book article and a repeated PMID.
 */
public class WormPubmedConverterTest extends TestCase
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

    private CountingWriter run(File input, String loadAuthors) throws Exception {
        CountingWriter w = new CountingWriter();
        WormPubmedConverter c = new WormPubmedConverter(w, Model.getInstanceByName("genomic"));
        c.setPubmedLoadAuthors(loadAuthors);
        c.setCurrentFile(input);
        c.process(new java.io.FileReader(input));
        c.close();
        return w;
    }

    private static Map<String, Item> publications(CountingWriter w) {
        Map<String, Item> m = new HashMap<String, Item>();
        for (Item i : w.items) {
            if ("Publication".equals(i.getClassName())) {
                m.put(i.getAttribute("pubMedId").getValue(), i);
            }
        }
        return m;
    }

    private static int count(CountingWriter w, String cls) {
        int n = 0;
        for (Item i : w.items) {
            if (cls.equals(i.getClassName())) {
                n++;
            }
        }
        return n;
    }

    public void testSample() throws Exception {
        CountingWriter w = run(resource("pubmed_sample.xml"), "false");
        Map<String, Item> pubs = publications(w);
        assertEquals("book article and repeated PMID are not loaded", 5, pubs.size());
        assertTrue(count(w, "MeshTerm") >= 2);
        assertEquals("authors are off by default", 0, count(w, "Author"));

        Item p = pubs.get("90000001");
        assertEquals("The unc-22 gene & its H2O response.", p.getAttribute("title").getValue());
        assertEquals("First part. Second part with italics.", p.getAttribute("abstractText").getValue());
        assertEquals("1998", p.getAttribute("year").getValue());
        assertEquals("12", p.getAttribute("volume").getValue());
        assertEquals("10-20", p.getAttribute("pages").getValue());
        assertEquals("10.1000/test.1", p.getAttribute("doi").getValue());
        assertEquals("Smith AB", p.getAttribute("firstAuthor").getValue());
        assertEquals("only descriptor names, not qualifiers", 2, p.getCollection("meshTerms").getRefIds().size());

        Item q = pubs.get("90000002");
        assertEquals(2712, q.getAttribute("abstractText").getValue().length());
        assertTrue(q.getAttribute("abstractText").getValue().endsWith("..."));
        assertEquals("10.1000/eloc.2", q.getAttribute("doi").getValue());
        assertEquals("Mar", q.getAttribute("month").getValue());
        assertEquals("a record without a citation inside CommentsCorrections keeps its own PMID", "2001",
                q.getAttribute("year").getValue());

        Item r = pubs.get("3374");
        assertEquals("Attraction of the nematode Caenorhabditis elegans to pyridine.", r.getAttribute("title").getValue());
        assertEquals("Dusenbery DB", r.getAttribute("firstAuthor").getValue());
        assertFalse(r.hasAttribute("wormbaseId"));
    }

    public void testLoadAuthors() throws Exception {
        CountingWriter w = run(resource("pubmed_sample.xml"), "true");
        Item p = publications(w).get("90000001");
        assertEquals(2, p.getCollection("authors").getRefIds().size());
        assertTrue(count(w, "Author") >= 3);
    }

    public void testGzipGivesSameItems() throws Exception {
        File dir = File.createTempFile("pubmedgz", "");
        assertTrue(dir.delete() && dir.mkdir());
        File gz = new File(dir, "pubmed_000000.xml.gz");
        InputStream in = new FileInputStream(resource("pubmed_sample.xml"));
        OutputStream out = new GZIPOutputStream(new FileOutputStream(gz));
        try {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        } finally {
            in.close();
            out.close();
        }
        try {
            CountingWriter plain = run(resource("pubmed_sample.xml"), "false");
            CountingWriter zipped = run(gz, "false");
            assertEquals(plain.items.size(), zipped.items.size());
            assertEquals(publications(plain).keySet(), publications(zipped).keySet());
        } finally {
            gz.delete();
            dir.delete();
        }
    }
}
