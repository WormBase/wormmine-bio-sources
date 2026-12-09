package org.intermine.bio.dataconversion;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;

import junit.framework.TestCase;

import org.intermine.dataconversion.MockItemWriter;
import org.intermine.metadata.Model;
import org.intermine.model.fulldata.Item;

/**
 * UniProt entries that list WormBase protein ids ("protein sequence ID" of the WormBase dbReference) become the
 * Proteins with those ids, so that they merge with the WormBase proteins; the genes are WormBase gene ids.
 *
 * Test data (src/test/resources):
 * 6239 Swiss-Prot  O45700, names CE16290 and CE99999, gene WBGene00011021
 * 6239 TrEMBL      Q00001 (names CE16290 again), Q27463 (no WormBase reference)
 * 6238 TrEMBL      A8WIT6 (names CBP39702), A0AAE8ZPL7 (no WormBase reference; C. briggsae is linked-only)
 */
public class UniprotWormConverterTest extends TestCase
{
    private MockItemWriter writer;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        writer = new MockItemWriter(new HashMap<String, Item>());
        UniprotWormConverter converter =
                new UniprotWormConverter(writer, Model.getInstanceByName("genomic"));
        converter.setUniprotOrganisms("6239 6238");
        converter.setLoadfragments("true");
        converter.setCanonicalOptional("true");
        File dir = new File(getClass().getClassLoader().getResource("6239_uniprot_sprot.xml").toURI())
                .getParentFile();
        converter.process(dir);
        converter.close();
    }

    private Map<String, org.intermine.xml.full.Item> proteinsByIdentifier() {
        Map<String, org.intermine.xml.full.Item> proteins =
                new HashMap<String, org.intermine.xml.full.Item>();
        for (org.intermine.xml.full.Item item : writer.getItems()) {
            if ("Protein".equals(item.getClassName())) {
                String id = item.getAttribute("primaryIdentifier").getValue();
                assertNull("two Proteins with primaryIdentifier " + id, proteins.put(id, item));
            }
        }
        return proteins;
    }

    public void testProteinsAreKeyedOnWormBaseIds() {
        // CE16290 and CE99999 from one entry, CBP39702; the second entry that names CE16290 is skipped;
        // Q27463 (C. elegans, unlinked) is kept under its entry name; A0AAE8ZPL7 is not loaded (linked-only)
        assertEquals(new TreeSet<String>(java.util.Arrays.asList(
                "CE16290", "CE99999", "CBP39702", "Q27463_CAEEL")),
                new TreeSet<String>(proteinsByIdentifier().keySet()));
    }

    public void testEveryProteinOfAnEntryCarriesTheAccessionAndGene() {
        Map<String, org.intermine.xml.full.Item> proteins = proteinsByIdentifier();
        org.intermine.xml.full.Item first = proteins.get("CE16290");
        org.intermine.xml.full.Item second = proteins.get("CE99999");
        assertEquals("O45700", first.getAttribute("primaryAccession").getValue());
        assertEquals("O45700", second.getAttribute("primaryAccession").getValue());
        assertEquals(first.getCollection("genes").getRefIds(), second.getCollection("genes").getRefIds());
        assertEquals(first.getReference("organism").getRefId(), second.getReference("organism").getRefId());
        assertEquals(first.getCollection("keywords").getRefIds(), second.getCollection("keywords").getRefIds());
    }

    public void testSequenceOfWormBaseProteinsComesFromWormBase() {
        Map<String, org.intermine.xml.full.Item> proteins = proteinsByIdentifier();
        for (String id : new String[] {"CE16290", "CE99999", "CBP39702"}) {
            assertNull(id + " has a sequence", proteins.get(id).getReference("sequence"));
            assertNull(id + " has a length", proteins.get(id).getAttribute("length"));
        }
        assertNotNull(proteins.get("Q27463_CAEEL").getReference("sequence"));
    }

    public void testGenesAreWormBaseGeneIds() {
        TreeSet<String> genes = new TreeSet<String>();
        for (org.intermine.xml.full.Item item : writer.getItems()) {
            if ("Gene".equals(item.getClassName())) {
                genes.add(item.getAttribute("primaryIdentifier").getValue());
            }
        }
        assertTrue(genes.toString(), genes.contains("WBGene00011021"));
        for (String g : genes) {
            assertTrue(g, g.startsWith("WBGene"));
        }
    }

    private MockItemWriter runWithCanonical(String canonicalLines) throws Exception {
        MockItemWriter w = new MockItemWriter(new HashMap<String, Item>());
        UniprotWormConverter converter =
                new UniprotWormConverter(w, Model.getInstanceByName("genomic"));
        converter.setUniprotOrganisms("6239 6238");
        converter.setLoadfragments("true");
        converter.setCanonicalOptional(canonicalLines == null ? "true" : "false");
        if (canonicalLines != null) {
            File f = File.createTempFile("canonical", ".tsv");
            f.deleteOnExit();
            java.nio.file.Files.write(f.toPath(), canonicalLines.getBytes("UTF-8"));
            converter.setCanonicalFile(f.getPath());
        }
        File dir = new File(getClass().getClassLoader().getResource("6239_uniprot_sprot.xml").toURI())
                .getParentFile();
        converter.process(dir);
        converter.close();
        return w;
    }

    private Map<String, org.intermine.xml.full.Item> proteinsOf(MockItemWriter w) {
        Map<String, org.intermine.xml.full.Item> proteins =
                new HashMap<String, org.intermine.xml.full.Item>();
        for (org.intermine.xml.full.Item item : w.getItems()) {
            if ("Protein".equals(item.getClassName())) {
                proteins.put(item.getAttribute("primaryIdentifier").getValue(), item);
            }
        }
        return proteins;
    }

    private int featuresOf(MockItemWriter w, org.intermine.xml.full.Item protein) {
        int n = 0;
        for (org.intermine.xml.full.Item item : w.getItems()) {
            if ("UniProtFeature".equals(item.getClassName()) && item.getReference("protein") != null
                    && protein.getIdentifier().equals(item.getReference("protein").getRefId())) {
                n++;
            }
        }
        return n;
    }

    public void testOnlyTheCanonicalIsoformIsCanonicalAndHasFeatures() throws Exception {
        // O45700 names CE16290 and CE99999; the canonical sequence is CE99999 (second id)
        MockItemWriter w = runWithCanonical("O45700\tCE99999\tmd5\n");
        Map<String, org.intermine.xml.full.Item> proteins = proteinsOf(w);
        assertEquals("false", proteins.get("CE16290").getAttribute("isUniprotCanonical").getValue());
        assertEquals("true", proteins.get("CE99999").getAttribute("isUniprotCanonical").getValue());
        assertEquals(0, featuresOf(w, proteins.get("CE16290")));
        assertTrue(featuresOf(w, proteins.get("CE99999")) > 0);
        // the other isoform keeps the accession, genes and keywords
        assertEquals("O45700", proteins.get("CE16290").getAttribute("primaryAccession").getValue());
        assertNotNull(proteins.get("CE16290").getCollection("keywords"));
    }

    public void testFeaturesOnFirstIdWhenItIsCanonical() throws Exception {
        MockItemWriter w = runWithCanonical("O45700\tCE16290\tlength\n");
        Map<String, org.intermine.xml.full.Item> proteins = proteinsOf(w);
        assertEquals("true", proteins.get("CE16290").getAttribute("isUniprotCanonical").getValue());
        assertEquals("false", proteins.get("CE99999").getAttribute("isUniprotCanonical").getValue());
        assertTrue(featuresOf(w, proteins.get("CE16290")) > 0);
        assertEquals(0, featuresOf(w, proteins.get("CE99999")));
    }

    public void testIdenticalCanonicalSequencesAllGetTheFeatures() throws Exception {
        MockItemWriter w = runWithCanonical("O45700\tCE16290\tmd5\nO45700\tCE99999\tmd5\n");
        Map<String, org.intermine.xml.full.Item> proteins = proteinsOf(w);
        int a = featuresOf(w, proteins.get("CE16290"));
        assertTrue(a > 0);
        assertEquals(a, featuresOf(w, proteins.get("CE99999")));
    }

    public void testNoMatchingIsoformMeansNoCanonicalAndNoFeatures() throws Exception {
        MockItemWriter w = runWithCanonical("O45700\tCE00000\tmd5\n");
        Map<String, org.intermine.xml.full.Item> proteins = proteinsOf(w);
        for (String id : new String[] {"CE16290", "CE99999"}) {
            assertEquals("false", proteins.get(id).getAttribute("isUniprotCanonical").getValue());
            assertEquals(0, featuresOf(w, proteins.get(id)));
        }
    }

    public void testMissingCanonicalFileFails() throws Exception {
        MockItemWriter w = new MockItemWriter(new HashMap<String, Item>());
        UniprotWormConverter converter =
                new UniprotWormConverter(w, Model.getInstanceByName("genomic"));
        converter.setUniprotOrganisms("6239 6238");
        File dir = new File(getClass().getClassLoader().getResource("6239_uniprot_sprot.xml").toURI())
                .getParentFile();
        try {
            converter.process(dir);
            fail("process must fail without canonical.file");
        } catch (RuntimeException expected) {
            assertTrue(expected.getMessage().contains("canonical.file"));
        }
        try {
            converter.setCanonicalFile("/nonexistent/canonical.tsv");
            fail("an unreadable canonical.file must fail");
        } catch (RuntimeException expected) {
            assertTrue(expected.getMessage().contains("missing"));
        }
    }

    public void testWithoutCanonicalFileSeveralIdsAreNotCanonical() throws Exception {
        MockItemWriter w = runWithCanonical(null);
        Map<String, org.intermine.xml.full.Item> proteins = proteinsOf(w);
        assertEquals("false", proteins.get("CE16290").getAttribute("isUniprotCanonical").getValue());
        assertEquals("false", proteins.get("CE99999").getAttribute("isUniprotCanonical").getValue());
        // one id: canonical; UniProt-only protein: canonical
        assertEquals("true", proteins.get("CBP39702").getAttribute("isUniprotCanonical").getValue());
        assertEquals("true", proteins.get("Q27463_CAEEL").getAttribute("isUniprotCanonical").getValue());
    }
}
