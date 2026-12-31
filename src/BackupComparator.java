import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Generic comparison of a backup with the current data (Salesforce CSV exports).
 * Basically we compare INPUT1_BACKUP and INPUT3_CURRENT_DATA but only rows listed in INPUT2_CHECKIDS.
 * Then we generate correction file OUTPUT1_CORRECTION.
 * We also list abnormalities:
 * OUTPUT2_REDUNDANT_IN_BACKUP - records in INPUT1_BACKUP not in INPUT2_CHECKIDS.
 * OUTPUT3_MISSING_IN_BACKUP - records in INPUT2_CHECKIDS but not in INPUT1_BACKUP.
 * If INPUT2_CHECKIDS is empty (no file given, or a file without Ids), all records of INPUT3_CURRENT_DATA are
 * examined: the Ids to check are the Ids of INPUT3_CURRENT_DATA, and OUTPUT3_MISSING_IN_BACKUP has the
 * INPUT3_CURRENT_DATA records whose Id is not in INPUT1_BACKUP.
 *
 * OUTPUT1_CORRECTION columns: ID, LastModifiedById, LastModifiedDate (from INPUT3_CURRENT_DATA),
 * Differences (names of the columns that differ in this record, separated by spaces), then for every column
 * that differs in at least one record: NEW_column (INPUT3_CURRENT_DATA value, N/A when the same as in
 * INPUT1_BACKUP) and OLD_column (INPUT1_BACKUP value). Every row has the same columns.
 * When Differences is blank, the ID is prefixed with NO_CHANGES_ (to avoid an accidental not needed update).
 * The summary file has the number of records (header not counted) of every input and output file.
 *
 * - Every input file is first converted with EOLCleaner (line breaks inside values become spaces):
 *   java -Dfile.encoding=UTF8 -jar EOLCleaner.jar "file" "file.noeol"; the .noeol copies are deleted by finish().
 * - Files are streamed and read/written as ISO-8859-1, so every byte is kept exactly as it is.
 * - INPUT3_CURRENT_DATA is read once into a hash index (Id -> record, only the Ids to check).
 * - Id match is exact (Salesforce 18 character Ids are case sensitive); columns are matched by name.
 *
 * Usage:
 *   BackupComparator c = new BackupComparator(dir, eolCleanerJar, "Summary.csv")
 *           .notCompared("LastModifiedById", "LastModifiedDate", "SystemModstamp");
 *   try { c.process(...); ... } finally { c.finish(); }
 */
public class BackupComparator {

    /** NEW_ value of a column whose INPUT3_CURRENT_DATA value is the same as the INPUT1_BACKUP value. */
    static final String SAME = "N/A";

    /** ID prefix of the OUTPUT1_CORRECTION records without differences (to avoid an accidental not needed update). */
    static final String NO_CHANGES = "NO_CHANGES_";

    /** UTF-8 byte order mark, as read with ISO-8859-1 */
    static final String BOM = new String(new char[] { 0xEF, 0xBB, 0xBF });

    final Path dir;
    final String eolCleanerJar;
    final String summaryFile;
    final long start = System.nanoTime();
    final Set<String> notCompared = new HashSet<>();

    /** Input files already converted with EOLCleaner: file -> file.noeol (deleted by finish()). */
    final Map<Path, Path> cleaned = new LinkedHashMap<>();
    /** Summary rows: Run,Role,File,Records */
    final List<String> summary = new ArrayList<>();
    int runs = 0;

    public BackupComparator(Path dir, String eolCleanerJar, String summaryFile) {
        this.dir = dir;
        this.eolCleanerJar = eolCleanerJar;
        this.summaryFile = summaryFile;
    }

    /**
     * Columns left out of the comparison (names, case insensitive). Id needs not be listed: the records are
     * matched by Id, so it is never different.
     */
    public BackupComparator notCompared(String... columns) {
        for (String c : columns) notCompared.add(c.toLowerCase());
        return this;
    }

    /**
     * One comparison. File names are relative to the folder; checkIds may be null or "" (= examine all
     * records of currentData).
     */
    public void process(String backup, String checkIds, String currentData,
                        String correction, String redundantInBackup, String missingInBackup) throws IOException {
        int run = ++runs;
        boolean allIds = checkIds == null || checkIds.isEmpty();
        System.out.println("=== " + backup + " x " + (allIds ? "(all Ids)" : checkIds) + " x " + currentData);
        List<String> inputs = new ArrayList<>(Arrays.asList(backup, currentData));
        if (!allIds) inputs.add(checkIds);
        for (String f : inputs) {
            if (!Files.exists(dir.resolve(f))) {
                System.out.println("  SKIPPED: " + dir.resolve(f) + " does not exist");
                addSummary(run, "SKIPPED", f, "file does not exist");
                return;
            }
        }
        // every input file is first converted with EOLCleaner (line breaks inside values become spaces)
        Path backupFile = removeEols(dir.resolve(backup));
        Path currentFile = removeEols(dir.resolve(currentData));
        Path checkIdsFile = allIds ? null : removeEols(dir.resolve(checkIds));

        // INPUT2_CHECKIDS: the Ids to check
        Set<String> idSet = new HashSet<>();
        int checkIdsRecords = 0;
        if (!allIds) {
            try (CsvReader in = new CsvReader(checkIdsFile)) {
                // column Id; a file with one column only (e.g. OpportunityId): that column
                int col = in.columnCount() == 1 ? 0 : in.column("Id");
                for (String rec; (rec = in.next()) != null; checkIdsRecords++) {
                    String id = field(rec, col);
                    if (!id.isEmpty()) idSet.add(id);
                }
            }
            if (idSet.isEmpty()) {
                System.out.println("  " + checkIds + " has no Ids - all records of " + currentData + " are examined");
                allIds = true;
            }
        }
        // the file whose records go to OUTPUT3_MISSING_IN_BACKUP
        Path idSource = allIds ? currentFile : checkIdsFile;
        int currentDataRecords = 0;
        if (allIds) {
            try (CsvReader in = new CsvReader(currentFile)) {
                int col = in.column("Id");
                for (String rec; (rec = in.next()) != null; currentDataRecords++) {
                    String id = field(rec, col);
                    if (!id.isEmpty()) idSet.add(id);
                }
            }
        }

        // INPUT1_BACKUP: records to check (kept for the comparison) / OUTPUT2_REDUNDANT_IN_BACKUP (the rest)
        int backupRecords = 0, checked = 0, redundant = 0;
        Map<String, String> backupRecs = new LinkedHashMap<>(); // Id -> record, in the INPUT1_BACKUP order
        String backupHeader, eol;
        try (CsvReader in = new CsvReader(backupFile);
             BufferedWriter out = Files.newBufferedWriter(dir.resolve(redundantInBackup), StandardCharsets.ISO_8859_1)) {
            int col = in.column("Id");
            backupHeader = in.header;
            eol = in.eol;
            out.write(in.header);
            for (String rec; (rec = in.next()) != null; backupRecords++) {
                String id = field(rec, col);
                if (idSet.contains(id)) {
                    if (backupRecs.putIfAbsent(id, rec) == null) {
                        checked++;
                    } else {
                        System.out.println("  WARNING: Id " + id + " is in " + backup + " more than once, only the first record is used");
                    }
                } else {
                    out.write(in.eol);
                    out.write(rec);
                    redundant++;
                }
            }
            out.write(in.eol);
        }

        // INPUT3_CURRENT_DATA comparison -> OUTPUT1_CORRECTION
        int[] counted = { -1 };
        boolean comparedOk = compare(backupHeader, eol, backupRecs, currentFile, currentData, correction, counted);
        if (!comparedOk) {
            // no comparison possible: OUTPUT1_CORRECTION = the INPUT1_BACKUP records, unchanged
            try (BufferedWriter out = Files.newBufferedWriter(dir.resolve(correction), StandardCharsets.ISO_8859_1)) {
                out.write(backupHeader);
                for (String rec : backupRecs.values()) {
                    out.write(eol);
                    out.write(rec);
                }
                out.write(eol);
            }
        }
        currentDataRecords = counted[0];

        // OUTPUT3_MISSING_IN_BACKUP: records of INPUT2_CHECKIDS (or INPUT3_CURRENT_DATA) whose Id is not in
        // INPUT1_BACKUP, unchanged
        int missing = 0;
        try (CsvReader in = new CsvReader(idSource);
             BufferedWriter out = Files.newBufferedWriter(dir.resolve(missingInBackup), StandardCharsets.ISO_8859_1)) {
            int col = in.column("Id");
            out.write(in.header);
            for (String rec; (rec = in.next()) != null; ) {
                String id = field(rec, col);
                if (!id.isEmpty() && !backupRecs.containsKey(id)) {
                    out.write(in.eol);
                    out.write(rec);
                    missing++;
                }
            }
            out.write(in.eol);
        }

        String checkIdsName = allIds && (checkIds == null || checkIds.isEmpty()) ? "(none - all Ids of INPUT3_CURRENT_DATA)" : checkIds;
        System.out.println("  INPUT1_BACKUP " + backup + ": " + backupRecords + " records");
        System.out.println("  INPUT2_CHECKIDS " + checkIdsName + ": " + idSet.size() + " distinct Ids to check");
        if (!comparedOk) System.out.println("  OUTPUT1_CORRECTION " + correction + ": " + checked + " records");
        System.out.println("  OUTPUT2_REDUNDANT_IN_BACKUP " + redundantInBackup + ": " + redundant + " records");
        System.out.println("  OUTPUT3_MISSING_IN_BACKUP " + missingInBackup + ": " + missing + " records");
        addSummary(run, "INPUT1_BACKUP", backup, String.valueOf(backupRecords));
        addSummary(run, "INPUT2_CHECKIDS", checkIdsName, String.valueOf(checkIdsRecords));
        addSummary(run, "INPUT3_CURRENT_DATA", currentData, String.valueOf(currentDataRecords));
        addSummary(run, "OUTPUT1_CORRECTION", correction, String.valueOf(checked));
        addSummary(run, "OUTPUT2_REDUNDANT_IN_BACKUP", redundantInBackup, String.valueOf(redundant));
        addSummary(run, "OUTPUT3_MISSING_IN_BACKUP", missingInBackup, String.valueOf(missing));
    }

    /** Deletes the .noeol copies, writes the summary file and shows the processing time. */
    public void finish() throws IOException {
        for (Path noeol : cleaned.values()) {
            Files.deleteIfExists(noeol);
            System.out.println("Deleted " + noeol.getFileName());
        }
        List<String> lines = new ArrayList<>();
        lines.add("Run,Role,File,Records");
        lines.addAll(summary);
        Files.write(dir.resolve(summaryFile), lines, StandardCharsets.ISO_8859_1);
        System.out.println();
        System.out.println(summaryFile + ":");
        for (String l : lines) System.out.println("  " + l);
        System.out.println();
        System.out.printf("Processing time: %.1f seconds%n", (System.nanoTime() - start) / 1e9);
    }

    void addSummary(int run, String role, String file, String records) {
        summary.add(run + "," + role + ",\"" + file + "\"," + records);
    }

    /**
     * Writes OUTPUT1_CORRECTION (see the class comment). INPUT3_CURRENT_DATA is read once into a hash index
     * (Id -> record, only the Ids to check), so every lookup is immediate.
     * Returns false (OUTPUT1_CORRECTION not written) when none of the Ids is in INPUT3_CURRENT_DATA.
     */
    boolean compare(String backupHeader, String eol, Map<String, String> backupRecs, Path currentFile,
                    String currentData, String correction, int[] currentDataRecords) throws IOException {
        // index of INPUT3_CURRENT_DATA: Id -> record, only for the Ids to check
        Map<String, String> currentRecs = new HashMap<>();
        List<String> currentCols;
        int count = 0;
        try (CsvReader in = new CsvReader(currentFile)) {
            int col = in.column("Id");
            currentCols = fields(stripBom(in.header));
            for (String rec; (rec = in.next()) != null; count++) {
                String id = field(rec, col);
                if (backupRecs.containsKey(id)) currentRecs.putIfAbsent(id, rec);
            }
        }
        currentDataRecords[0] = count;
        System.out.println("  INPUT3_CURRENT_DATA " + currentData + ": " + count + " records, " + currentRecs.size()
                + " of the " + backupRecs.size() + " Ids to check found");
        if (currentRecs.isEmpty()) {
            System.out.println("  WARNING: none of the Ids to check is in " + currentData + " - no comparison, "
                    + correction + " has the INPUT1_BACKUP records unchanged");
            return false;
        }

        List<String> backupCols = fields(stripBom(backupHeader));
        Map<String, Integer> currentIndex = new HashMap<>();
        for (int i = 0; i < currentCols.size(); i++) currentIndex.putIfAbsent(currentCols.get(i).toLowerCase(), i);
        int modById = currentIndex.getOrDefault("lastmodifiedbyid", -1);
        int modDate = currentIndex.getOrDefault("lastmodifieddate", -1);

        // columns in both files: [INPUT1_BACKUP index, INPUT3_CURRENT_DATA index]
        List<int[]> compared = new ArrayList<>();
        int notInCurrent = 0;
        for (int i = 0; i < backupCols.size(); i++) {
            String name = backupCols.get(i).toLowerCase();
            if (notCompared.contains(name)) continue;
            Integer j = currentIndex.get(name);
            if (j == null) notInCurrent++; else compared.add(new int[] { i, j });
        }
        if (notInCurrent > 0) {
            System.out.println("  WARNING: " + notInCurrent + " columns of INPUT1_BACKUP are not in "
                    + currentData + " and are not compared");
        }

        // pass 1: columns that differ in at least one record (with the number of such records)
        int[] diffCount = new int[compared.size()];
        for (Map.Entry<String, String> e : backupRecs.entrySet()) {
            String current = currentRecs.get(e.getKey());
            if (current == null) continue;
            List<String> fb = fields(e.getValue());
            List<String> fc = fields(current);
            for (int c = 0; c < compared.size(); c++) {
                if (!get(fb, compared.get(c)[0]).equals(get(fc, compared.get(c)[1]))) diffCount[c]++;
            }
        }
        List<int[]> diff = new ArrayList<>();
        for (int c = 0; c < compared.size(); c++) {
            if (diffCount[c] > 0) diff.add(compared.get(c));
        }

        // pass 2: the table
        int notFound = 0;
        List<String> notFoundIds = new ArrayList<>();
        try (BufferedWriter out = Files.newBufferedWriter(dir.resolve(correction), StandardCharsets.ISO_8859_1)) {
            List<String> header = new ArrayList<>(
                    Arrays.asList("ID", "LastModifiedById", "LastModifiedDate", "Differences"));
            for (int[] d : diff) {
                header.add("NEW_" + backupCols.get(d[0]));
                header.add("OLD_" + backupCols.get(d[0]));
            }
            out.write(csvLine(header));
            for (Map.Entry<String, String> e : backupRecs.entrySet()) {
                String current = currentRecs.get(e.getKey());
                List<String> fb = fields(e.getValue());
                List<String> fc = current == null ? new ArrayList<>() : fields(current);
                if (current == null && notFound++ < 5) notFoundIds.add(e.getKey());
                List<String> row = new ArrayList<>();
                row.add(e.getKey());
                row.add(get(fc, modById));
                row.add(get(fc, modDate));
                int differencesCol = row.size();
                row.add("");
                StringBuilder differences = new StringBuilder();
                for (int[] d : diff) {
                    String wrong = get(fc, d[1]);
                    String right = get(fb, d[0]);
                    boolean same = current != null && wrong.equals(right);
                    row.add(same ? SAME : wrong); // N/A: this record has no wrong value
                    row.add(right);
                    if (current != null && !same) {
                        if (differences.length() > 0) differences.append(' ');
                        differences.append(backupCols.get(d[0]));
                    }
                }
                row.set(differencesCol, differences.toString());
                // nothing to correct: make the Id invalid, so the record cannot be updated by accident
                if (differences.length() == 0) row.set(0, NO_CHANGES + e.getKey());
                out.write(eol);
                out.write(csvLine(row));
            }
            out.write(eol);
        }

        System.out.println("  OUTPUT1_CORRECTION " + correction + ": " + backupRecs.size() + " records, " + diff.size()
                + " different columns (of " + compared.size() + " compared):");
        for (int c = 0; c < compared.size(); c++) {
            if (diffCount[c] > 0) {
                System.out.println("    " + backupCols.get(compared.get(c)[0]) + ": different in " + diffCount[c] + " records");
            }
        }
        if (notFound > 0) {
            System.out.println("  WARNING: " + notFound + " Ids to check are not in " + currentData
                    + " (their NEW_ columns are empty), e.g. " + notFoundIds);
        }
        return true;
    }

    /**
     * Converts the file with EOLCleaner into "file.noeol" (once) and returns the .noeol file:
     * java -Dfile.encoding=UTF8 -jar EOLCleaner.jar "file" "file.noeol"
     */
    Path removeEols(Path file) throws IOException {
        Path done = cleaned.get(file);
        if (done != null) return done;
        Path noeol = Paths.get(file + ".noeol");
        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        Process p = new ProcessBuilder(java, "-Dfile.encoding=UTF8", "-jar", eolCleanerJar,
                file.toString(), noeol.toString()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        int exit;
        try {
            exit = p.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("EOLCleaner interrupted", e);
        }
        if (exit != 0 || !Files.exists(noeol)) {
            throw new IOException("EOLCleaner failed for " + file + " (exit " + exit + "): " + out);
        }
        System.out.println("  EOLCleaner: " + file.getFileName() + " -> " + noeol.getFileName());
        cleaned.put(file, noeol);
        return noeol;
    }

    static String get(List<String> f, int i) {
        return i >= 0 && i < f.size() ? f.get(i) : "";
    }

    static String stripBom(String s) {
        return s.startsWith(BOM) ? s.substring(BOM.length()) : s;
    }

    /** All values of one CSV record (unquoted, "" -> "). */
    static List<String> fields(String rec) {
        List<String> out = new ArrayList<>();
        int i = 0, n = rec.length();
        while (true) {
            StringBuilder sb = new StringBuilder();
            if (i < n && rec.charAt(i) == '"') {
                i++;
                while (i < n) {
                    char ch = rec.charAt(i++);
                    if (ch == '"') {
                        if (i < n && rec.charAt(i) == '"') { sb.append('"'); i++; } else break;
                    } else {
                        sb.append(ch);
                    }
                }
                while (i < n && rec.charAt(i) != ',') i++;
            } else {
                while (i < n && rec.charAt(i) != ',') sb.append(rec.charAt(i++));
            }
            out.add(sb.toString());
            if (i >= n) return out;
            i++; // comma
        }
    }

    /** One CSV line, every value quoted (as in the Salesforce exports). */
    static String csvLine(List<String> values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(values.get(i).replace("\"", "\"\"")).append('"');
        }
        return sb.toString();
    }

    /** Value of the given column of one CSV record (unquoted, trimmed). */
    static String field(String rec, int col) {
        int i = 0, n = rec.length(), c = 0;
        while (true) {
            StringBuilder sb = new StringBuilder();
            while (i < n && rec.charAt(i) == ' ') i++;
            if (i < n && rec.charAt(i) == '"') {
                i++;
                while (i < n) {
                    char ch = rec.charAt(i++);
                    if (ch == '"') {
                        if (i < n && rec.charAt(i) == '"') { sb.append('"'); i++; } else break;
                    } else {
                        sb.append(ch);
                    }
                }
                while (i < n && rec.charAt(i) != ',') i++;
            } else {
                while (i < n && rec.charAt(i) != ',') sb.append(rec.charAt(i++));
            }
            if (c == col) return sb.toString().trim();
            if (i >= n) return "";
            i++; // comma
            c++;
        }
    }

    /** Reads a CSV file record by record, streamed (the file size does not matter), as ISO-8859-1. */
    static class CsvReader implements AutoCloseable {
        final BufferedReader reader;
        final String header;
        final String eol;

        CsvReader(Path file) throws IOException {
            eol = detectEol(file);
            reader = Files.newBufferedReader(file, StandardCharsets.ISO_8859_1);
            String h = next();
            if (h == null) throw new IOException(file + " is empty");
            header = h;
        }

        /** Next non-empty record, or null at the end of the file. */
        String next() throws IOException {
            String line;
            do {
                line = reader.readLine();
                if (line == null) return null;
            } while (line.isEmpty());
            StringBuilder rec = new StringBuilder(line);
            while (quotesOpen(rec)) {
                String more = reader.readLine();
                if (more == null) break;
                rec.append(eol).append(more);
            }
            return rec.toString();
        }

        static boolean quotesOpen(CharSequence s) {
            boolean q = false;
            for (int i = 0; i < s.length(); i++) {
                if (s.charAt(i) == '"') q = !q; // an escaped "" toggles twice
            }
            return q;
        }

        /** Number of columns of the header. */
        int columnCount() {
            String h = stripBom(header);
            int columns = 1;
            boolean q = false;
            for (int i = 0; i < h.length(); i++) {
                char ch = h.charAt(i);
                if (ch == '"') q = !q;
                else if (ch == ',' && !q) columns++;
            }
            return columns;
        }

        int column(String name) throws IOException {
            String h = stripBom(header);
            int columns = columnCount();
            for (int c = 0; c < columns; c++) {
                if (field(h, c).equalsIgnoreCase(name)) return c;
            }
            throw new IOException("Column " + name + " not found in header: " + header);
        }

        /** Line separator used by the file (from its first line). */
        static String detectEol(Path file) throws IOException {
            try (InputStream in = Files.newInputStream(file)) {
                for (int b; (b = in.read()) != -1; ) {
                    if (b == '\n') return "\n";
                    if (b == '\r') return in.read() == '\n' ? "\r\n" : "\r";
                }
            }
            return "\n";
        }

        @Override
        public void close() throws IOException {
            reader.close();
        }
    }
}
