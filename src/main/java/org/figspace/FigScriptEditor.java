package org.figspace;

import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;
import org.fife.ui.rtextarea.RTextScrollPane;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Window;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.JTabbedPane;
import javax.swing.JToolBar;
import javax.swing.WindowConstants;

public final class FigScriptEditor extends JFrame {

    public static final String SYNTAX_PLAIN_TEXT = SyntaxConstants.SYNTAX_STYLE_NONE;
    public static final String SYNTAX_PYTHON = SyntaxConstants.SYNTAX_STYLE_PYTHON;

    public interface PanelCallbacks {
        void onUpdateRequested(int panelItemId, String propertyKey, String updatedCode);

        void onRenderRequested(int panelItemId, String propertyKey, String updatedCode);

        void onTabSelected(int panelItemId);
    }

    private static FigScriptEditor sharedInstance;

    private final JTabbedPane tabbedPane;
    private final Map<String, EditorTabState> tabsByKey;
    private PanelCallbacks callbacks;
    private boolean suppressTabSelectionCallback;
    private AbstractAction newMacroAction;
    private AbstractAction runMacroAction;
    private AbstractAction openAction;
    private AbstractAction saveAction;
    private AbstractAction saveAsAction;
    private int nextMacroId;


    private FigScriptEditor(Window owner, PanelCallbacks callbacks) {
        super("Fig Script Editor");

        this.callbacks = callbacks;
        this.tabsByKey = new LinkedHashMap<>();
        this.tabbedPane = new JTabbedPane();

        this.tabbedPane.addChangeListener(e -> {
            updateFileActions();
            if (suppressTabSelectionCallback) {
                return;
            }
            EditorTabState activeTab = getActiveTab();
            if (activeTab == null || activeTab.figScriptMacro || this.callbacks == null) {
                return;
            }
            this.callbacks.onTabSelected(activeTab.panelItemId);
        });

        setJMenuBar(createMenuBar());
        JToolBar toolBar = new JToolBar();
        toolBar.setFloatable(false);
        JButton updateButton = new JButton("Update");
        updateButton.addActionListener(e -> updateActiveTab(false));
        JButton renderButton = new JButton("Render");
        renderButton.addActionListener(e -> updateActiveTab(true));
        toolBar.add(new JButton(newMacroAction));
        runMacroAction = new AbstractAction("Run") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                EditorTabState tab = getActiveTab();
                if (tab != null && tab.figScriptMacro) {
                    try {
                        String script = FigScript.prepare(tab.editorArea.getText(), Fig_Space_.VERSION);
                        new ij.macro.MacroRunner(script);
                    } catch (IllegalArgumentException ex) {
                        JOptionPane.showMessageDialog(FigScriptEditor.this, ex.getMessage(),
                                "Cannot Run FigScript", JOptionPane.ERROR_MESSAGE);
                    }
                }
            }
        };
        toolBar.add(new JButton(runMacroAction));
        toolBar.add(new JButton(openAction));
        toolBar.add(new JButton(saveAction));
        toolBar.addSeparator();
        toolBar.add(updateButton);
        toolBar.add(renderButton);

        setLayout(new BorderLayout());
        updateFileActions();
        add(toolBar, BorderLayout.NORTH);
        add(this.tabbedPane, BorderLayout.CENTER);

        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setPreferredSize(new Dimension(980, 700));
        pack();
        setLocationRelativeTo(owner);
    }

    static void clearFigureTabs() {
        if (sharedInstance == null) return;
        sharedInstance.suppressTabSelectionCallback = true;
        try {
            java.util.Iterator<EditorTabState> tabs = sharedInstance.tabsByKey.values().iterator();
            while (tabs.hasNext()) {
                EditorTabState tab = tabs.next();
                if (!tab.figScriptMacro) {
                    sharedInstance.tabbedPane.remove(tab.scrollPane);
                    tabs.remove();
                }
            }
            sharedInstance.callbacks = null;
        } finally {
            sharedInstance.suppressTabSelectionCallback = false;
            sharedInstance.updateFileActions();
        }
    }

    public static void openOrFocus(Window owner) {
        Runnable task = () -> {
            if (sharedInstance == null || !sharedInstance.isDisplayable()) {
                sharedInstance = new FigScriptEditor(owner, null);
            }
            sharedInstance.setVisible(true);
            sharedInstance.toFront();
            sharedInstance.requestFocus();
        };
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            SwingUtilities.invokeLater(task);
        }
    }

    public static void openOrFocusTab(Window owner,
            int panelItemId,
            String panelType,
            String propertyKey,
            String propertyLabel,
            String initialText,
            String syntaxStyle,
            PanelCallbacks callbacks) {
        Runnable task = () -> {
            FigScriptEditor editor = getOrCreate(owner, callbacks);
            editor.upsertAndSelectTab(panelItemId,
                    panelType,
                    propertyKey,
                    propertyLabel,
                    initialText,
                    syntaxStyle);
            editor.setVisible(true);
            EditorTabState active = editor.getActiveTab();
            if (active != null) {
                active.editorArea.requestFocusInWindow();
            }
        };
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            SwingUtilities.invokeLater(task);
        }
    }

    public static void openOrFocusInfoTab(Window owner,
            int panelItemId,
            String tabTitle,
            String information,
            PanelCallbacks callbacks) {
        Runnable task = () -> {
            FigScriptEditor editor = getOrCreate(owner, callbacks);
            editor.upsertAndSelectInfoTab(panelItemId, tabTitle, information);
            editor.setVisible(true);
        };
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            SwingUtilities.invokeLater(task);
        }
    }

    public static void selectTabForPanel(int panelItemId) {
        Runnable task = () -> {
            if (sharedInstance == null || !sharedInstance.isDisplayable()) {
                return;
            }
            sharedInstance.selectTabForPanelInternal(panelItemId);
        };
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            SwingUtilities.invokeLater(task);
        }
    }

    private static FigScriptEditor getOrCreate(Window owner, PanelCallbacks callbacks) {
        if (sharedInstance == null || !sharedInstance.isDisplayable()) {
            sharedInstance = new FigScriptEditor(owner, callbacks);
        } else {
            sharedInstance.callbacks = callbacks;
        }
        return sharedInstance;
    }

    private JMenuBar createMenuBar() {
        JMenuBar menuBar = new JMenuBar();
        JMenu fileMenu = new JMenu("File");

        newMacroAction = new AbstractAction("New FigScript Macro") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                newFigScriptMacro();
            }
        };
        JMenuItem newItem = new JMenuItem(newMacroAction);
        newItem.setAccelerator(KeyStroke.getKeyStroke("meta N"));

        openAction = new AbstractAction("Open...") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                openFromFile();
            }
        };
        JMenuItem openItem = new JMenuItem(openAction);
        openItem.setAccelerator(KeyStroke.getKeyStroke("meta O"));

        saveAction = new AbstractAction("Save") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                saveToFile(false);
            }
        };
        JMenuItem saveItem = new JMenuItem(saveAction);
        saveItem.setAccelerator(KeyStroke.getKeyStroke("meta S"));

        saveAsAction = new AbstractAction("Save As...") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                saveToFile(true);
            }
        };
        JMenuItem saveAsItem = new JMenuItem(saveAsAction);
        saveAsItem.setAccelerator(KeyStroke.getKeyStroke("meta shift S"));

        JMenuItem closeItem = new JMenuItem(new AbstractAction("Close") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                dispose();
            }
        });
        closeItem.setAccelerator(KeyStroke.getKeyStroke("meta W"));

        fileMenu.add(newItem);
        fileMenu.add(openItem);
        fileMenu.add(saveItem);
        fileMenu.add(saveAsItem);
        fileMenu.addSeparator();
        fileMenu.add(closeItem);
        menuBar.add(fileMenu);

        return menuBar;
    }

    private void newFigScriptMacro() {
        int macroId = ++nextMacroId;
        RSyntaxTextArea editorArea = new RSyntaxTextArea(28, 100);
        editorArea.setSyntaxEditingStyle(SyntaxConstants.SYNTAX_STYLE_JAVA);
        editorArea.setCodeFoldingEnabled(true);
        editorArea.setAntiAliasingEnabled(true);
        editorArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        editorArea.setText("//@FigScript v=" + Fig_Space_.VERSION + "\n");
        editorArea.setCaretPosition(editorArea.getText().length());
        RTextScrollPane scrollPane = new RTextScrollPane(editorArea);
        scrollPane.setFoldIndicatorEnabled(true);
        EditorTabState tab = new EditorTabState(-1, "", "", "", editorArea,
                scrollPane, "FigScript Macro " + macroId, false);
        tab.figScriptMacro = true;
        tabsByKey.put("macro::" + macroId, tab);
        tabbedPane.addTab(buildTabTitle(tab), scrollPane);
        tabbedPane.setSelectedComponent(scrollPane);
        editorArea.requestFocusInWindow();
    }

    private void updateFileActions() {
        EditorTabState tab = getActiveTab();
        boolean enabled = tab != null && tab.figScriptMacro;
        runMacroAction.setEnabled(enabled);
        openAction.setEnabled(true);
        saveAction.setEnabled(enabled);
        saveAsAction.setEnabled(enabled);
    }

    private void openFromFile() {
        EditorTabState activeTab = getActiveTab();
        JFileChooser chooser = new JFileChooser();
        if (activeTab != null && activeTab.currentFile != null) {
            chooser.setSelectedFile(activeTab.currentFile);
        }
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION || chooser.getSelectedFile() == null) {
            return;
        }

        File selected = chooser.getSelectedFile();
        try (BufferedReader reader = new BufferedReader(new FileReader(selected))) {
            StringBuilder content = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                content.append(line).append('\n');
            }
            newFigScriptMacro();
            EditorTabState openedTab = getActiveTab();
            openedTab.editorArea.setText(content.toString());
            openedTab.editorArea.setCaretPosition(0);
            openedTab.currentFile = selected;
            updateTabTitle(openedTab);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this,
                    "Could not open file:\n" + ex.getMessage(),
                    "Open Failed",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private void saveToFile(boolean forceChooseFile) {
        EditorTabState activeTab = getActiveTab();
        if (activeTab == null || !activeTab.figScriptMacro) {
            return;
        }

        File target = activeTab.currentFile;
        if (forceChooseFile || target == null) {
            JFileChooser chooser = new JFileChooser();
            if (target != null) {
                chooser.setSelectedFile(target);
            }
            if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION || chooser.getSelectedFile() == null) {
                return;
            }
            target = chooser.getSelectedFile();
        }

        try (FileWriter writer = new FileWriter(target)) {
            writer.write(activeTab.editorArea.getText());
            activeTab.currentFile = target;
            updateTabTitle(activeTab);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this,
                    "Could not save file:\n" + ex.getMessage(),
                    "Save Failed",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private void updateActiveTab(boolean renderAfterUpdate) {
        EditorTabState activeTab = getActiveTab();
        if (activeTab == null || activeTab.figScriptMacro || activeTab.readOnly || callbacks == null) {
            return;
        }

        String code = activeTab.editorArea.getText();
        callbacks.onUpdateRequested(activeTab.panelItemId, activeTab.propertyKey, code);
        if (renderAfterUpdate) {
            callbacks.onRenderRequested(activeTab.panelItemId, activeTab.propertyKey, code);
        }
    }

    private void upsertAndSelectTab(int panelItemId,
            String panelType,
            String propertyKey,
            String propertyLabel,
            String initialText,
            String syntaxStyle) {
        String tabKey = tabKey(panelItemId, propertyKey);
        EditorTabState existing = tabsByKey.get(tabKey);
        if (existing == null) {
            RSyntaxTextArea editorArea = new RSyntaxTextArea(28, 100);
            editorArea.setCodeFoldingEnabled(true);
            editorArea.setAntiAliasingEnabled(true);
            editorArea.setSyntaxEditingStyle(
                    syntaxStyle == null || syntaxStyle.trim().isEmpty() ? SYNTAX_PLAIN_TEXT : syntaxStyle);
            editorArea.setText(initialText == null ? "" : initialText);
            editorArea.setCaretPosition(0);
            editorArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));

            RTextScrollPane scrollPane = new RTextScrollPane(editorArea);
            scrollPane.setFoldIndicatorEnabled(true);

            EditorTabState created = new EditorTabState(
                    panelItemId,
                    panelType == null ? "" : panelType,
                    propertyKey == null ? "" : propertyKey,
                    propertyLabel == null ? "Code" : propertyLabel,
                    editorArea,
                    scrollPane,
                    null,
                    false);
            tabsByKey.put(tabKey, created);
            tabbedPane.addTab(buildTabTitle(created), scrollPane);
            tabbedPane.setSelectedComponent(scrollPane);
            return;
        }

        tabbedPane.setSelectedComponent(existing.scrollPane);
    }

    private void upsertAndSelectInfoTab(int panelItemId, String tabTitle, String information) {
        String propertyKey = "_about_panel";
        String tabKey = tabKey(panelItemId, propertyKey);
        EditorTabState existing = tabsByKey.get(tabKey);
        if (existing != null) {
            existing.customTitle = tabTitle;
            existing.editorArea.setText(information == null ? "" : information);
            existing.editorArea.setCaretPosition(0);
            updateTabTitle(existing);
            tabbedPane.setSelectedComponent(existing.scrollPane);
            return;
        }

        RSyntaxTextArea editorArea = new RSyntaxTextArea(28, 100);
        editorArea.setAntiAliasingEnabled(true);
        editorArea.setSyntaxEditingStyle(SYNTAX_PLAIN_TEXT);
        editorArea.setText(information == null ? "" : information);
        editorArea.setCaretPosition(0);
        editorArea.setEditable(false);
        editorArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        RTextScrollPane scrollPane = new RTextScrollPane(editorArea);

        EditorTabState created = new EditorTabState(
                panelItemId, "", propertyKey, "About panel", editorArea, scrollPane, tabTitle, true);
        tabsByKey.put(tabKey, created);
        tabbedPane.addTab(buildTabTitle(created), scrollPane);
        tabbedPane.setSelectedComponent(scrollPane);
    }

    private void selectTabForPanelInternal(int panelItemId) {
        EditorTabState tab = null;
        for (EditorTabState candidate : tabsByKey.values()) {
            if (candidate.panelItemId == panelItemId) {
                tab = candidate;
                break;
            }
        }
        if (tab == null) {
            return;
        }

        suppressTabSelectionCallback = true;
        try {
            tabbedPane.setSelectedComponent(tab.scrollPane);
        } finally {
            suppressTabSelectionCallback = false;
        }
    }

    private EditorTabState getActiveTab() {
        java.awt.Component selected = tabbedPane.getSelectedComponent();
        if (selected == null) {
            return null;
        }
        for (EditorTabState tab : tabsByKey.values()) {
            if (tab.scrollPane == selected) {
                return tab;
            }
        }
        return null;
    }

    private void updateTabTitle(EditorTabState tab) {
        int index = tabbedPane.indexOfComponent(tab.scrollPane);
        if (index >= 0) {
            tabbedPane.setTitleAt(index, buildTabTitle(tab));
        }
    }

    private String buildTabTitle(EditorTabState tab) {
        if (tab.figScriptMacro && tab.currentFile != null) {
            return tab.currentFile.getName();
        }
        if (tab.customTitle != null && !tab.customTitle.trim().isEmpty()) {
            return tab.customTitle;
        }
        String base = "#" + tab.panelItemId + " " + tab.panelType + " [" + tab.propertyLabel + "]";
        String suffix = tab.currentFile == null ? "" : " *";
        return base + suffix;
    }

    private String tabKey(int panelItemId, String propertyKey) {
        return Integer.toString(panelItemId) + "::" + (propertyKey == null ? "" : propertyKey.trim());
    }

    private static final class EditorTabState {
        private final int panelItemId;
        private final String panelType;
        private final String propertyKey;
        private final String propertyLabel;
        private final RSyntaxTextArea editorArea;
        private final RTextScrollPane scrollPane;
        private String customTitle;
        private final boolean readOnly;
        private File currentFile;
        private boolean figScriptMacro;

        private EditorTabState(int panelItemId,
                String panelType,
                String propertyKey,
                String propertyLabel,
                RSyntaxTextArea editorArea,
                RTextScrollPane scrollPane,
                String customTitle,
                boolean readOnly) {
            this.panelItemId = panelItemId;
            this.panelType = panelType;
            this.propertyKey = propertyKey;
            this.propertyLabel = propertyLabel;
            this.editorArea = editorArea;
            this.scrollPane = scrollPane;
            this.customTitle = customTitle;
            this.readOnly = readOnly;
        }
    }
}
