package org.intermine.bio.dataconversion;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.GZIPOutputStream;

import junit.framework.TestCase;

import org.intermine.dataconversion.MockItemWriter;
import org.intermine.metadata.Model;
import org.intermine.model.fulldata.Item;

/**
 * The converter must give the same objects for a dump stored as .xml and as .xml.gz (FileConverterTask hands over a
 * FileReader on the file in both cases, the converter reads the .gz through GZIPInputStream).
 */
public class WormbaseAcedbConverterGzTest extends TestCase
{
    private static final String CLASSES = "classes";
    private static final String VALUES = "values";

    private File resource(String name) throws Exception {
        return new File(getClass().getClassLoader().getResource(name).toURI());
    }

    /** item count per class, and the sorted attribute values of the Laboratory items */
    private TreeMap<String, Object> run(File input) throws Exception {
        MockItemWriter writer = new MockItemWriter(new HashMap<String, Item>());
        WormbaseAcedbConverter converter =
                new WormbaseAcedbConverter(writer, Model.getInstanceByName("genomic"));
        converter.setKeyFile(resource("wormbase-acedb_keys.properties").getAbsolutePath());
        converter.setMappingFile(resource("Laboratory_gz_mapping.properties").getAbsolutePath());
        converter.setSourceClass("Laboratory");
        converter.setCurrentFile(input);
        converter.process(new FileReader(input));
        converter.close();

        TreeMap<String, Integer> classes = new TreeMap<String, Integer>();
        Set<String> values = new TreeSet<String>();
        for (org.intermine.xml.full.Item item : writer.getItems()) {
            Integer n = classes.get(item.getClassName());
            classes.put(item.getClassName(), n == null ? 1 : n + 1);
            if ("Laboratory".equals(item.getClassName())) {
                for (org.intermine.xml.full.Attribute a : item.getAttributes()) {
                    values.add(a.getName() + "=" + a.getValue());
                }
            }
        }
        TreeMap<String, Object> result = new TreeMap<String, Object>();
        result.put(CLASSES, classes);
        result.put(VALUES, values);
        return result;
    }

    public void testGzipGivesSameObjectsAsPlain() throws Exception {
        File dir = File.createTempFile("acedbgz", "");
        assertTrue(dir.delete() && dir.mkdir());
        File plain = new File(dir, "Laboratory.xml");
        File gz = new File(dir, "Laboratory.xml.gz");
        try (InputStream in = new FileInputStream(resource("Laboratory_gz.xml"));
                OutputStream p = new FileOutputStream(plain);
                OutputStream g = new GZIPOutputStream(new FileOutputStream(gz))) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                p.write(buf, 0, n);
                g.write(buf, 0, n);
            }
        }
        try {
            TreeMap<String, Object> fromPlain = run(plain);
            TreeMap<String, Object> fromGz = run(gz);
            assertEquals("Laboratory items from the plain file",
                    Integer.valueOf(3), ((TreeMap<?, ?>) fromPlain.get(CLASSES)).get("Laboratory"));
            assertEquals(fromPlain, fromGz);
        } finally {
            plain.delete();
            gz.delete();
            dir.delete();
        }
    }
}
