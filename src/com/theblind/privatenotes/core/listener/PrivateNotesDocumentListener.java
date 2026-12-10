package com.theblind.privatenotes.core.listener;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.theblind.privatenotes.core.NoteFile;
import com.theblind.privatenotes.core.PrivateNotesFactory;
import com.theblind.privatenotes.core.service.NoteFileService;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.List;

/**
 * 文档修改时同步注释行号。
 * <p>
 * 在修改发生前取出受影响区域 [startLine, oldEndLine] 的完整行文本，并据此构造修改后的区域文本，
 * 然后对这两段做行级 diff 来计算注释的新行号（见 LineTracker）。
 * 回滚、切分支导致的文档重载也是一次文档修改，同样走这里。
 */
public class PrivateNotesDocumentListener implements DocumentListener {

    NoteFileService noteFileService = PrivateNotesFactory.getNoteFileService();

    @Override
    public void beforeDocumentChange(@NotNull DocumentEvent event) {
        try {
            Document document = event.getDocument();
            VirtualFile virtualFile = FileDocumentManager.getInstance().getFile(document);
            if (virtualFile == null || virtualFile.getCanonicalPath() == null) {
                return;
            }
            String path = virtualFile.getCanonicalPath();
            NoteFile noteFile = noteFileService.get(path, virtualFile);
            if (noteFile == null || noteFile.isEmpty()) {
                return;
            }

            int offset = event.getOffset();
            int oldLength = event.getOldLength();
            int startLine = document.getLineNumber(offset);
            int oldEndLine = document.getLineNumber(offset + oldLength);
            int regionStart = document.getLineStartOffset(startLine);
            int regionEnd = document.getLineEndOffset(oldEndLine);

            CharSequence text = document.getImmutableCharSequence();
            String oldRegion = text.subSequence(regionStart, regionEnd).toString();
            String newRegion = oldRegion.substring(0, offset - regionStart)
                    + event.getNewFragment()
                    + oldRegion.substring(offset + oldLength - regionStart);
            // 修改后的完整文档，用于刷新注释上下文（只对有注释的文件计算）
            String newDoc = text.subSequence(0, offset) + event.getNewFragment().toString()
                    + text.subSequence(offset + oldLength, text.length());

            noteFileService.applyDocumentChange(path, virtualFile, startLine, oldEndLine,
                    split(oldRegion), split(newRegion), split(newDoc));
        } catch (Throwable e) {
            // 不能影响正常编辑
        }
    }

    static List<String> split(String text) {
        return Arrays.asList(text.split("\n", -1));
    }

}
