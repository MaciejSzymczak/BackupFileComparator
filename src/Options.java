import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The parameters of one comparison: read from the command line (--name value or --name=value) or set by the GUI.
 * Every parameter is described once here (Param); the usage text and the GUI use the same descriptions.
 */
public class Options {

    public enum Param {
        DIR("dir", "Folder", false, defaultDir(),
                "Working folder. Input file names are relative to this folder (full paths work too);"
                + " the output files are written here."),
        BACKUP("backup", "INPUT1  Backup file", true, "",
                "The old (historical) export: the values to restore. Any CSV file with an Id column."),
        CHECK_IDS("checkIds", "INPUT2  Ids to check", false, "",
                "Optional. CSV file with the Ids to examine: column Id (or a file with one column only)."
                + " Leave it blank to examine all records of the current data."),
        CURRENT("current", "INPUT3  Current data", true, "",
                "The current export of the same object (same column names, any column order)."),
        CORRECTION("correction", "OUTPUT1  Correction file", false, "Correction.csv",
                "For every record to check: Id, LastModifiedById, LastModifiedDate, Differences and NEW_/OLD_"
                + " values of every column that changed. Ready for an update (map ID and OLD_ columns)."),
        REDUNDANT("redundant", "OUTPUT2  Redundant in backup", false, "RedundantInBackup.csv",
                "Records of the backup whose Id is not among the Ids to check."),
        MISSING("missing", "OUTPUT3  Missing in backup", false, "MissingInBackup.csv",
                "Ids to check that are not in the backup (their records cannot be restored)."),
        SUMMARY("summary", "Summary file", false, "Summary.csv",
                "Number of records of every input and output file."),
        NOT_COMPARED("notCompared", "Columns not compared", false, "LastModifiedById,LastModifiedDate,SystemModstamp",
                "Optional. Column names left out of the comparison, separated by commas (case insensitive),"
                + " e.g. columns changed by every update. Blank = compare all columns.");

        public final String key;
        public final String label;
        public final boolean required;
        public final String defaultValue;
        public final String description;

        Param(String key, String label, boolean required, String defaultValue, String description) {
            this.key = key;
            this.label = label;
            this.required = required;
            this.defaultValue = defaultValue;
            this.description = description;
        }

        /** Default folder: Documents\BackupFileComparator in the user's home folder. */
        static String defaultDir() {
            return Paths.get(System.getProperty("user.home"), "Documents", "BackupFileComparator").toString();
        }

        static Param byKey(String key) {
            for (Param p : values()) {
                if (p.key.equalsIgnoreCase(key)) return p;
            }
            return null;
        }
    }

    private final Map<Param, String> values = new EnumMap<>(Param.class);

    /** All parameters with their default values. */
    public Options() {
        for (Param p : Param.values()) values.put(p, p.defaultValue);
    }

    public String get(Param p) {
        return values.get(p);
    }

    public Options set(Param p, String value) {
        values.put(p, value == null ? "" : value.trim());
        return this;
    }

    /** Reads --name value / --name=value pairs; a parameter not given keeps its default. */
    public static Options parse(String[] args) {
        Options o = new Options();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (!a.startsWith("--")) throw new IllegalArgumentException("Unexpected argument: " + a);
            String name = a.substring(2), value;
            int eq = name.indexOf('=');
            if (eq >= 0) {
                value = name.substring(eq + 1);
                name = name.substring(0, eq);
            } else if (i + 1 >= args.length || args[i + 1].startsWith("--")) {
                // no value (e.g. --notCompared "" - PowerShell drops the empty argument): blank
                value = "";
            } else {
                value = args[++i];
            }
            Param p = Param.byKey(name);
            if (p == null) throw new IllegalArgumentException("Unknown parameter: --" + name);
            o.set(p, value);
        }
        return o;
    }

    /** The columns not compared, as a list (blank = none). */
    public String[] notCompared() {
        String v = get(Param.NOT_COMPARED).trim();
        return v.isEmpty() ? new String[0] : v.split("\\s*[,;]\\s*");
    }

    public Path folder() {
        return Paths.get(get(Param.DIR));
    }

    /** null when everything is fine, otherwise the problem (one sentence). */
    public String validate() {
        for (Param p : Param.values()) {
            if (p.required && get(p).isEmpty()) return p.label.replaceAll("\\s+", " ") + " (--" + p.key + ") is required.";
        }
        if (get(Param.DIR).isEmpty()) return "Folder (--dir) is required.";
        Path dir;
        try {
            dir = folder();
        } catch (InvalidPathException e) {
            return "Folder (--dir) is not a valid path: " + get(Param.DIR);
        }
        if (!Files.isDirectory(dir)) return "Folder (--dir) does not exist: " + dir.toAbsolutePath();

        Param[] inputs = { Param.BACKUP, Param.CHECK_IDS, Param.CURRENT };
        Param[] outputs = { Param.CORRECTION, Param.REDUNDANT, Param.MISSING, Param.SUMMARY };
        Map<String, Param> used = new LinkedHashMap<>();
        for (Param p : inputs) {
            if (get(p).isEmpty()) continue;
            Path f;
            try {
                f = dir.resolve(get(p));
            } catch (InvalidPathException e) {
                return p.label.replaceAll("\\s+", " ") + " is not a valid path: " + get(p);
            }
            if (!Files.isRegularFile(f)) return p.label.replaceAll("\\s+", " ") + " does not exist: " + f.toAbsolutePath();
            used.put(key(f), p);
        }
        for (Param p : outputs) {
            if (get(p).isEmpty()) return p.label.replaceAll("\\s+", " ") + " (--" + p.key + ") must not be blank.";
            Path f;
            try {
                f = dir.resolve(get(p));
            } catch (InvalidPathException e) {
                return p.label.replaceAll("\\s+", " ") + " is not a valid path: " + get(p);
            }
            Param other = used.put(key(f), p);
            if (other != null) {
                return p.label.replaceAll("\\s+", " ") + " is the same file as " + other.label.replaceAll("\\s+", " ")
                        + " (" + get(p) + "): choose another name.";
            }
            if (f.getParent() != null && !Files.isDirectory(f.getParent())) {
                return p.label.replaceAll("\\s+", " ") + ": folder does not exist: " + f.getParent().toAbsolutePath();
            }
        }
        return null;
    }

    /** Same file regardless of the letter case and the path form (Windows file names are case insensitive). */
    private static String key(Path f) {
        return f.toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT);
    }

    /** The command line for these parameters: the folder, the required ones and the ones not at their default. */
    public String toCommandLine() {
        List<String> parts = new ArrayList<>();
        parts.add("java -jar BackupFileComparator.jar");
        for (Param p : Param.values()) {
            String v = get(p);
            if (p == Param.DIR || p.required || !v.equals(p.defaultValue)) parts.add("--" + p.key + " " + quote(v));
        }
        return String.join(" ", parts);
    }

    private static String quote(String v) {
        return v.isEmpty() || v.matches(".*[\\s,;&|<>^\"].*") ? "\"" + v.replace("\"", "\\\"") + "\"" : v;
    }

    public static String usage() {
        StringBuilder sb = new StringBuilder();
        sb.append("Backup File Comparator - compares a backup CSV file with the current data CSV file and writes\n")
          .append("a correction file (the old and new value of every column that changed).\n\n")
          .append("Usage:\n")
          .append("  java -jar BackupFileComparator.jar                 (no parameters: opens the window)\n")
          .append("  java -jar BackupFileComparator.jar --backup <file> --current <file> [more parameters]\n")
          .append("  java -jar BackupFileComparator.jar --help\n\n")
          .append("Parameters (--name value or --name=value; * = required):\n");
        for (Param p : Param.values()) {
            sb.append(String.format("  --%-12s %s%s%n", p.key, p.label.replaceAll("\\s+", " "), p.required ? " *" : ""));
            sb.append("                 ").append(p.description).append('\n');
            if (!p.defaultValue.isEmpty()) sb.append("                 Default: ").append(p.defaultValue).append('\n');
        }
        sb.append("\nEOLCleaner.jar must be in the same folder as BackupFileComparator.jar.")
          .append("\n\nAuthor: ").append(ComparatorGui.AUTHOR).append(" - ").append(ComparatorGui.AUTHOR_LINK);
        return sb.toString();
    }
}
