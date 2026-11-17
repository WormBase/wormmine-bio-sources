package org.intermine.bio.dataconversion;

/*
 * Copyright (C) 2002-2021 FlyMine
 *
 * This code may be freely distributed and modified under the
 * terms of the GNU Lesser General Public Licence.  This should
 * be distributed with the code.  See the LICENSE file for more
 * information or http://www.gnu.org/copyleft/lesser.html.
 *
 */


import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

import org.apache.commons.collections.keyvalue.MultiKey;
import org.apache.commons.lang.StringUtils;
import org.apache.log4j.Logger;
import org.apache.tools.ant.BuildException;
import org.intermine.dataconversion.ItemWriter;
import org.intermine.metadata.ConstraintOp;
import org.intermine.metadata.Model;
import org.intermine.model.bio.Organism;
import org.intermine.model.bio.Protein;
import org.intermine.objectstore.ObjectStore;
import org.intermine.objectstore.ObjectStoreException;
import org.intermine.objectstore.ObjectStoreFactory;
import org.intermine.objectstore.query.BagConstraint;
import org.intermine.objectstore.query.ConstraintSet;
import org.intermine.objectstore.query.ContainsConstraint;
import org.intermine.objectstore.query.Query;
import org.intermine.objectstore.query.QueryClass;
import org.intermine.objectstore.query.QueryField;
import org.intermine.objectstore.query.QueryObjectReference;
import org.intermine.objectstore.query.Results;
import org.intermine.objectstore.query.ResultsRow;
import org.intermine.util.FormattedTextParser;
import org.intermine.xml.full.Item;

/**
 * Parses the protein domain assignments and protein domain locations of protein2ipr.dat from
 * InterPro (ftp://ftp.ebi.ac.uk/pub/databases/interpro/current_release/protein2ipr.dat.gz). Based
 * on the protein2ipr source of InterMine 5.0.6 (author chenyian), with these changes for WormMine:
 * <ul>
 * <li>Protein.primaryAccession is not unique in WormMine (several WormBase isoforms carry the
 * accession of one UniProt entry), and the region coordinates are positions in the UniProt canonical
 * sequence. Regions with start and end are therefore attached only to the Protein objects (keyed on
 * primaryIdentifier) with isUniprotCanonical = true, i.e. the WormBase protein whose sequence is the
 * UniProt canonical one (set by uniprot-worm). The other proteins that carry the accession get the
 * ProteinDomain link without coordinates: one region without start and end per signature. The
 * accession to protein map comes from the Protein objects already loaded (organisms of
 * protein2ipr.organisms), or from the tab separated file given as proteinFile (accession,
 * primaryIdentifier, optional third column canonical = true or false, default true).</li>
 * <li>the file may be gzipped, and may be a subset of protein2ipr.dat (the lines for other
 * accessions are skipped anyway)</li>
 * <li>signature identifiers of databases that are not known (new InterPro member databases such as
 * NCBIfam) do not stop the build.</li>
 * </ul>
 * The proteins must be loaded first (uniprot-worm and the wormbase-acedb protein source); the
 * ProteinDomain objects of the interpro source merge with the ones created here.
 */
public class Protein2iprWormConverter extends BioFileConverter
{

    private static final Logger LOG = Logger.getLogger(Protein2iprWormConverter.class);
    private static final String DATASET_TITLE = "InterPro data set";
    private static final String DATA_SOURCE_NAME = "InterPro";

    private Collection<String> taxonIds = new ArrayList<String>();

    // accession -> primaryIdentifiers of the proteins that carry it
    private Map<String, List<String>> accessionToProteins = new HashMap<String, List<String>>();
    // primaryIdentifiers of the proteins with the UniProt canonical sequence
    private Set<String> canonicalProteins = new HashSet<String>();
    // protein|signature of the regions without coordinates already stored
    private Set<String> positionless = new HashSet<String>();
    private String proteinFile = null;
    private int unknownDatabase = 0;
    private Set<MultiKey> xrefs = new HashSet<MultiKey>();
    private Map<String, String> proteinMap = new HashMap<String, String>();
    private Map<String, String> proteinDomainMap = new HashMap<String, String>();

    /**
     * @param taxonIds set valid taxonIds to process
     */
    public void setProtein2iprOrganisms(String taxonIds) {
        String[] taxonStringIds = StringUtils.split(taxonIds, " ");
        for (String string : taxonStringIds) {
            this.taxonIds.add(string);
        }
        LOG.info("Setting list of organisms to " + this.taxonIds);
    }

    /**
     * Set the ObjectStore alias.
     * @param osAlias The ObjectStore alias
     */
    /**
     * @param proteinFile tab separated file of primaryAccession and primaryIdentifier, used instead
     * of the proteins found in the object store
     */
    public void setProteinFile(String proteinFile) {
        this.proteinFile = proteinFile;
    }

    public void setOsAlias(String osAlias) {
        this.osAlias = osAlias;
    }

    /**
     * Constructor
     *
     * @param writer
     *            the ItemWriter used to handle the resultant items
     * @param model
     *            the Model
     */
    public Protein2iprWormConverter(ItemWriter writer, Model model) {
        super(writer, model, DATA_SOURCE_NAME, DATASET_TITLE);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void process(Reader fileReader) throws Exception {
        // FileConverterTask hands over a FileReader in the platform charset; a gzipped file is
        // opened again through GZIPInputStream, as UTF-8.
        Reader reader = fileReader;
        File current = getCurrentFile();
        if (current != null && current.getName().endsWith(".gz")) {
            reader = new BufferedReader(new InputStreamReader(
                    new GZIPInputStream(new FileInputStream(current), 1 << 16), "UTF-8"), 1 << 16);
        }
        try {
            processLines(reader);
        } finally {
            if (reader != fileReader) {
                reader.close();
            }
        }
    }

    private void processLines(Reader reader) throws Exception {

        if (proteinFile != null) {
            readProteinFile();
        } else if (osAlias == null) {
            throw new BuildException("osAlias attribute is not set");
        } else {
            getProteinIds();
            // uniprot-worm sets isUniprotCanonical; none true means it ran without its canonical.file
            if (canonicalProteins.isEmpty()) {
                throw new BuildException("no loaded Protein has isUniprotCanonical = true among "
                        + accessionToProteins.size() + " accessions; uniprot-worm must run first"
                        + " with its canonical.file");
            }
        }
        LOG.info("Canonical proteins (isUniprotCanonical) found in the object store: "
                + canonicalProteins.size());
        LOG.info("Found " + accessionToProteins.size() + " protein accessions.");

        Iterator<String[]> iterator = FormattedTextParser.parseTabDelimitedReader(reader);
        int count = 0;
        int withoutCoordinates = 0;
        int skipped = 0;
        while (iterator.hasNext()) {
            String[] cols = iterator.next();
            if (accessionToProteins.containsKey(cols[0])) {

                String proteinAccession = cols[0];
                String interproIdentifier = cols[1];
                String proteinDomainIdentifier = cols[3];
                String start = cols[4];
                String end = cols[5];

                String proteinDomainRefId = getProteinDomain(interproIdentifier);
                String database = getSource(proteinDomainIdentifier);
                for (String proteinIdentifier : accessionToProteins.get(proteinAccession)) {
                    boolean canonical = canonicalProteins.contains(proteinIdentifier);
                    if (!canonical && !positionless.add(proteinIdentifier + "|"
                            + proteinDomainIdentifier)) {
                        continue;
                    }
                    Item proteinDomainRegion = createItem("ProteinDomainRegion");
                    proteinDomainRegion.setAttribute("identifier", proteinDomainIdentifier);
                    if (database != null) {
                        proteinDomainRegion.setAttribute("database", database);
                    }
                    // coordinates are positions in the UniProt canonical sequence only
                    if (canonical) {
                        proteinDomainRegion.setAttribute("start", start);
                        proteinDomainRegion.setAttribute("end", end);
                        count++;
                    } else {
                        withoutCoordinates++;
                    }
                    proteinDomainRegion.setReference("protein", getProtein(proteinIdentifier));
                    proteinDomainRegion.setReference("proteinDomain", proteinDomainRefId);
                    store(proteinDomainRegion);
                }
            } else {
                skipped++;
            }
        }

        LOG.info("Number of protein domain regions with coordinates (canonical proteins): " + count);
        LOG.info("Number of protein domain regions without coordinates (other proteins of an "
                + "accession): " + withoutCoordinates);
        LOG.info("Lines with a signature of an unknown database: " + unknownDatabase);
        LOG.info("Number of skipped lines: " + skipped);
    }

    private String getProtein(String identifier) throws ObjectStoreException {
        String refId = proteinMap.get(identifier);
        if (refId == null) {
            Item protein = createItem("Protein");
            protein.setAttribute("primaryIdentifier", identifier);
            store(protein);
            refId = protein.getIdentifier();
            proteinMap.put(identifier, refId);
        }
        return refId;
    }

    private String getProteinDomain(String identifier) throws ObjectStoreException {
        String refId = proteinDomainMap.get(identifier);
        if (refId == null) {
            Item proteinDomain = createItem("ProteinDomain");
            proteinDomain.setAttribute("primaryIdentifier", identifier);
            store(proteinDomain);
            refId = proteinDomain.getIdentifier();
            proteinDomainMap.put(identifier, refId);
        }
        return refId;
    }

    private String getSource(String dbId) {
        String dbName = null;
        if (dbId.startsWith("PF")) {
            dbName = "Pfam";
        } else if (dbId.startsWith("SM")) {
            dbName = "SMART";
        } else if (dbId.startsWith("SSF")) {
            dbName = "SUPERFAMILY";
        } else if (dbId.startsWith("SFLD")) {
            dbName = "Structure-Function Linkage Database (SFLD)";
        } else if (dbId.startsWith("PS")) {
            dbName = "PROSITE";
        } else if (dbId.startsWith("PR")) {
            dbName = "PRINTS";
        } else if (dbId.startsWith("PTHR")) {
            dbName = "PANTHER";
        } else if (dbId.startsWith("G3DSA")) {
            dbName = "Gene3D";
        } else if (dbId.startsWith("TIGR")) {
            dbName = "TIGRFAMs";
        } else if (dbId.startsWith("PD")) {
            dbName = "ProDom";
        } else if (dbId.startsWith("PIRSF")) {
            dbName = "PIRSF";
        } else if (dbId.startsWith("MF_")) {
            dbName = "HAMAP";
        } else if (dbId.startsWith("cd")) {
            dbName = "Conserved Domain Database";
        } else if (dbId.startsWith("NF")) {
            dbName = "NCBIfam";
        } else {
            unknownDatabase++;
            LOG.warn("Unknown signature database for " + dbId);
        }
        return dbName;
    }

    private String osAlias = null;

    @SuppressWarnings("unchecked")
    private void getProteinIds() throws Exception {
        Query q = new Query();
        QueryClass qcProtein = new QueryClass(Protein.class);
        QueryClass qcOrganism = new QueryClass(Organism.class);

        QueryField qfPrimaryAcc = new QueryField(qcProtein, "primaryAccession");
        QueryField qfPrimaryId = new QueryField(qcProtein, "primaryIdentifier");
        QueryField qfCanonical = new QueryField(qcProtein, "isUniprotCanonical");
        QueryField qfOrganismTaxonId = new QueryField(qcOrganism, "taxonId");

        q.addFrom(qcProtein);
        q.addFrom(qcOrganism);
        q.addToSelect(qfPrimaryAcc);
        q.addToSelect(qfPrimaryId);
        q.addToSelect(qfCanonical);

        ConstraintSet cs = new ConstraintSet(ConstraintOp.AND);

        // organism in our list
        if (taxonIds.size() > 0) {
            cs.addConstraint(new BagConstraint(qfOrganismTaxonId, ConstraintOp.IN, taxonIds));
        }

        // protein.organism = organism
        QueryObjectReference qor = new QueryObjectReference(qcProtein, "organism");
        cs.addConstraint(new ContainsConstraint(qor, ConstraintOp.CONTAINS, qcOrganism));

        q.setConstraint(cs);

        ObjectStore os = ObjectStoreFactory.getObjectStore(osAlias);

        Results results = os.execute(q);
        Iterator<Object> iterator = results.iterator();
        while (iterator.hasNext()) {
            ResultsRow<Object> rr = (ResultsRow<Object>) iterator.next();
            addProtein((String) rr.get(0), (String) rr.get(1), Boolean.TRUE.equals(rr.get(2)));
        }
    }

    private void addProtein(String accession, String identifier, boolean canonical) {
        if (StringUtils.isEmpty(accession) || StringUtils.isEmpty(identifier)) {
            return;
        }
        List<String> identifiers = accessionToProteins.get(accession);
        if (identifiers == null) {
            identifiers = new ArrayList<String>();
            accessionToProteins.put(accession, identifiers);
        }
        if (!identifiers.contains(identifier)) {
            identifiers.add(identifier);
        }
        if (canonical) {
            canonicalProteins.add(identifier);
        }
    }

    private void readProteinFile() throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(
                new FileInputStream(proteinFile), "UTF-8"));
        try {
            String line;
            while ((line = in.readLine()) != null) {
                String[] cols = line.split("\t");
                if (cols.length >= 2) {
                    addProtein(cols[0].trim(), cols[1].trim(),
                            cols.length < 3 || "true".equalsIgnoreCase(cols[2].trim()));
                }
            }
        } finally {
            in.close();
        }
    }

}
