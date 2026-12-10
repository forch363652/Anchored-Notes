package com.theblind.privatenotes.ui;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.search.FilenameIndex;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.theblind.privatenotes.core.NoteFile;
import com.theblind.privatenotes.core.PrivateNotesFactory;
import com.theblind.privatenotes.core.service.NoteFileService;
import com.theblind.privatenotes.core.util.PrivateNotesUtil;

import javax.swing.*;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableRowSorter;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.*;
import java.io.File;
import java.util.List;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 当前项目全部私人注释列表，支持关键字搜索、双击跳转、复制、删除、恢复孤立注释。
 */
public class NotesListPanel extends JPanel implements Disposable {

    private static final String[] COLUMNS = {"文件", "行", "私人注释", "代码"};

    private final Project project;
    private final NoteFileService noteFileService = PrivateNotesFactory.getNoteFileService();
    private final SearchTextField searchField = new SearchTextField(false);
    private final RowsModel model = new RowsModel();
    private final JBTable table = new JBTable(model) {
        @Override
        public String getToolTipText(MouseEvent e) {
            int viewRow = rowAtPoint(e.getPoint());
            if (viewRow < 0) {
                return null;
            }
            Row row = model.rows.get(convertRowIndexToModel(viewRow));
            return "<html><b>" + StringUtil.escapeXmlEntities(row.relativePath) + "</b><br>"
                    + StringUtil.escapeXmlEntities(row.note).replace("\n", "<br>") + "</html>";
        }
    };
    private final TableRowSorter<RowsModel> sorter = new TableRowSorter<>(model);
    private final JBLabel status = new JBLabel();
    private final AtomicInteger generation = new AtomicInteger();
    private final Timer refreshTimer = new Timer(400, e -> reload());
    private final Runnable changeListener = () -> SwingUtilities.invokeLater(refreshTimer::restart);

    public NotesListPanel(Project project) {
        super(new BorderLayout());
        this.project = project;
        refreshTimer.setRepeats(false);

        JButton refresh = new JButton(AllIcons.Actions.Refresh);
        refresh.setToolTipText("刷新");
        refresh.addActionListener(e -> reload());
        searchField.getTextEditor().getEmptyText().setText("搜索注释内容 / 文件名 / 代码，多个关键字用空格分隔");
        searchField.addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                applyFilter();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                applyFilter();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                applyFilter();
            }
        });
        JPanel top = new JPanel(new BorderLayout(JBUI.scale(4), 0));
        top.setBorder(JBUI.Borders.empty(4));
        top.add(searchField, BorderLayout.CENTER);
        top.add(refresh, BorderLayout.EAST);

        table.setRowSorter(sorter);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getColumnModel().getColumn(0).setPreferredWidth(JBUI.scale(180));
        table.getColumnModel().getColumn(1).setPreferredWidth(JBUI.scale(60));
        table.getColumnModel().getColumn(1).setMaxWidth(JBUI.scale(90));
        table.getColumnModel().getColumn(2).setPreferredWidth(JBUI.scale(360));
        table.getColumnModel().getColumn(3).setPreferredWidth(JBUI.scale(300));
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
                    navigate(selected());
                }
            }

            @Override
            public void mousePressed(MouseEvent e) {
                popup(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                popup(e);
            }
        });
        table.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "pn.navigate");
        table.getActionMap().put("pn.navigate", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                navigate(selected());
            }
        });

        status.setBorder(JBUI.Borders.empty(2, 6));
        status.setForeground(UIUtil.getContextHelpForeground());

        add(top, BorderLayout.NORTH);
        add(new JBScrollPane(table), BorderLayout.CENTER);
        add(status, BorderLayout.SOUTH);

        noteFileService.addChangeListener(changeListener);
        addHierarchyListener(e -> {
            if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && isShowing()) {
                reload();
            }
        });
        reload();
    }

    @Override
    public void dispose() {
        noteFileService.removeChangeListener(changeListener);
        refreshTimer.stop();
    }

    // ------------------------------------------------------------------ 数据

    static class Row {
        VirtualFile file;
        String path;
        String relativePath;
        /**
         * 0 基行号；孤立注释为其最后所在行
         */
        int line;
        String note;
        String code;
        NoteFile.Orphan orphan;
        String searchText;
    }

    static class RowsModel extends AbstractTableModel {
        List<Row> rows = new ArrayList<>();

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return COLUMNS.length;
        }

        @Override
        public String getColumnName(int column) {
            return COLUMNS[column];
        }

        @Override
        public Class<?> getColumnClass(int columnIndex) {
            return columnIndex == 1 ? Integer.class : String.class;
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            Row row = rows.get(rowIndex);
            switch (columnIndex) {
                case 0:
                    return row.file.getName();
                case 1:
                    return row.line + 1;
                case 2:
                    return (row.orphan != null ? "[待恢复] " : "") + row.note.replace("\n", " ⏎ ");
                default:
                    return row.code;
            }
        }
    }

    private void reload() {
        int gen = generation.incrementAndGet();
        status.setText("加载中...");
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            int[] otherVersions = {0};
            List<Row> rows;
            try {
                rows = collect(otherVersions);
            } catch (Throwable e) {
                rows = Collections.emptyList();
            }
            List<Row> result = rows;
            SwingUtilities.invokeLater(() -> {
                if (gen != generation.get() || project.isDisposed()) {
                    return;
                }
                Row keep = selected();
                model.rows = result;
                model.fireTableDataChanged();
                applyFilter();
                if (keep != null) {
                    reselect(keep);
                }
                updateStatus(otherVersions[0]);
            });
        });
    }

    private List<Row> collect(int[] otherVersions) {
        String basePath = project.getBasePath();
        List<Row> rows = new ArrayList<>();
        for (NoteFile nf : noteFileService.loadAll()) {
            if (project.isDisposed()) {
                break;
            }
            VirtualFile file = resolve(nf, basePath);
            if (file == null) {
                if (nf.getFilePath() != null && basePath != null && nf.getFilePath().startsWith(basePath)) {
                    otherVersions[0] += nf.getNodeSize();
                }
                continue;
            }
            String path = file.getCanonicalPath();
            String relativePath = basePath != null && path.startsWith(basePath + "/")
                    ? path.substring(basePath.length() + 1) : path;
            List<String> lines = lines(file);
            if (nf.getNotes() != null) {
                for (Map.Entry<Integer, String> e : nf.getNotes().entrySet()) {
                    int line = e.getKey();
                    String code = line < lines.size() ? lines.get(line).trim() : StringUtil.notNullize(nf.getAnchor(line));
                    rows.add(row(file, path, relativePath, line, e.getValue(), code, null));
                }
            }
            if (nf.getOrphans() != null) {
                for (NoteFile.Orphan o : nf.getOrphans()) {
                    rows.add(row(file, path, relativePath, Math.max(0, o.getLastLine()), o.getContent(),
                            "(已删除) " + StringUtil.notNullize(o.getAnchor()), o));
                }
            }
        }
        rows.sort(Comparator.comparing((Row r) -> r.relativePath).thenComparingInt(r -> r.orphan == null ? 0 : 1)
                .thenComparingInt(r -> r.line));
        return rows;
    }

    private static Row row(VirtualFile file, String path, String relativePath, int line, String note, String code,
                           NoteFile.Orphan orphan) {
        Row row = new Row();
        row.file = file;
        row.path = path;
        row.relativePath = relativePath;
        row.line = line;
        row.note = StringUtil.notNullize(note);
        row.code = code;
        row.orphan = orphan;
        row.searchText = (relativePath + "\n" + row.note + "\n" + code).toLowerCase(Locale.ROOT);
        return row;
    }

    /**
     * 找到注释对应的、属于当前项目且内容版本一致的源文件
     */
    private VirtualFile resolve(NoteFile nf, String basePath) {
        if (nf.getFileName() == null || nf.getVersion() == null) {
            return null;
        }
        Collection<VirtualFile> candidates;
        if (nf.getFilePath() != null) {
            VirtualFile file = LocalFileSystem.getInstance().findFileByPath(nf.getFilePath());
            candidates = file == null ? Collections.emptyList() : Collections.singletonList(file);
        } else if (!DumbService.isDumb(project)) {
            // 旧数据没有记录路径，按文件名在项目中查找
            candidates = ReadAction.compute(() -> project.isDisposed() ? Collections.<VirtualFile>emptyList()
                    : FilenameIndex.getVirtualFilesByName(nf.getFileName(), GlobalSearchScope.projectScope(project)));
        } else {
            candidates = Collections.emptyList();
        }
        for (VirtualFile file : candidates) {
            if (!file.isValid() || file.getCanonicalPath() == null || !inProject(file, basePath)) {
                continue;
            }
            try {
                String version = noteFileService.generateVersionByCache(new File(file.getCanonicalPath()), file);
                if (nf.getVersion().equals(version)) {
                    return file;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private boolean inProject(VirtualFile file, String basePath) {
        if (basePath != null && file.getPath().startsWith(basePath + "/")) {
            return true;
        }
        return ReadAction.compute(() -> !project.isDisposed() && ProjectFileIndex.getInstance(project).isInContent(file));
    }

    private static List<String> lines(VirtualFile file) {
        try {
            String text = ReadAction.compute(() -> {
                Document document = FileDocumentManager.getInstance().getCachedDocument(file);
                return document != null ? document.getText() : VfsUtilCore.loadText(file);
            });
            return Arrays.asList(text.split("\n", -1));
        } catch (Throwable e) {
            return Collections.emptyList();
        }
    }

    // ------------------------------------------------------------------ 搜索

    private void applyFilter() {
        String[] keywords = searchField.getText().trim().toLowerCase(Locale.ROOT).split("\\s+");
        if (keywords.length == 1 && keywords[0].isEmpty()) {
            sorter.setRowFilter(null);
        } else {
            sorter.setRowFilter(new RowFilter<RowsModel, Integer>() {
                @Override
                public boolean include(Entry<? extends RowsModel, ? extends Integer> entry) {
                    String text = model.rows.get(entry.getIdentifier()).searchText;
                    for (String k : keywords) {
                        if (!text.contains(k)) {
                            return false;
                        }
                    }
                    return true;
                }
            });
        }
        updateStatus(-1);
    }

    private int lastOtherVersions;

    private void updateStatus(int otherVersions) {
        if (otherVersions >= 0) {
            lastOtherVersions = otherVersions;
        }
        long orphans = model.rows.stream().filter(r -> r.orphan != null).count();
        StringBuilder sb = new StringBuilder();
        if (sorter.getRowFilter() != null) {
            sb.append("匹配 ").append(table.getRowCount()).append(" / ");
        }
        sb.append("共 ").append(model.rows.size()).append(" 条");
        if (orphans > 0) {
            sb.append("，其中 ").append(orphans).append(" 条[待恢复]：所在代码行已被删除，代码行恢复后会自动归位，也可右键手动恢复");
        }
        if (lastOtherVersions > 0) {
            sb.append("；另有 ").append(lastOtherVersions).append(" 条属于文件的其他内容版本（如其他分支），切回后可见");
        }
        status.setText(sb.toString());
    }

    // ------------------------------------------------------------------ 操作

    private Row selected() {
        int viewRow = table.getSelectedRow();
        return viewRow < 0 ? null : model.rows.get(table.convertRowIndexToModel(viewRow));
    }

    private void reselect(Row keep) {
        for (int i = 0; i < model.rows.size(); i++) {
            Row r = model.rows.get(i);
            if (r.path.equals(keep.path) && r.line == keep.line && Objects.equals(r.note, keep.note)) {
                int view = table.convertRowIndexToView(i);
                if (view >= 0) {
                    table.getSelectionModel().setSelectionInterval(view, view);
                }
                return;
            }
        }
    }

    private void navigate(Row row) {
        if (row == null || !row.file.isValid()) {
            return;
        }
        new OpenFileDescriptor(project, row.file, row.line, 0).navigate(true);
    }

    private void popup(MouseEvent e) {
        if (!e.isPopupTrigger()) {
            return;
        }
        int viewRow = table.rowAtPoint(e.getPoint());
        if (viewRow < 0) {
            return;
        }
        table.getSelectionModel().setSelectionInterval(viewRow, viewRow);
        Row row = selected();
        JPopupMenu menu = new JPopupMenu();
        menu.add(item("跳转到代码", () -> navigate(row)));
        menu.add(item("复制注释", () -> CopyPasteManager.getInstance().setContents(new StringSelection(row.note))));
        if (row.orphan != null) {
            menu.add(item("恢复到编辑器光标所在行", () -> restoreOrphan(row)));
        }
        menu.addSeparator();
        menu.add(item("删除", () -> delete(row)));
        menu.show(table, e.getX(), e.getY());
    }

    private static JMenuItem item(String text, Runnable runnable) {
        JMenuItem item = new JMenuItem(text);
        item.addActionListener(e -> runnable.run());
        return item;
    }

    private void delete(Row row) {
        if (Messages.showYesNoDialog(project, "删除这条私人注释？\n\n" + StringUtil.shortenTextWithEllipsis(row.note, 200, 0),
                "Anchored Notes", Messages.getQuestionIcon()) != Messages.YES) {
            return;
        }
        try {
            if (row.orphan != null) {
                noteFileService.removeOrphan(row.path, row.orphan, row.file);
            } else {
                noteFileService.delNote(row.path, row.line, row.file);
            }
        } catch (Exception ex) {
            PrivateNotesUtil.errLog(ex, project);
        }
        reload();
    }

    private void restoreOrphan(Row row) {
        Editor editor = FileEditorManager.getInstance(project).getSelectedTextEditor();
        VirtualFile current = editor == null ? null : FileDocumentManager.getInstance().getFile(editor.getDocument());
        if (current == null || !row.file.equals(current)) {
            Messages.showInfoMessage(project, "请先在编辑器中打开 " + row.file.getName() + "，并把光标放到要恢复到的那一行。",
                    "Anchored Notes");
            navigate(row);
            return;
        }
        int line = editor.getDocument().getLineNumber(editor.getCaretModel().getOffset());
        try {
            noteFileService.restoreOrphan(row.path, row.orphan, line, row.file);
        } catch (IllegalStateException ex) {
            Messages.showWarningDialog(project, ex.getMessage(), "Anchored Notes");
        } catch (Exception ex) {
            PrivateNotesUtil.errLog(ex, project);
        }
        reload();
    }
}
