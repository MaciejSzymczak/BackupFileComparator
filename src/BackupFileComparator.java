import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Backup File Comparator: compares a large historical backup CSV file with the current data extract and
 * generates the correction files. Any CSV file format with an Id column is supported (Salesforce Data Loader,
 * OwnBackup, ...). See README.md and BackupComparator.
 *
 * No parameters: opens the window (ComparatorGui). With parameters: runs on the command line, see
 * Options.usage() (--help).
 */
public class BackupFileComparator {

    public static void main(String[] args) {
        if (args.length == 0) {
            if (GraphicsEnvironment.isHeadless()) {
                System.out.println(Options.usage());
                System.exit(2);
            }
            ComparatorGui.open();
            return;
        }
        for (String a : args) {
            if (a.equals("--help") || a.equals("-help") || a.equals("-h") || a.equals("/?")) {
                System.out.println(Options.usage());
                return;
            }
        }
        Options options;
        try {
            options = Options.parse(args);
        } catch (IllegalArgumentException e) {
            System.out.println("ERROR: " + e.getMessage());
            System.out.println();
            System.out.println(Options.usage());
            System.exit(2);
            return;
        }
        System.exit(run(options));
    }

    /** One comparison; returns the exit code: 0 = done, 1 = failed, 2 = wrong parameters. */
    public static int run(Options o) {
        String problem = o.validate();
        if (problem != null) {
            System.out.println("ERROR: " + problem);
            return 2;
        }
        try {
            Path dir = o.folder().toAbsolutePath().normalize();
            BackupComparator comparator = new BackupComparator(dir, findEolCleaner().toString(), o.get(Options.Param.SUMMARY))
                    .notCompared(o.notCompared());
            try {
                comparator.process(o.get(Options.Param.BACKUP), o.get(Options.Param.CHECK_IDS), o.get(Options.Param.CURRENT),
                        o.get(Options.Param.CORRECTION), o.get(Options.Param.REDUNDANT), o.get(Options.Param.MISSING));
            } finally {
                comparator.finish();
            }
            System.out.println("Output folder: " + dir);
            return 0;
        } catch (Exception e) {
            System.out.println("ERROR: " + e);
            return 1;
        }
    }

    /**
     * EOLCleaner.jar: in the folder of BackupFileComparator.jar (or of the compiled classes, e.g. bin), its parent
     * folder (the project folder when run from Eclipse / VS Code) or the current folder.
     */
    static Path findEolCleaner() throws IOException {
        List<Path> places = new ArrayList<>();
        try {
            Path here = Paths.get(BackupFileComparator.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path folder = Files.isDirectory(here) ? here : here.getParent();
            if (folder != null) {
                places.add(folder);
                if (folder.getParent() != null) places.add(folder.getParent());
            }
        } catch (Exception e) {
            // location unknown: only the current folder is searched
        }
        places.add(Paths.get("").toAbsolutePath());
        for (Path p : places) {
            Path jar = p.resolve("EOLCleaner.jar");
            if (Files.isRegularFile(jar)) return jar;
        }
        throw new IOException("EOLCleaner.jar not found - it must be in the same folder as BackupFileComparator.jar."
                + " Searched: " + places);
    }
}
