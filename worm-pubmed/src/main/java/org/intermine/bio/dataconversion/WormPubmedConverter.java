package org.intermine.bio.dataconversion;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;

import org.apache.log4j.Logger;
import org.intermine.dataconversion.ItemWriter;
import org.intermine.metadata.Model;
import org.intermine.objectstore.ObjectStoreException;
import org.intermine.xml.full.Item;

/**
 * Loads PubMed records fetched earlier with efetch (rettype=abstract, retmode=xml; files may be gzipped, several
 * PubmedArticleSet files in one directory) as Publication items that carry the PubMed id as their key. The items
 * merge into the Publications that the WormBase Paper source created from the same PMID.
 *
 * Fill-only: the object store integration cannot do this by itself. A source that has a priority entry for a field
 * wins even with a null value (the data tracker records every field of a stored item as set by its source), and
 * without a priority entry two different non-null values abort the load ("Conflicting values for field"). So the
 * converter reads the list of fields that the WormBase paper already has (pubmed.wormbaseFieldsFile, made by
 * prep/wb_paper_fields.py) and leaves those fields out of the PubMed item. What is left is the abstract, the MeSH
 * headings, the issue (not in the WormBase mapping) and whatever bibliographic field a paper lacks.
 *
 * Authors: Publication.authors is a collection and collections are merged as a union, so PubMed authors on a paper that
 * already has WormBase authors would add a second Author for every spelling difference. pubmed.loadAuthors is
 * "missing" (default: only for papers whose WormBase record has no authors), "true" (always) or "false".
 *
 * Unlike EntrezPublicationsRetriever this converter does not query the object store and does not select only
 * publications with a missing title, year or first author, so the abstract and MeSH headings are loaded for every PMID in
 * the cache.
 */
public class WormPubmedConverter extends BioFileConverter
{
    private static final Logger LOG = Logger.getLogger(WormPubmedConverter.class);
    // same limit as EntrezPublicationsRetriever (index size on Publication.abstractText)
    private static final int MAX_ABSTRACT = 2712;
    private String loadAuthors = "missing";
    private String wormbaseFieldsFile;
    private Map<String, Set<String>> wormbaseFields;
    private final Map<String, Item> meshTerms = new HashMap<String, Item>();
    private final Map<String, Item> authors = new HashMap<String, Item>();
    private final Map<String, Boolean> seen = new HashMap<String, Boolean>();
    private int records, duplicates, withAbstract, withMesh, withDoi, noPmid, withAuthors, skippedWormbase;

    /**
     * @param writer the ItemWriter used to handle the resultant items
     * @param model the Model
     */
    public WormPubmedConverter(ItemWriter writer, Model model) {
        super(writer, model, "NCBI PubMed", "PubMed publication records",
                "https://www.nlm.nih.gov/databases/download/terms_and_conditions.html");
    }

    /** @param loadAuthors "missing" (default), "true" or "false": when to create Author items from PubMed */
    public void setPubmedLoadAuthors(String loadAuthors) {
        if (!"missing".equals(loadAuthors) && !"true".equals(loadAuthors) && !"false".equals(loadAuthors)) {
            throw new IllegalArgumentException("pubmed.loadAuthors must be missing, true or false: " + loadAuthors);
        }
        this.loadAuthors = loadAuthors;
    }

    /**
     * @param file tab separated "PMID, comma separated fields the WormBase paper has" (title, journal, volume, issue,
     *        pages, year, month, doi, firstAuthor, authors); PubMed values for those fields are not loaded
     */
    public void setPubmedWormbaseFieldsFile(String file) {
        this.wormbaseFieldsFile = file;
    }

    private void loadWormbaseFields() throws Exception {
        wormbaseFields = new HashMap<String, Set<String>>();
        if (wormbaseFieldsFile == null) {
            return;
        }
        BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(wormbaseFieldsFile),
                StandardCharsets.UTF_8));
        try {
            String line;
            while ((line = r.readLine()) != null) {
                String[] f = line.split("\t", -1);
                if (f.length < 2 || f[0].isEmpty()) {
                    continue;
                }
                Set<String> fields = new HashSet<String>();
                for (String n : f[1].split(",")) {
                    if (!n.isEmpty()) {
                        fields.add(n);
                    }
                }
                wormbaseFields.put(f[0], fields);
            }
        } finally {
            r.close();
        }
    }

    private boolean wormbaseHas(String pmid, String field) {
        if (wormbaseFieldsFile == null) {
            // nothing known about the WormBase papers: authors are never added by guess, other fields are not skipped
            return "authors".equals(field);
        }
        Set<String> f = wormbaseFields.get(pmid);
        return f != null && f.contains(field);
    }

    @Override
    public void process(Reader reader) throws Exception {
        if (wormbaseFields == null) {
            loadWormbaseFields();
        }
        File current = getCurrentFile();
        InputStream in;
        if (current != null) {
            in = new BufferedInputStream(new FileInputStream(current), 1 << 16);
            if (current.getName().endsWith(".gz")) {
                in = new GZIPInputStream(in, 1 << 16);
            }
        } else {
            throw new IllegalStateException("current file not set");
        }
        try {
            parse(in);
        } finally {
            in.close();
        }
    }

    /** parse one PubmedArticleSet stream */
    void parse(InputStream in) throws Exception {
        XMLInputFactory f = XMLInputFactory.newInstance();
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        f.setProperty(XMLInputFactory.IS_COALESCING, true);
        XMLStreamReader r = f.createXMLStreamReader(in, "UTF-8");
        while (r.hasNext()) {
            if (r.next() == XMLStreamConstants.START_ELEMENT && "PubmedArticle".equals(r.getLocalName())) {
                readArticle(r);
            }
        }
        r.close();
    }

    /** read one PubmedArticle element, the reader is left on its end tag */
    private void readArticle(XMLStreamReader r) throws Exception {
        List<String> path = new ArrayList<String>();
        path.add("PubmedArticle");
        String pmid = null, title = null, journal = null, volume = null, issue = null, pages = null;
        String year = null, month = null, medlineDate = null, doi = null, eloc = null;
        StringBuilder abs = new StringBuilder();
        List<String> mesh = new ArrayList<String>();
        List<String> authorNames = new ArrayList<String>();
        String last = null, initials = null, collective = null;
        while (r.hasNext()) {
            int ev = r.next();
            if (ev == XMLStreamConstants.START_ELEMENT) {
                String n = r.getLocalName();
                String p = join(path);
                if ("PMID".equals(n) && "PubmedArticle/MedlineCitation".equals(p) && pmid == null) {
                    pmid = r.getElementText().trim();
                    continue;
                }
                path.add(n);
                p = join(path);
                if ("PubmedArticle/MedlineCitation/Article/ArticleTitle".equals(p)) {
                    title = text(r); path.remove(path.size() - 1);
                } else if ("PubmedArticle/MedlineCitation/Article/Journal/Title".equals(p)) {
                    journal = text(r); path.remove(path.size() - 1);
                } else if ("PubmedArticle/MedlineCitation/Article/Journal/JournalIssue/Volume".equals(p)) {
                    volume = text(r); path.remove(path.size() - 1);
                } else if ("PubmedArticle/MedlineCitation/Article/Journal/JournalIssue/Issue".equals(p)) {
                    issue = text(r); path.remove(path.size() - 1);
                } else if ("PubmedArticle/MedlineCitation/Article/Journal/JournalIssue/PubDate/Year".equals(p)) {
                    year = text(r); path.remove(path.size() - 1);
                } else if ("PubmedArticle/MedlineCitation/Article/Journal/JournalIssue/PubDate/Month".equals(p)) {
                    month = text(r); path.remove(path.size() - 1);
                } else if ("PubmedArticle/MedlineCitation/Article/Journal/JournalIssue/PubDate/MedlineDate".equals(p)) {
                    medlineDate = text(r); path.remove(path.size() - 1);
                } else if ("PubmedArticle/MedlineCitation/Article/Pagination/MedlinePgn".equals(p)) {
                    pages = text(r); path.remove(path.size() - 1);
                } else if ("PubmedArticle/MedlineCitation/Article/Abstract/AbstractText".equals(p)) {
                    String t = text(r); path.remove(path.size() - 1);
                    if (!t.isEmpty()) {
                        if (abs.length() > 0) {
                            abs.append(' ');
                        }
                        abs.append(t);
                    }
                } else if ("PubmedArticle/MedlineCitation/Article/ELocationID".equals(p)) {
                    String type = r.getAttributeValue(null, "EIdType");
                    String t = text(r); path.remove(path.size() - 1);
                    if ("doi".equals(type) && eloc == null) {
                        eloc = t;
                    }
                } else if ("PubmedArticle/MedlineCitation/MeshHeadingList/MeshHeading/DescriptorName".equals(p)) {
                    String t = text(r); path.remove(path.size() - 1);
                    if (!t.isEmpty()) {
                        mesh.add(t);
                    }
                } else if ("PubmedArticle/PubmedData/ArticleIdList/ArticleId".equals(p)) {
                    String type = r.getAttributeValue(null, "IdType");
                    String t = text(r); path.remove(path.size() - 1);
                    if ("doi".equals(type) && doi == null) {
                        doi = t;
                    }
                } else if ("PubmedArticle/MedlineCitation/Article/AuthorList/Author/LastName".equals(p)) {
                    last = text(r); path.remove(path.size() - 1);
                } else if ("PubmedArticle/MedlineCitation/Article/AuthorList/Author/Initials".equals(p)) {
                    initials = text(r); path.remove(path.size() - 1);
                } else if ("PubmedArticle/MedlineCitation/Article/AuthorList/Author/CollectiveName".equals(p)) {
                    collective = text(r); path.remove(path.size() - 1);
                }
            } else if (ev == XMLStreamConstants.END_ELEMENT) {
                String n = r.getLocalName();
                if (path.size() == 1) {
                    break; // end of PubmedArticle
                }
                if ("Author".equals(n) && "PubmedArticle/MedlineCitation/Article/AuthorList/Author".equals(join(path))) {
                    String name = collective != null && !collective.isEmpty() ? collective
                            : (last == null ? null : (initials == null || initials.isEmpty() ? last : last + " " + initials));
                    if (name != null) {
                        authorNames.add(name);
                    }
                    last = null; initials = null; collective = null;
                }
                path.remove(path.size() - 1);
            }
        }
        if (pmid == null || pmid.isEmpty()) {
            noPmid++;
            return;
        }
        if (seen.containsKey(pmid)) {
            duplicates++;
            return;
        }
        seen.put(pmid, Boolean.TRUE);
        records++;
        if (year == null && medlineDate != null && medlineDate.length() >= 4
                && medlineDate.substring(0, 4).matches("\\d{4}")) {
            year = medlineDate.substring(0, 4);
        }
        if (doi == null) {
            doi = eloc;
        }
        Item pub = createItem("Publication");
        pub.setAttribute("pubMedId", pmid);
        setUnlessWormbase(pub, pmid, "title", title);
        setUnlessWormbase(pub, pmid, "journal", journal);
        setUnlessWormbase(pub, pmid, "volume", volume);
        setUnlessWormbase(pub, pmid, "issue", issue);
        setUnlessWormbase(pub, pmid, "pages", pages);
        setUnlessWormbase(pub, pmid, "year", year);
        setUnlessWormbase(pub, pmid, "month", month);
        setUnlessWormbase(pub, pmid, "doi", doi);
        if (abs.length() > 0) {
            withAbstract++;
            String a = abs.toString();
            if (a.length() > MAX_ABSTRACT) {
                a = a.substring(0, MAX_ABSTRACT - 3) + "...";
            }
            pub.setAttribute("abstractText", a);
        }
        if (doi != null && !doi.isEmpty()) {
            withDoi++;
        }
        if (!mesh.isEmpty()) {
            withMesh++;
            for (String m : mesh) {
                Item term = meshTerms.get(m);
                if (term == null) {
                    term = createItem("MeshTerm");
                    term.setAttribute("name", m);
                    meshTerms.put(m, term);
                }
                pub.addToCollection("meshTerms", term);
            }
        }
        if (!authorNames.isEmpty()) {
            setUnlessWormbase(pub, pmid, "firstAuthor", authorNames.get(0));
            if ("true".equals(loadAuthors) || ("missing".equals(loadAuthors) && !wormbaseHas(pmid, "authors"))) {
                withAuthors++;
                for (String a : authorNames) {
                    Item au = authors.get(a);
                    if (au == null) {
                        au = createItem("Author");
                        au.setAttribute("name", a);
                        authors.put(a, au);
                    }
                    pub.addToCollection("authors", au);
                }
            }
        }
        store(pub);
    }

    private void setUnlessWormbase(Item item, String pmid, String name, String value) {
        if (value == null || value.trim().isEmpty()) {
            return;
        }
        if (wormbaseHas(pmid, name)) {
            skippedWormbase++;
            return;
        }
        item.setAttribute(name, value.trim());
    }

    private static String join(List<String> path) {
        StringBuilder sb = new StringBuilder();
        for (String s : path) {
            if (sb.length() > 0) {
                sb.append('/');
            }
            sb.append(s);
        }
        return sb.toString();
    }

    /** all text below the current element (inline markup such as i, sup, sub is dropped), reader left on its end tag */
    private static String text(XMLStreamReader r) throws Exception {
        StringBuilder sb = new StringBuilder();
        int depth = 1;
        while (depth > 0 && r.hasNext()) {
            int ev = r.next();
            if (ev == XMLStreamConstants.START_ELEMENT) {
                depth++;
            } else if (ev == XMLStreamConstants.END_ELEMENT) {
                depth--;
            } else if (ev == XMLStreamConstants.CHARACTERS || ev == XMLStreamConstants.CDATA) {
                sb.append(r.getText());
            }
        }
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    @Override
    public void close() throws ObjectStoreException {
        for (Item item : meshTerms.values()) {
            store(item);
        }
        for (Item item : authors.values()) {
            store(item);
        }
        LOG.info("worm-pubmed: " + records + " publications, " + duplicates + " duplicate records skipped, " + noPmid
                + " without PMID, " + withAbstract + " with abstract, " + withMesh + " with MeSH, " + withDoi
                + " with DOI, " + meshTerms.size() + " MeSH terms, " + withAuthors + " publications given PubMed authors ("
                + authors.size() + " Author items), " + skippedWormbase + " field values left out because the WormBase paper has them");
    }
}
