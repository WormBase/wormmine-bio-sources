package org.intermine.bio.dataconversion;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import junit.framework.TestCase;

import org.intermine.dataconversion.MockItemWriter;
import org.intermine.metadata.Model;
import org.intermine.model.fulldata.Item;

/**
 * Regions with coordinates are attached only to the WormBase protein with the UniProt canonical sequence; the other
 * proteins of the accession get the domain link without start and end; Proteins are keyed on
 * primaryIdentifier; the file may be gzipped; a signature of a database that is not known does not stop the run.
 */
public class Protein2iprWormConverterTest extends TestCase
{
    private File resource(String name) throws Exception {
        return new File(getClass().getClassLoader().getResource(name).toURI());
    }

    private List<org.intermine.xml.full.Item> run(File input) throws Exception {
        MockItemWriter writer = new MockItemWriter(new HashMap<String, Item>());
        Protein2iprWormConverter converter =
                new Protein2iprWormConverter(writer, Model.getInstanceByName("genomic"));
        converter.setProteinFile(resource("proteins_sample.tsv").getAbsolutePath());
        converter.setCurrentFile(input);
        converter.process(new FileReader(input));
        converter.close();
        return new ArrayList<org.intermine.xml.full.Item>(writer.getItems());
    }

    private void check(List<org.intermine.xml.full.Item> items) {
        int withCoordinates = 0;
        int without = 0;
        List<String> proteins = new ArrayList<String>();
        Map<String, String> proteinOf = new HashMap<String, String>();
        for (org.intermine.xml.full.Item item : items) {
            if ("Protein".equals(item.getClassName())) {
                assertNull(item.getAttribute("primaryAccession"));
                String id = item.getAttribute("primaryIdentifier").getValue();
                proteins.add(id);
                proteinOf.put(item.getIdentifier(), id);
            }
        }
        for (org.intermine.xml.full.Item item : items) {
            if ("ProteinDomainRegion".equals(item.getClassName())) {
                String id = proteinOf.get(item.getReference("protein").getRefId());
                if (item.getAttribute("start") != null) {
                    withCoordinates++;
                    assertTrue(id + " is not canonical", "CE99999".equals(id) || "CBP39702".equals(id));
                    assertNotNull(item.getAttribute("end"));
                } else {
                    without++;
                    assertEquals("CE16290", id);
                    assertNull(item.getAttribute("end"));
                }
            }
        }
        // O45700 names CE16290 and CE99999 but only CE99999 has the UniProt canonical sequence:
        // CE99999 gets 2 regions with coordinates, CE16290 one region per signature without them;
        // A8WIT6: 1 region for CBP39702; Q99999 is not loaded
        assertEquals(3, withCoordinates);
        assertEquals(2, without);
        assertEquals(3, proteins.size());
        assertTrue(proteins.containsAll(java.util.Arrays.asList("CE16290", "CE99999", "CBP39702")));
    }

    public void testCoordinatesOnlyOnTheCanonicalProtein() throws Exception {
        check(run(resource("protein2ipr_sample.dat")));
    }

    public void testGzippedFileGivesTheSameObjects() throws Exception {
        File gz = File.createTempFile("protein2ipr", ".dat.gz");
        try (InputStream in = new FileInputStream(resource("protein2ipr_sample.dat"));
                OutputStream out = new GZIPOutputStream(new FileOutputStream(gz))) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
        try {
            check(run(gz));
        } finally {
            gz.delete();
        }
    }
}
