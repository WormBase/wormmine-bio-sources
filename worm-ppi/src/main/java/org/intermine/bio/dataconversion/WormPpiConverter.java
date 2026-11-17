package org.intermine.bio.dataconversion;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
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
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.apache.log4j.Logger;
import org.intermine.dataconversion.ItemWriter;
import org.intermine.metadata.Model;
import org.intermine.objectstore.ObjectStoreException;
import org.intermine.xml.full.Item;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;

/**
 * Loads C. elegans physical (protein-protein) interactions from BioGRID (tab3 file) or IntAct (PSI-MI XML 2.5, one file
 * per directory entry) into the flat WormMine Interaction class (primaryIdentifier, interactionType, detectionMethod,
 * interactors, baitGenes, targetGenes, publications). The InterMine biogrid and psi converters cannot be used: they
 * write the core Interaction / InteractionDetail / InteractionExperiment classes, which this mine does not have.
 *
 * Genes are resolved to WBGene ids through a gene table (see WormGeneResolver), an interaction is skipped when either
 * participant does not resolve. Records that WormBase already holds are skipped: the exclude file lists
 * "WBGeneA|WBGeneB|PMID" (pair sorted, one per line); a record is dropped when its own pair and PMID are listed.
 * Properties: ppi.format (biogrid-tab3 or intact-psi25), ppi.genes, ppi.exclude (optional), ppi.source, ppi.dataset.
 * Each name is one word: the ConverterTask maps a property to its setter by splitting camel case at every capital,
 * a setter setPpiGeneIdFile would be looked up as ppi.gene.id.file.
 */
public class WormPpiConverter extends BioFileConverter
{
    private static final Logger LOG = Logger.getLogger(WormPpiConverter.class);
    private static final String FORMAT_BIOGRID = "biogrid-tab3";
    private static final String FORMAT_INTACT = "intact-psi25";
    private static final String WORM_TAXON = "6239";

    private String format;
    private String geneIdFile;
    private String excludeFile;
    private String doiPmidFile;
    // lower case DOI -> PMID (support/pubreact/intact_doi_pmid.py): the paper of an IntAct experiment that IntAct gives by DOI only
    private final Map<String, String> doiToPmid = new HashMap<String, String>();
    // lower case DOI -> title, for the DOIs without a PMID (the title is only given for a DOI that no WormBase paper has,
    // because two sources giving different titles to one Publication abort the integration)
    private final Map<String, String> doiTitles = new HashMap<String, String>();
    private String dataSourceName = "BioGRID";
    private String dataSetTitle = "BioGRID interactions";
    private WormGeneResolver resolver;
    private Set<String> exclude;
    private String dataSetRefId;
    private final Map<String, Item> geneItems = new HashMap<String, Item>();
    private final Map<String, Item> pubItems = new HashMap<String, Item>();
    private final Set<String> seenInteractions = new HashSet<String>();
    private final Map<String, Integer> stats = new TreeMap<String, Integer>();

    /**
     * @param writer the ItemWriter used to handle the resultant items
     * @param model the Model
     */
    public WormPpiConverter(ItemWriter writer, Model model) {
        super(writer, model);
    }

    /** @param format biogrid-tab3 or intact-psi25 */
    public void setPpiFormat(String format) {
        this.format = format;
    }

    /** @param geneIdFile gene table for WormGeneResolver */
    public void setPpiGenes(String geneIdFile) {
        this.geneIdFile = geneIdFile;
    }

    /** @param excludeFile lines WBGeneA|WBGeneB|PMID of records to skip, optional */
    public void setPpiExclude(String excludeFile) {
        this.excludeFile = excludeFile;
    }

    /**
     * @param file lines DOI, tab, PMID, tab, title (PMID or title may be empty): IntAct experiments whose paper is given by
     * DOI only get the PubMed id, or else the title; optional
     */
    public void setPpiDoiPmid(String file) {
        this.doiPmidFile = file;
    }

    /** @param name DataSource name */
    public void setPpiSource(String name) {
        this.dataSourceName = name;
    }

    /** @param title DataSet name */
    public void setPpiDataset(String title) {
        this.dataSetTitle = title;
    }

    /** the counters collected so far (read by the tests) */
    public Map<String, Integer> getStats() {
        return stats;
    }

    private void count(String key) {
        Integer n = stats.get(key);
        stats.put(key, n == null ? 1 : n + 1);
    }

    private void init() throws Exception {
        if (resolver != null) {
            return;
        }
        if (format == null || geneIdFile == null) {
            throw new IllegalArgumentException("ppi.format and ppi.genes must be set");
        }
        if (!FORMAT_BIOGRID.equals(format) && !FORMAT_INTACT.equals(format)) {
            throw new IllegalArgumentException("unknown ppi.format " + format);
        }
        resolver = new WormGeneResolver(new File(geneIdFile));
        exclude = new HashSet<String>();
        if (excludeFile != null) {
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(excludeFile),
                    StandardCharsets.UTF_8));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    if (!line.isEmpty()) {
                        exclude.add(line.trim());
                    }
                }
            } finally {
                r.close();
            }
        }
        if (doiPmidFile != null) {
            readDoiPmid();
        }
        dataSetRefId = getDataSet(dataSetTitle, getDataSource(dataSourceName));
        LOG.info("worm-ppi " + format + ": " + resolver.size() + " genes in the gene table, " + exclude.size()
                + " records excluded");
    }

    private void readDoiPmid() throws IOException {
        BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(doiPmidFile),
                StandardCharsets.UTF_8));
        try {
            String line;
            while ((line = r.readLine()) != null) {
                String[] f = line.split("\t");
                if (f.length >= 2 && f[1].trim().matches("\\d+")) {
                    doiToPmid.put(f[0].trim().toLowerCase(), f[1].trim());
                } else if (f.length >= 3 && !f[2].trim().isEmpty()) {
                    doiTitles.put(f[0].trim().toLowerCase(), f[2].trim());
                }
            }
        } finally {
            r.close();
        }
        LOG.info("worm-ppi: " + doiToPmid.size() + " DOI to PMID pairs and " + doiTitles.size() + " DOI titles read from "
                + doiPmidFile);
    }

    @Override
    public void process(Reader reader) throws Exception {
        init();
        if (FORMAT_BIOGRID.equals(format)) {
            processBiogrid(reader);
        } else {
            processIntact();
        }
    }

    // ---------------------------------------------------------------- BioGRID tab3

    private static String[] split(String line) {
        return line.split("\t", -1);
    }

    private void processBiogrid(Reader reader) throws Exception {
        BufferedReader in = new BufferedReader(reader);
        String line;
        while ((line = in.readLine()) != null) {
            if (line.isEmpty() || line.charAt(0) == '#') {
                continue;
            }
            String[] f = split(line);
            if (f.length < 18) {
                throw new RuntimeException("BioGRID tab3 line has " + f.length + " columns: " + line);
            }
            count("biogrid.rows");
            if (!"physical".equals(f[12])) {
                count("biogrid.skipped.notPhysical");
                continue;
            }
            if (!WORM_TAXON.equals(f[15]) || !WORM_TAXON.equals(f[16])) {
                count("biogrid.skipped.notWormWorm");
                continue;
            }
            String a = firstNonNull(resolver.entrez(f[1]), resolver.sequence(f[5]), resolver.publicName(f[7]));
            String b = firstNonNull(resolver.entrez(f[2]), resolver.sequence(f[6]), resolver.publicName(f[8]));
            if (a == null || b == null) {
                count("biogrid.skipped.unresolvedGene");
                continue;
            }
            String pmid = f[14].startsWith("PUBMED:") ? f[14].substring(7) : "";
            if (exclude.contains(key(a, b, pmid))) {
                count("biogrid.skipped.inWormBase");
                continue;
            }
            String id = "BioGRID:" + f[0];
            if (!seenInteractions.add(id)) {
                continue;
            }
            Item ia = createItem("Interaction");
            ia.setAttribute("primaryIdentifier", id);
            ia.setAttribute("bioGridId", f[0]);
            ia.setAttribute("interactionType", "Physical");
            ia.setAttribute("interactionSubtype", "Protein-RNA".equals(f[11]) ? "ProteinRNA" : "ProteinProtein");
            ia.setAttribute("detectionMethod", f[11]);
            if (f[17].toLowerCase().startsWith("high")) {
                ia.setAttribute("throughput", "High throughput");
            } else if (f[17].toLowerCase().startsWith("low")) {
                ia.setAttribute("throughput", "Low throughput");
            }
            addInteractors(ia, a, b);
            if (isDirectional(f[11])) {
                ia.addToCollection("baitGenes", gene(a));
                ia.addToCollection("targetGenes", gene(b));
            }
            addPublication(ia, pmid);
            ia.addToCollection("dataSets", dataSetRefId);
            store(ia);
            count("biogrid.interactions");
        }
    }

    /** systems in which BioGRID interactor A is the bait and B the hit */
    private static boolean isDirectional(String system) {
        return system.startsWith("Affinity Capture") || "Two-hybrid".equals(system)
                || "Proximity Label-MS".equals(system);
    }

    // ---------------------------------------------------------------- IntAct PSI-MI 2.5

    private void processIntact() throws Exception {
        File current = getCurrentFile();
        if (current == null) {
            throw new IllegalStateException("current file not set");
        }
        if (current.getName().contains("negative")) {
            count("intact.files.negativeSkipped");
            return;
        }
        InputStream in = new BufferedInputStream(new FileInputStream(current), 1 << 16);
        if (current.getName().endsWith(".gz")) {
            in = new GZIPInputStream(in, 1 << 16);
        }
        try {
            parseIntact(in);
        } finally {
            in.close();
        }
    }

    void parseIntact(InputStream in) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        dbf.setValidating(false);
        dbf.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        DocumentBuilder db = dbf.newDocumentBuilder();
        Document doc = db.parse(new InputSource(in));
        for (Element entry : children(doc.getDocumentElement(), "entry")) {
            Map<String, String[]> experiments = new HashMap<String, String[]>();   // id -> {pmid, method}
            for (Element exp : descendants(entry, "experimentDescription")) {
                experiments.put(exp.getAttribute("id"), new String[] {publication(exp), experimentMethod(exp)});
            }
            Map<String, String[]> interactors = new HashMap<String, String[]>();   // id -> {wbgene or null, type, taxon}
            for (Element e : descendants(entry, "interactor")) {
                if (e.getParentNode() != null && "interactorList".equals(e.getParentNode().getLocalName())) {
                    interactors.put(e.getAttribute("id"), interactor(e));
                }
            }
            for (Element ia : descendants(entry, "interaction")) {
                intactInteraction(ia, experiments, interactors);
            }
        }
    }

    private String[] interactor(Element e) {
        Element org = child(e, "organism");
        String taxon = org == null ? "" : org.getAttribute("ncbiTaxId");
        Element type = child(child(child(e, "interactorType"), "names"), "shortLabel");
        String typeLabel = type == null ? "" : type.getTextContent().trim();
        String gene = null;
        if (WORM_TAXON.equals(taxon) && "protein".equals(typeLabel)) {
            Element xref = child(e, "xref");
            List<Element> refs = new ArrayList<Element>();
            if (child(xref, "primaryRef") != null) {
                refs.add(child(xref, "primaryRef"));
            }
            refs.addAll(children(xref, "secondaryRef"));
            for (Element r : refs) {                       // WormBase id first, then UniProt
                if ("wormbase".equals(r.getAttribute("db"))) {
                    gene = resolver.wbGene(r.getAttribute("id"));
                    if (gene != null) {
                        break;
                    }
                }
            }
            for (int i = 0; gene == null && i < refs.size(); i++) {
                if ("uniprotkb".equals(refs.get(i).getAttribute("db"))) {
                    gene = resolver.uniprot(refs.get(i).getAttribute("id"));
                }
            }
            if (gene == null) {
                Element names = child(e, "names");
                for (Element al : children(names, "alias")) {
                    String t = al.getAttribute("type");
                    if ("orf name".equals(t)) {
                        gene = resolver.sequence(al.getTextContent().trim());
                    } else if ("gene name".equals(t)) {
                        gene = resolver.publicName(al.getTextContent().trim());
                    }
                    if (gene != null) {
                        break;
                    }
                }
            }
        }
        count(WORM_TAXON.equals(taxon) && "protein".equals(typeLabel)
                ? (gene == null ? "intact.interactors.wormProteinUnresolved" : "intact.interactors.wormProteinResolved")
                : "intact.interactors.notWormProtein");
        return new String[] {gene, typeLabel, taxon};
    }

    /**
     * experimentPublication, with a DOI-only paper turned into its PubMed id when the DOI to PMID file has the DOI.
     */
    private String publication(Element exp) {
        String pub = experimentPublication(exp);
        if (!pub.startsWith("doi:")) {
            return pub;
        }
        String doi = pub.substring(4);
        String pmid = doiToPmid.get(doi);
        if (pmid != null) {
            count("intact.publication.doiResolvedToPmid");
            return pmid;
        }
        count("intact.publication.doiOnly");
        return pub;
    }

    /**
     * The publication of an experiment: a PubMed id (digits), or "doi:" and a DOI, or "" when it has neither.
     * IntAct uses ids such as "unassigned1274" for experiments whose paper has no PubMed id in the bibref primaryRef, so
     * the next sources are tried in this order: a PubMed secondaryRef of the bibref, a PubMed xref of the experiment that
     * is the primary-reference (not "see-also", which is another paper), a DOI of the bibref, a DOI xref of the experiment
     * that is the primary-reference.
     */
    static String experimentPublication(Element exp) {
        Element bibXref = child(child(exp, "bibref"), "xref");
        List<Element> bib = refs(bibXref, false);
        List<Element> own = refs(child(exp, "xref"), true);
        for (List<Element> refs : java.util.Arrays.asList(bib, own)) {
            for (Element r : refs) {
                if ("pubmed".equals(r.getAttribute("db")) && r.getAttribute("id").matches("\\d+")) {
                    return r.getAttribute("id");
                }
            }
        }
        for (List<Element> refs : java.util.Arrays.asList(bib, own)) {
            for (Element r : refs) {
                if ("doi".equals(r.getAttribute("db"))) {
                    String doi = r.getAttribute("id").trim().replaceFirst("(?i)^doi:", "");
                    if (doi.startsWith("10.")) {
                        return "doi:" + doi.toLowerCase();
                    }
                }
            }
        }
        return "";
    }

    // primaryRef and secondaryRefs of an xref element; primaryOnly keeps the references typed primary-reference
    private static List<Element> refs(Element xref, boolean primaryOnly) {
        List<Element> out = new ArrayList<Element>();
        if (xref == null) {
            return out;
        }
        List<Element> all = new ArrayList<Element>();
        if (child(xref, "primaryRef") != null) {
            all.add(child(xref, "primaryRef"));
        }
        all.addAll(children(xref, "secondaryRef"));
        for (Element r : all) {
            if (!primaryOnly || "primary-reference".equals(r.getAttribute("refType"))) {
                out.add(r);
            }
        }
        return out;
    }

    private static String experimentMethod(Element exp) {
        Element l = child(child(child(exp, "interactionDetectionMethod"), "names"), "shortLabel");
        return l == null ? "" : l.getTextContent().trim();
    }

    private void intactInteraction(Element ia, Map<String, String[]> experiments, Map<String, String[]> interactors)
        throws ObjectStoreException {
        count("intact.interactions");
        Element neg = child(ia, "negative");
        if (neg != null && "true".equalsIgnoreCase(neg.getTextContent().trim())) {
            count("intact.skipped.negative");
            return;
        }
        // the IntAct id is the primaryRef, or a secondaryRef when the primary one is another database (pdbe, mint)
        String id = null;
        Element xref = child(ia, "xref");
        List<Element> idRefs = new ArrayList<Element>(children(xref, "secondaryRef"));
        if (child(xref, "primaryRef") != null) {
            idRefs.add(0, child(xref, "primaryRef"));
        }
        for (Element r : idRefs) {
            if ("intact".equals(r.getAttribute("db"))) {
                id = r.getAttribute("id");
                break;
            }
        }
        if (id == null) {
            count("intact.skipped.noId");
            return;
        }
        String pmid = "", method = "";
        Element expList = child(ia, "experimentList");
        if (expList != null) {
            for (Element ref : children(expList, "experimentRef")) {
                String[] e = experiments.get(ref.getTextContent().trim());
                if (e != null) {
                    pmid = e[0];
                    method = e[1];
                    break;
                }
            }
            for (Element exp : children(expList, "experimentDescription")) {
                pmid = publication(exp);
                method = experimentMethod(exp);
                break;
            }
        }
        List<String> genes = new ArrayList<String>();   // WBGene per participant, null when not a resolved worm protein
        List<Boolean> bait = new ArrayList<Boolean>();
        Element plist = child(ia, "participantList");
        for (Element p : children(plist, "participant")) {
            String[] i = null;
            Element ref = child(p, "interactorRef");
            if (ref != null) {
                i = interactors.get(ref.getTextContent().trim());
            } else if (child(p, "interactor") != null) {
                i = interactor(child(p, "interactor"));
            }
            genes.add(i == null ? null : i[0]);
            boolean isBait = false;
            Element rl = child(p, "experimentalRoleList");
            for (Element r : children(rl, "experimentalRole")) {
                Element l = child(child(r, "names"), "shortLabel");
                if (l != null && "bait".equals(l.getTextContent().trim())) {
                    isBait = true;
                }
            }
            bait.add(isBait);
        }
        Element itype = child(child(child(ia, "interactionType"), "names"), "shortLabel");
        String typeLabel = itype == null ? "" : itype.getTextContent().trim();
        if (genes.size() == 1 && genes.get(0) != null) {
            // one participant listed once and not flagged intramolecular: a homodimer
            Element intra = child(ia, "intraMolecular");
            if (intra == null || "true".equalsIgnoreCase(intra.getTextContent().trim())) {
                count("intact.skipped.singleParticipant");
                return;
            }
            writeIntact(id, genes.get(0), genes.get(0), true, pmid, method, typeLabel, "ProteinProtein");
            return;
        }
        if (genes.size() < 2) {
            count("intact.skipped.fewerThanTwoParticipants");
            return;
        }
        if (genes.contains(null)) {
            count("intact.skipped.participantNotResolvedWormProtein");
            return;
        }
        if (genes.size() == 2) {
            boolean a = bait.get(0);
            boolean b = bait.get(1);
            // bait first when exactly one participant is the bait
            if (!a && b) {
                writeIntact(id, genes.get(1), genes.get(0), true, pmid, method, typeLabel, "ProteinProtein");
            } else {
                writeIntact(id, genes.get(0), genes.get(1), a != b, pmid, method, typeLabel, "ProteinProtein");
            }
            return;
        }
        // more than two participants: spoke expansion from the baits, ids get a suffix per pair
        Set<String> seenPair = new HashSet<String>();
        int n = 0;
        for (int i = 0; i < genes.size(); i++) {
            if (!bait.get(i)) {
                continue;
            }
            for (int j = 0; j < genes.size(); j++) {
                if (i == j || bait.get(j)) {
                    continue;
                }
                if (seenPair.add(genes.get(i) + "|" + genes.get(j))) {
                    n++;
                    writeIntact(id + "-" + n, genes.get(i), genes.get(j), true, pmid, method, typeLabel,
                            "ProteinProtein");
                }
            }
        }
        if (n == 0) {
            count("intact.skipped.multiParticipantNoBait");
        } else {
            count("intact.multiParticipantExpanded");
        }
    }

    private void writeIntact(String id, String a, String b, boolean directional, String pmid, String method,
            String typeLabel, String subtype) throws ObjectStoreException {
        if (exclude.contains(key(a, b, pmid))) {
            count("intact.skipped.inWormBaseOrBioGRID");
            return;
        }
        if (!seenInteractions.add(id)) {
            return;
        }
        Item ia = createItem("Interaction");
        ia.setAttribute("primaryIdentifier", id);
        ia.setAttribute("interactionType", "Physical");
        ia.setAttribute("interactionSubtype", subtype);
        if (!method.isEmpty()) {
            ia.setAttribute("detectionMethod", method);
        }
        if (!typeLabel.isEmpty()) {
            ia.setAttribute("detectionMethodDetail", typeLabel);
        }
        addInteractors(ia, a, b);
        if (directional) {
            ia.addToCollection("baitGenes", gene(a));
            ia.addToCollection("targetGenes", gene(b));
        }
        addPublication(ia, pmid);
        ia.addToCollection("dataSets", dataSetRefId);
        store(ia);
        count("intact.interactions.loaded");
    }

    // ---------------------------------------------------------------- shared

    private void addInteractors(Item ia, String a, String b) throws ObjectStoreException {
        ia.addToCollection("interactors", gene(a));
        if (!a.equals(b)) {
            ia.addToCollection("interactors", gene(b));
        }
    }

    private void addPublication(Item ia, String pmid) throws ObjectStoreException {
        if (pmid == null || pmid.isEmpty()) {
            return;
        }
        Item pub = pubItems.get(pmid);
        if (pub == null) {
            pub = createItem("Publication");
            if (pmid.startsWith("doi:")) {
                // an experiment whose paper IntAct gives by DOI only; merges with a paper of the same DOI
                pub.setAttribute("doi", pmid.substring(4));
                String title = doiTitles.get(pmid.substring(4));
                if (title != null) {
                    pub.setAttribute("title", title);
                }
            } else {
                pub.setAttribute("pubMedId", pmid);
            }
            pubItems.put(pmid, pub);
        }
        ia.addToCollection("publications", pub);
    }

    private Item gene(String wbGene) throws ObjectStoreException {
        Item g = geneItems.get(wbGene);
        if (g == null) {
            g = createItem("Gene");
            g.setAttribute("primaryIdentifier", wbGene);
            g.setReference("organism", getOrganism(WORM_TAXON));
            geneItems.put(wbGene, g);
        }
        return g;
    }

    /** exclude-file key of a record, gene pair sorted */
    static String key(String a, String b, String pmid) {
        return (a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a) + "|" + pmid;
    }

    private static String firstNonNull(String... v) {
        for (String s : v) {
            if (s != null) {
                return s;
            }
        }
        return null;
    }

    @Override
    public void close() throws ObjectStoreException {
        for (Item item : geneItems.values()) {
            store(item);
        }
        for (Item item : pubItems.values()) {
            store(item);
        }
        LOG.info("worm-ppi " + format + " counters: " + stats);
    }

    // ---------------------------------------------------------------- DOM helpers

    private static Element child(Node parent, String name) {
        if (parent == null) {
            return null;
        }
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element && name.equals(n.getLocalName())) {
                return (Element) n;
            }
        }
        return null;
    }

    private static List<Element> children(Node parent, String name) {
        List<Element> out = new ArrayList<Element>();
        if (parent == null) {
            return out;
        }
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element && name.equals(n.getLocalName())) {
                out.add((Element) n);
            }
        }
        return out;
    }

    /** all descendants with this local name in document order; the live NodeList is quadratic on large files */
    private static List<Element> descendants(Element root, String name) {
        List<Element> out = new ArrayList<Element>();
        collect(root, name, out);
        return out;
    }

    private static void collect(Node parent, String name, List<Element> out) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element) {
                if (name.equals(n.getLocalName())) {
                    out.add((Element) n);
                }
                collect(n, name, out);
            }
        }
    }
}
