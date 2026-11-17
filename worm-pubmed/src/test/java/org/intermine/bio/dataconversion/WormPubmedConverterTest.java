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
        return run(input, loadAuthors, null);
    }

    private CountingWriter run(File input, String loadAuthors, File wormbaseFields) throws Exception {
        CountingWriter w = new CountingWriter();
        WormPubmedConverter c = new WormPubmedConverter(w, Model.getInstanceByName("genomic"));
        if (loadAuthors != null) {
            c.setPubmedLoadAuthors(loadAuthors);
        }
        if (wormbaseFields != null) {
            c.setPubmedWormbaseFieldsFile(wormbaseFields.getAbsolutePath());
        }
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
        CountingWriter w = run(resource("pubmed_sample.xml"), null);
        Map<String, Item> pubs = publications(w);
        assertEquals("book article and repeated PMID are not loaded", 5, pubs.size());
        assertTrue(count(w, "MeshTerm") >= 2);
        assertEquals("no WormBase paper list: authors are not added by guess", 0, count(w, "Author"));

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

    /**
     * wb_paper_fields_sample.tsv: 3374 has title, journal, year and authors on the WormBase paper, 8804 has every field,
     * 8805 none. The records 90000001 and 90000002 are not WormBase papers and get everything, authors included.
     */
    public void testWormbaseFieldsAreLeftOut() throws Exception {
        CountingWriter w = run(resource("pubmed_sample.xml"), null, resource("wb_paper_fields_sample.tsv"));
        Map<String, Item> pubs = publications(w);
        Item a = pubs.get("3374");
        assertFalse(a.hasAttribute("title"));
        assertFalse(a.hasAttribute("journal"));
        assertFalse(a.hasAttribute("year"));
        assertFalse(a.hasAttribute("firstAuthor"));
        assertEquals("1", a.getAttribute("issue").getValue());
        assertEquals("53", a.getAttribute("volume").getValue());
        assertTrue(a.hasAttribute("doi"));
        Item b = pubs.get("8804");
        assertFalse(b.hasAttribute("title") || b.hasAttribute("volume") || b.hasAttribute("pages")
                || b.hasAttribute("year") || b.hasAttribute("month") || b.hasAttribute("firstAuthor"));
        assertTrue("abstract is never a WormBase field", b.hasAttribute("abstractText"));
        Item c = pubs.get("8805");
        assertTrue(c.hasAttribute("title") && c.hasAttribute("year") && c.hasAttribute("firstAuthor"));
        assertFalse("8805 has no authors on the WormBase paper, but is listed with no fields: PubMed authors",
                !c.hasCollection("authors"));
        assertFalse("3374 has WormBase authors", a.hasCollection("authors"));
        assertTrue(pubs.get("90000001").hasCollection("authors"));
        assertEquals(2, pubs.get("90000001").getCollection("authors").getRefIds().size());
    }

    public void testLoadAuthors() throws Exception {
        CountingWriter w = run(resource("pubmed_sample.xml"), "true", resource("wb_paper_fields_sample.tsv"));
        Item p = publications(w).get("90000001");
        assertTrue("true: authors on every record, also where WormBase has them",
                publications(w).get("3374").hasCollection("authors"));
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
