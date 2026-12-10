package com.theblind.privatenotes.core.util;

import cn.hutool.core.thread.ThreadUtil;
import com.intellij.notification.*;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.CaretModel;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.SelectionModel;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.*;
import com.intellij.openapi.util.IconLoader;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;

public class IdeaApiUtil {


    public static void showBalloon(JComponent jComponent, String title, JBPopupListener jbPopupListener, Editor editor) {
        IdeaApiUtil.showBalloon(jComponent, title, jbPopupListener, true, true, editor);
    }


    public static JBPopup showComponent(JComponent body, JComponent focusComponent, String title, Icon cancelIcon) {
        ComponentPopupBuilder componentPopupBuilder = JBPopupFactory.getInstance().createComponentPopupBuilder(body, focusComponent);
        JBPopup popup = componentPopupBuilder.setCancelKeyEnabled(true)
                .setCancelOnOtherWindowOpen(false)
                .setCancelOnWindowDeactivation(false)
                .setTitle(title)
                .setMinSize(new Dimension(200, 200))
                .setCancelButton(new IconButton("关闭", cancelIcon))
                .setResizable(true)
                .setRequestFocus(true)
                .setCancelOnClickOutside(false)
                .setShowBorder(false)
                .setMovable(true).createPopup();
        return popup;
    }

    public static void showComponent(String title, JComponent body, JComponent focusComponent, Editor editor, Icon cancelIcon) {
        JBPopup jbPopup = showComponent(body, focusComponent, title, cancelIcon);
        jbPopup.showInBestPositionFor(editor);
    }

    public static void showBalloon(JComponent jComponent, String title, JBPopupListener jbPopupListener, boolean hideOnClickOutside, boolean dialogMode, Editor editor) {
        JBPopupFactory popupFactory = JBPopupFactory.getInstance();
        Balloon balloon = popupFactory.createDialogBalloonBuilder(jComponent, title)
                .setHideOnClickOutside(hideOnClickOutside)
                .setHideOnKeyOutside(true)
                .setDialogMode(dialogMode)
                .createBalloon();
        balloon.addListener(jbPopupListener);
        balloon.show(popupFactory.guessBestPopupLocation(editor), Balloon.Position.below);
    }

    public static Integer getSelLineNumber(@NotNull Editor editor) {

        return editor.getDocument().getLineNumber(editor.getCaretModel().getOffset());
    }

    public static byte[] getBytes(@NotNull VirtualFile virtualFile) throws IOException {
        return virtualFile.contentsToByteArray();
    }

    /**
     * 取源文件当前的全部行文本（优先取编辑器中的内容），取不到返回 null
     */
    public static List<String> linesOf(String path) {
        try {
            return ReadAction.compute(() -> {
                VirtualFile file = LocalFileSystem.getInstance().findFileByPath(path);
                if (file == null) {
                    return null;
                }
                Document document = FileDocumentManager.getInstance().getDocument(file);
                return document == null ? null : lines(document);
            });
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * 源文件的文档是否已加载到内存。已加载的文档在文件变化时会被重新载入，
     * 注释行号会随文档修改事件精确更新；未加载时只能等打开文件时按锚点重新定位。
     * 判断失败时按“未加载”处理（更保守）。
     */
    public static boolean isDocumentLoaded(String path) {
        try {
            VirtualFile file = LocalFileSystem.getInstance().findFileByPath(path);
            return file != null && FileDocumentManager.getInstance().getCachedDocument(file) != null;
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * 取源文件某一行当前的文本（优先取编辑器中的内容），取不到返回 null
     */
    public static String lineText(String path, int lineNumber) {
        try {
            return ReadAction.compute(() -> {
                VirtualFile file = LocalFileSystem.getInstance().findFileByPath(path);
                if (file == null) {
                    return null;
                }
                Document document = FileDocumentManager.getInstance().getDocument(file);
                if (document == null || lineNumber < 0 || lineNumber >= document.getLineCount()) {
                    return null;
                }
                return document.getText(new TextRange(document.getLineStartOffset(lineNumber),
                        document.getLineEndOffset(lineNumber)));
            });
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * 文档全部行文本
     */
    public static List<String> lines(@NotNull Document document) {
        return Arrays.asList(document.getImmutableCharSequence().toString().split("\n", -1));
    }


    /**
     * 通知
     *
     * @param content 通知内容
     * @param type    warning,info,error
     */

    public static void showNotification(String content, NotificationType type, Project project) {
        //BALLOON：自动消失 NotificationGroup
        Notification notification = new Notification("PNGroup", "Anchored Notes", content, type);
        ThreadUtil.execute(() -> {
            Notifications.Bus.notify(notification, project);
        });
    }

    public static void showErrNotification(String content, Project project) {
        showNotification(content, NotificationType.ERROR, project);
    }

    public static void showInfoNotification(String content, Project project) {
        showNotification(content, NotificationType.INFORMATION, project);
    }


    /**
     * 颜色选择
     *
     * @param placement 选择器放置位置
     * @param lc        需要监听的组件
     */
    public static void chooseColorListener(JComponent placement, JComponent lc) {
        lc.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(final MouseEvent e) {
                final Color chooseColor = JColorChooser.showDialog(
                        placement, "Choose color", lc.getForeground());

                if (null != chooseColor)
                    lc.setForeground(chooseColor);
            }
        });
    }


    public static void to(Project project, VirtualFile mapperFile, Integer lineNumber) {
        OpenFileDescriptor openFileDescriptor = new OpenFileDescriptor(project, mapperFile);
        Editor editor = FileEditorManager.getInstance(project).openTextEditor(openFileDescriptor, true);

        CaretModel caretModel = editor.getCaretModel();
        LogicalPosition logicalPosition = caretModel.getLogicalPosition();
        logicalPosition.leanForward(true);
        LogicalPosition logical = new LogicalPosition(lineNumber, logicalPosition.column);
        caretModel.moveToLogicalPosition(logical);
        SelectionModel selectionModel = editor.getSelectionModel();
        selectionModel.selectLineAtCaret();
    }
}
