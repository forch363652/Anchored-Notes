package com.theblind.privatenotes.core.listener;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorManagerEvent;
import com.intellij.openapi.fileEditor.FileEditorManagerListener;
import com.intellij.openapi.vfs.VirtualFile;
import com.theblind.privatenotes.core.PrivateNotesFactory;
import com.theblind.privatenotes.core.service.NoteFileService;
import com.theblind.privatenotes.core.util.IdeaApiUtil;
import org.jetbrains.annotations.NotNull;

/**
 * 打开/切换文件时，用文件当前内容校验注释位置。
 * 用于修正 IDE 之外（或文档未加载时）发生的文件变化，并恢复可以恢复的孤立注释。
 */
public class PrivateNotesFileEditorManagerListener implements FileEditorManagerListener {

    NoteFileService noteFileService = PrivateNotesFactory.getNoteFileService();

    @Override
    public void fileOpened(@NotNull FileEditorManager source, @NotNull VirtualFile file) {
        realign(file);
    }

    @Override
    public void fileClosed(@NotNull FileEditorManager source, @NotNull VirtualFile file) {

    }

    @Override
    public void selectionChanged(@NotNull FileEditorManagerEvent event) {
        realign(event.getNewFile());
    }

    private void realign(VirtualFile file) {
        if (file == null || file.isDirectory() || file.getCanonicalPath() == null) {
            return;
        }
        try {
            Document document = FileDocumentManager.getInstance().getDocument(file);
            if (document == null) {
                return;
            }
            noteFileService.realign(file.getCanonicalPath(), file, IdeaApiUtil.lines(document));
        } catch (Throwable e) {
            // ignore
        }
    }
}
