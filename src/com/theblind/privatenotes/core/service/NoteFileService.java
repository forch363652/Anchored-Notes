package com.theblind.privatenotes.core.service;

import com.theblind.privatenotes.core.NoteFile;

import java.io.File;
import java.util.List;

/**
 * 私人注释存储服务。
 * <p>
 * 各方法的 params[0] 为“版本来源”：文件内容 byte[] 或 VirtualFile（磁盘上不存在该文件时，
 * 例如 jar 中的源码，用它计算内容版本）。
 */
public interface NoteFileService {

    NoteFile get(File file, Object... params) throws Exception;

    NoteFile get(String path, Object... params) throws Exception;

    String getNote(File file, int lineNumber, Object... params) throws Exception;

    String getNote(String path, int lineNumber, Object... params) throws Exception;

    boolean exist(File file, Object... params);

    boolean exist(String path, Object... params);

    boolean noteExist(File file, int lineNumber, Object... params) throws Exception;

    boolean noteExist(String path, int lineNumber, Object... params) throws Exception;

    void saveNote(NoteFile noteFile) throws Exception;

    void saveNote(String path, int lineNumber, String note, Object... params) throws Exception;

    void saveNote(File file, int lineNumber, String note, Object... params) throws Exception;

    void saveNote(List<NoteFile> noteFileList);

    void delNote(String path, int lineNumber, Object... params) throws Exception;

    void delNote(File file, int lineNumber, Object... params) throws Exception;

    void delNoteFile(NoteFile noteFile) throws Exception;

    void loadCache(String path, Object... params) throws Exception;

    void removeCache(String path, Object... params) throws Exception;

    void wrapDownNote(String path, int lineNumber, Object... params) throws Exception;

    void continueToWrapDown(String path, int lineNumber, int wrapCount, Object... params) throws Exception;

    void continueToWrapUp(String path, int lineNumber, int wrapCount, Object... params) throws Exception;


    void updateVersion(String path, Object... params) throws Exception;

    void updateFileName(String nowPath, String oldFileName, Object... params) throws Exception;

    String generateVersion(boolean cacheInvalid, Object... params) throws Exception;

    String generateVersionByCache(Object... params) throws Exception;

    void removeCache(long lastTime);

    /**
     * 文档内容变化时，根据变化区域前后的行文本重新计算注释行号
     */
    void applyDocumentChange(String path, Object versionSource, int startLine, int oldEndLine,
                             List<String> oldLines, List<String> newLines) throws Exception;

    /**
     * 同上；newDoc 为修改后的完整文档（可为 null），用于刷新注释上下文
     */
    void applyDocumentChange(String path, Object versionSource, int startLine, int oldEndLine,
                             List<String> oldLines, List<String> newLines, List<String> newDoc) throws Exception;

    /**
     * 用文件当前全部行内容校验/修正注释位置，并尝试恢复孤立注释
     */
    void realign(String path, Object versionSource, List<String> lines) throws Exception;

    /**
     * 读取存储目录下的全部注释文件（只读快照）
     */
    List<NoteFile> loadAll();

    void removeOrphan(String path, NoteFile.Orphan orphan, Object... params) throws Exception;

    void restoreOrphan(String path, NoteFile.Orphan orphan, int lineNumber, Object... params) throws Exception;

    void addChangeListener(Runnable listener);

    void removeChangeListener(Runnable listener);

}
