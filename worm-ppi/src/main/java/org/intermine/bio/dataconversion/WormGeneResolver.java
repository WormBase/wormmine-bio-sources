package org.intermine.bio.dataconversion;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * Resolves the gene identifiers that BioGRID and IntAct use for C. elegans to WormBase gene ids (WBGene...).
 * Reads a tab separated table of the live C. elegans genes (prepared from the WormBase Gene dump):
 * WBGene id, sequence name, public name, NCBI gene id, comma separated UniProt accessions (empty columns allowed).
 * An identifier resolves only when it maps to exactly one gene.
 */
public class WormGeneResolver
{
    private final Set<String> genes = new HashSet<String>();
    private final Map<String, Set<String>> byEntrez = new HashMap<String, Set<String>>();
    private final Map<String, Set<String>> bySequence = new HashMap<String, Set<String>>();
    private final Map<String, Set<String>> byPublic = new HashMap<String, Set<String>>();
    private final Map<String, Set<String>> byUniprot = new HashMap<String, Set<String>>();

    /**
     * @param file the gene table, plain or .gz
     * @throws IOException if the file cannot be read
     */
    public WormGeneResolver(File file) throws IOException {
        InputStream in = new FileInputStream(file);
        if (file.getName().endsWith(".gz")) {
            in = new GZIPInputStream(in);
        }
        BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        try {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == '#') {
                    continue;
                }
                String[] f = line.split("\t", -1);
                String wb = f[0];
                genes.add(wb);
                add(bySequence, f.length > 1 ? f[1] : "", wb);
                add(byPublic, f.length > 2 ? f[2] : "", wb);
                add(byEntrez, f.length > 3 ? f[3] : "", wb);
                if (f.length > 4) {
                    for (String u : f[4].split(",")) {
                        add(byUniprot, u, wb);
                    }
                }
            }
        } finally {
            r.close();
        }
    }

    private static void add(Map<String, Set<String>> m, String key, String wb) {
        if (key.isEmpty()) {
            return;
        }
        Set<String> s = m.get(key);
        if (s == null) {
            s = new HashSet<String>();
            m.put(key, s);
        }
        s.add(wb);
    }

    private static String unique(Map<String, Set<String>> m, String key) {
        if (key == null) {
            return null;
        }
        Set<String> s = m.get(key);
        return s != null && s.size() == 1 ? s.iterator().next() : null;
    }

    /** @return the id when it is a known gene, else null */
    public String wbGene(String id) {
        return id != null && genes.contains(id) ? id : null;
    }

    /** @return the gene for a NCBI gene id, null when unknown or ambiguous */
    public String entrez(String id) {
        return unique(byEntrez, id);
    }

    /** @return the gene for a sequence name such as F13B10.1 */
    public String sequence(String name) {
        return unique(bySequence, name);
    }

    /** @return the gene for a public (locus) name such as tir-1 */
    public String publicName(String name) {
        return unique(byPublic, name);
    }

    /** @return the gene for a UniProt accession (isoform suffix removed) */
    public String uniprot(String acc) {
        if (acc == null) {
            return null;
        }
        int dash = acc.indexOf('-');
        return unique(byUniprot, dash > 0 ? acc.substring(0, dash) : acc);
    }

    /** @return number of genes in the table */
    public int size() {
        return genes.size();
    }
}
