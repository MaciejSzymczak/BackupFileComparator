import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.EnumMap;
import java.util.Map;
import java.util.prefs.Preferences;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JEditorPane;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import javax.swing.event.HyperlinkEvent;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * The window opened when BackupFileComparator is started without parameters: one field per parameter (with its
 * explanation), Run, the program output below. The last used values are remembered (java.util.prefs).
 */
public class ComparatorGui extends JFrame {

    private static final long serialVersionUID = 1L;
    private static final Preferences PREFS = Preferences.userRoot().node("BackupFileComparator");
    private static final Color NOTE_COLOR = new Color(0x5c, 0x5c, 0x5c);
    static final String AUTHOR = "Maciej Szymczak";
    static final String AUTHOR_LINK = "https://www.linkedin.com/in/maciej-szymczak-a818a011/";

    private enum Browse { NONE, FOLDER, OPEN, SAVE }

    private final Map<Options.Param, JTextField> fields = new EnumMap<>(Options.Param.class);
    private final JTextArea log = new JTextArea();
    private final JButton runButton = new JButton("Run comparison");

    public static void open() {
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception e) {
                // the default look and feel is fine too
            }
            new ComparatorGui().setVisible(true);
        });
    }

    ComparatorGui() {
        super("Backup File Comparator");
        setDefaultCloseOperation(EXIT_ON_CLOSE);

        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(new EmptyBorder(10, 14, 6, 14));
        int row = 0;
        JLabel title = new JLabel("Backup File Comparator");
        title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize2D() + 7f));
        row = addFull(form, row, title, 2);
        row = addFull(form, row, note("Compares a backup CSV file with the current data CSV file and writes a correction"
                + " file with the old (backup) and new (current) value of every column that changed - ready to restore"
                + " the old values with Data Loader. Any CSV file with an Id column works (Salesforce Data Loader,"
                + " OwnBackup, ...). * = required."), 6);

        row = section(form, row, "Folder");
        row = addParam(form, row, Options.Param.DIR, Browse.FOLDER);
        row = section(form, row, "Input files (CSV)");
        row = addParam(form, row, Options.Param.BACKUP, Browse.OPEN);
        row = addParam(form, row, Options.Param.CHECK_IDS, Browse.OPEN);
        row = addParam(form, row, Options.Param.CURRENT, Browse.OPEN);
        row = section(form, row, "Output files (written to the folder; existing files are overwritten)");
        row = addParam(form, row, Options.Param.CORRECTION, Browse.SAVE);
        row = addParam(form, row, Options.Param.REDUNDANT, Browse.SAVE);
        row = addParam(form, row, Options.Param.MISSING, Browse.SAVE);
        row = addParam(form, row, Options.Param.SUMMARY, Browse.SAVE);
        row = section(form, row, "Options");
        row = addParam(form, row, Options.Param.NOT_COMPARED, Browse.NONE);

        JButton copyButton = new JButton("Copy command line");
        copyButton.setToolTipText("The same comparison on the command line (copied to the clipboard)");
        copyButton.addActionListener(e -> copyCommandLine());
        JButton openButton = new JButton("Open folder");
        openButton.addActionListener(e -> openFolder());
        JButton defaultsButton = new JButton("Defaults");
        defaultsButton.setToolTipText("Set every field to its default value");
        defaultsButton.addActionListener(e -> resetDefaults());
        runButton.setFont(runButton.getFont().deriveFont(Font.BOLD));
        runButton.addActionListener(e -> runComparison());
        // the buttons: always visible (below the scrolling form, above the output)
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        buttons.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(0xd0, 0xd0, 0xd0)));
        buttons.add(runButton);
        buttons.add(copyButton);
        buttons.add(openButton);
        buttons.add(defaultsButton);
        JButton aboutButton = new JButton("About / contact");
        aboutButton.addActionListener(e -> showAbout());
        buttons.add(aboutButton);

        FormPanel top = new FormPanel();
        top.add(form, BorderLayout.NORTH);
        JScrollPane formScroll = new JScrollPane(top, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        formScroll.setBorder(null);
        // wrapped explanations: their height depends on the width, so lay out again when the width changes
        formScroll.getViewport().addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                SwingUtilities.invokeLater(top::revalidate);
            }
        });

        log.setEditable(false);
        log.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        log.setText("Fill in the fields and click Run comparison. The program output is shown here.\n");
        JScrollPane logScroll = new JScrollPane(log);
        logScroll.setBorder(BorderFactory.createTitledBorder("Output"));

        JPanel upper = new JPanel(new BorderLayout());
        upper.add(formScroll, BorderLayout.CENTER);
        upper.add(buttons, BorderLayout.SOUTH);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, upper, logScroll);
        split.setResizeWeight(1.0); // a bigger window: more room for the form, the output keeps its height
        split.setBorder(null);
        add(split);

        loadPrefs();
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                savePrefs();
            }
        });

        Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
        setSize(Math.min(1000, screen.width - 40), Math.min(980, screen.height - 60));
        setLocationRelativeTo(null);
        SwingUtilities.invokeLater(() -> split.setDividerLocation(Math.max(300, split.getHeight() - 170)));
    }

    // ---------------------------------------------------------------- layout

    private static GridBagConstraints gbc(int x, int y) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = x;
        c.gridy = y;
        return c;
    }

    /** An explanation: grey text wrapped to the width of the window. */
    private static JTextArea note(String text) {
        JTextArea t = new JTextArea(text) {
            private static final long serialVersionUID = 1L;

            // a small preferred width: the layout stretches it to the free width and the text wraps
            // (the height is the wrapped height at the current width)
            @Override
            public Dimension getPreferredSize() {
                return new Dimension(60, super.getPreferredSize().height);
            }

            @Override
            public Dimension getMinimumSize() {
                return getPreferredSize();
            }
        };
        t.setLineWrap(true);
        t.setWrapStyleWord(true);
        t.setEditable(false);
        t.setFocusable(false);
        t.setOpaque(false);
        t.setBorder(null);
        Font f = UIManager.getFont("Label.font");
        if (f != null) t.setFont(f.deriveFont(Font.PLAIN, f.getSize2D() - 1f));
        t.setForeground(NOTE_COLOR);
        return t;
    }

    private static int addFull(JPanel p, int row, javax.swing.JComponent component, int bottom) {
        GridBagConstraints c = gbc(0, row);
        c.gridwidth = 3;
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(0, 0, bottom, 0);
        p.add(component, c);
        return row + 1;
    }

    /** The form: as wide as the visible area (the explanations wrap), scrolls vertically only. */
    private static class FormPanel extends JPanel implements Scrollable {
        private static final long serialVersionUID = 1L;

        FormPanel() {
            super(new BorderLayout());
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
            return 16;
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
            return visible.height - 32;
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return false;
        }
    }

    private static int section(JPanel p, int row, String text) {
        JLabel l = new JLabel(text);
        l.setFont(l.getFont().deriveFont(Font.BOLD, l.getFont().getSize2D() + 1f));
        l.setForeground(new Color(0x0b, 0x5c, 0xab));
        GridBagConstraints c = gbc(0, row);
        c.gridwidth = 3;
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(12, 0, 2, 0);
        l.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(0xd0, 0xd0, 0xd0)));
        p.add(l, c);
        return row + 1;
    }

    private int addParam(JPanel p, int row, Options.Param param, Browse browse) {
        JLabel label = new JLabel(param.label + (param.required ? " *" : ""));
        label.setFont(label.getFont().deriveFont(Font.BOLD));
        JTextField field = new JTextField(40);
        field.setToolTipText("--" + param.key);
        fields.put(param, field);

        GridBagConstraints c = gbc(0, row);
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(5, 0, 0, 10);
        p.add(label, c);
        c = gbc(1, row);
        c.fill = GridBagConstraints.HORIZONTAL;
        c.weightx = 1;
        c.insets = new Insets(5, 0, 0, 4);
        p.add(field, c);
        if (browse != Browse.NONE) {
            JButton b = new JButton("Browse...");
            b.addActionListener(e -> browse(param, browse));
            c = gbc(2, row);
            c.insets = new Insets(5, 0, 0, 0);
            p.add(b, c);
        }
        row++;
        String extra = "  Command line: --" + param.key
                + (param.defaultValue.isEmpty() ? "" : ", default: " + param.defaultValue);
        c = gbc(1, row);
        c.gridwidth = 2;
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(1, 2, 2, 0);
        p.add(note(param.description + extra), c);
        return row + 1;
    }

    // ---------------------------------------------------------------- actions

    private Options options() {
        Options o = new Options();
        for (Map.Entry<Options.Param, JTextField> e : fields.entrySet()) o.set(e.getKey(), e.getValue().getText());
        return o;
    }

    /** The folder of the Folder field (absolute), or null when blank / not a valid path. */
    private Path folder() {
        String d = fields.get(Options.Param.DIR).getText().trim();
        if (d.isEmpty()) return null;
        try {
            return Paths.get(d).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private void browse(Options.Param param, Browse mode) {
        Path folder = folder();
        JTextField field = fields.get(param);
        JFileChooser chooser = new JFileChooser(folder != null && Files.isDirectory(folder) ? folder.toFile() : null);
        if (mode == Browse.FOLDER) {
            chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            chooser.setDialogTitle("Folder");
        } else {
            chooser.setFileFilter(new FileNameExtensionFilter("CSV files (*.csv)", "csv"));
            chooser.setDialogTitle(param.label.replaceAll("\\s+", " "));
            String current = field.getText().trim();
            if (!current.isEmpty() && folder != null) {
                try {
                    chooser.setSelectedFile(folder.resolve(current).toFile());
                } catch (InvalidPathException e) {
                    // no preselected file
                }
            }
        }
        int result = mode == Browse.SAVE ? chooser.showSaveDialog(this) : chooser.showOpenDialog(this);
        if (result != JFileChooser.APPROVE_OPTION || chooser.getSelectedFile() == null) return;
        Path chosen = chooser.getSelectedFile().toPath().toAbsolutePath().normalize();
        if (mode == Browse.FOLDER) {
            field.setText(chosen.toString());
            return;
        }
        // a file in the folder: its name only; elsewhere: the full path
        boolean inFolder = folder != null && folder.equals(chosen.getParent());
        field.setText(inFolder ? chosen.getFileName().toString() : chosen.toString());
    }

    private void runComparison() {
        Options o = options();
        String problem = o.validate();
        if (problem != null) {
            JOptionPane.showMessageDialog(this, problem, "Check the parameters", JOptionPane.WARNING_MESSAGE);
            return;
        }
        savePrefs();
        log.setText("");
        runButton.setEnabled(false);
        setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
        new SwingWorker<Integer, Void>() {
            @Override
            protected Integer doInBackground() {
                PrintStream oldOut = System.out, oldErr = System.err;
                PrintStream ps = new PrintStream(new LogStream(), true, StandardCharsets.UTF_8);
                System.setOut(ps);
                System.setErr(ps);
                try {
                    System.out.println("> " + o.toCommandLine());
                    System.out.println();
                    return BackupFileComparator.run(o);
                } finally {
                    ps.flush();
                    System.setOut(oldOut);
                    System.setErr(oldErr);
                }
            }

            @Override
            protected void done() {
                runButton.setEnabled(true);
                setCursor(Cursor.getDefaultCursor());
                int code;
                try {
                    code = get();
                } catch (Exception e) {
                    appendLog("ERROR: " + e + "\n");
                    code = 1;
                }
                appendLog(code == 0 ? "\nDONE - the output files are in the folder (Open folder).\n" : "\nFAILED - see above.\n");
            }
        }.execute();
    }

    private void copyCommandLine() {
        String cmd = options().toCommandLine();
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(cmd), null);
        appendLog("\nCommand line (copied to the clipboard):\n" + cmd + "\n");
    }

    private void openFolder() {
        Path folder = folder();
        if (folder == null || !Files.isDirectory(folder)) {
            JOptionPane.showMessageDialog(this, "The folder does not exist: " + fields.get(Options.Param.DIR).getText(),
                    "Open folder", JOptionPane.WARNING_MESSAGE);
            return;
        }
        try {
            Desktop.getDesktop().open(folder.toFile());
        } catch (Exception e) {
            appendLog("Could not open the folder: " + e + "\n");
        }
    }

    private void resetDefaults() {
        if (JOptionPane.showConfirmDialog(this, "Set every field to its default value?", "Defaults",
                JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        for (Map.Entry<Options.Param, JTextField> e : fields.entrySet()) e.getValue().setText(e.getKey().defaultValue);
    }

    /** The author and the contact (LinkedIn); the link opens in the browser. */
    private void showAbout() {
        JEditorPane text = new JEditorPane("text/html", "<html><body style='font-family:sans-serif; font-size:11pt'>"
                + "<b style='font-size:13pt'>Backup File Comparator</b><br/><br/>"
                + "Compares a backup CSV file with the current data CSV file and writes a correction file<br/>"
                + "that can be used to restore data that was overwritten by mistake.<br/><br/>"
                + "Author: <b>" + AUTHOR + "</b><br/>"
                + "Contact: <a href='" + AUTHOR_LINK + "'>" + AUTHOR_LINK + "</a>"
                + "</body></html>");
        text.setEditable(false);
        text.setOpaque(false);
        text.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
        text.addHyperlinkListener(e -> {
            if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED) openLink(e.getURL() != null ? e.getURL().toString() : AUTHOR_LINK);
        });
        Object[] options = { "Open LinkedIn", "Close" };
        int choice = JOptionPane.showOptionDialog(this, text, "About / contact", JOptionPane.DEFAULT_OPTION,
                JOptionPane.INFORMATION_MESSAGE, null, options, options[1]);
        if (choice == 0) openLink(AUTHOR_LINK);
    }

    private void openLink(String url) {
        try {
            Desktop.getDesktop().browse(new URI(url));
        } catch (Exception ex) {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(url), null);
            JOptionPane.showMessageDialog(this, "Could not open the browser. The link is copied to the clipboard:\n" + url,
                    "About / contact", JOptionPane.WARNING_MESSAGE);
        }
    }

    private void loadPrefs() {
        for (Map.Entry<Options.Param, JTextField> e : fields.entrySet()) {
            e.getValue().setText(PREFS.get(e.getKey().key, e.getKey().defaultValue));
        }
    }

    private void savePrefs() {
        try {
            for (Map.Entry<Options.Param, JTextField> e : fields.entrySet()) PREFS.put(e.getKey().key, e.getValue().getText().trim());
            PREFS.flush();
        } catch (Exception e) {
            // not remembered: not a problem
        }
    }

    private void appendLog(String text) {
        log.append(text);
        log.setCaretPosition(log.getDocument().getLength());
    }

    /** System.out / System.err during a run: every line goes to the output area (on the Swing thread). */
    private class LogStream extends OutputStream {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        @Override
        public synchronized void write(int b) {
            buffer.write(b);
            if (b == '\n') flush();
        }

        @Override
        public synchronized void flush() {
            if (buffer.size() == 0) return;
            String text = new String(buffer.toByteArray(), StandardCharsets.UTF_8).replace("\r\n", "\n");
            buffer.reset();
            SwingUtilities.invokeLater(() -> appendLog(text));
        }
    }
}
