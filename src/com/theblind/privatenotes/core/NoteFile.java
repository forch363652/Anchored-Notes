package com.theblind.privatenotes.core;


import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 一个源文件（某个内容版本）对应的全部私人注释。
 * <p>
 * 新增字段均向后兼容：旧版本写出的 JSON 没有这些字段，读取后为 null。
 */
public class NoteFile {

    private String version;
    private String fileName;
    private String fileSimpleName;
    private String fileType;
    /**
     * 行号(0 基) -> 注释内容
     */
    private Map<Integer, String> notes;

    /**
     * 行号(0 基) -> 该行代码 trim 后的文本，用于在行号失效时重新定位注释
     */
    private Map<Integer, String> anchors;

    /**
     * 所在代码行被删除的注释，保留下来；当相同代码行重新出现（如回滚）时自动恢复
     */
    private List<Orphan> orphans;

    /**
     * 行号(0 基) -> 该行上下的代码（上下文），用于区分重复代码行、定位 "}" 这类到处都有的行
     */
    private Map<Integer, Context> contexts;

    /**
     * 注释在文档未加载时从其它内容版本迁移而来（例如 IDE 关闭时切换分支），行号还没有按当前内容校验过。
     * 为 true 时，没有锚点的旧注释无法可靠定位，校验时转为待恢复而不是绑定到当前行。
     */
    private Boolean migrated;

    /**
     * 最近一次关联的源文件绝对路径，用于注释列表面板跳转
     */
    private String filePath;


    /**
     * 某一行上方、下方最近的若干行有意义代码（trim 后），离该行最近的排在前面
     */
    public static class Context {
        private List<String> before;
        private List<String> after;

        public Context() {
        }

        public Context(List<String> before, List<String> after) {
            this.before = before;
            this.after = after;
        }

        public List<String> getBefore() {
            return before == null ? new ArrayList<>() : before;
        }

        public List<String> getAfter() {
            return after == null ? new ArrayList<>() : after;
        }

        public int size() {
            return getBefore().size() + getAfter().size();
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Context)) {
                return false;
            }
            Context c = (Context) o;
            return getBefore().equals(c.getBefore()) && getAfter().equals(c.getAfter());
        }

        @Override
        public int hashCode() {
            return Objects.hash(getBefore(), getAfter());
        }
    }


    public static class Orphan {
        private String content;
        private String anchor;
        private Context context;
        private int lastLine;
        private long time;

        public Orphan() {
        }

        public Orphan(String content, String anchor, int lastLine) {
            this(content, anchor, lastLine, null);
        }

        public Orphan(String content, String anchor, int lastLine, Context context) {
            this.content = content;
            this.anchor = anchor;
            this.lastLine = lastLine;
            this.context = context;
            this.time = System.currentTimeMillis();
        }

        public String getContent() {
            return content;
        }

        public String getAnchor() {
            return anchor;
        }

        public Context getContext() {
            return context;
        }

        public int getLastLine() {
            return lastLine;
        }

        public void setLastLine(int lastLine) {
            this.lastLine = lastLine;
        }

        public long getTime() {
            return time;
        }

        public boolean sameAs(Orphan o) {
            return o != null && lastLine == o.lastLine && time == o.time
                    && Objects.equals(content, o.content) && Objects.equals(anchor, o.anchor);
        }
    }


    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public String getFileSimpleName() {
        return fileSimpleName;
    }

    public void setFileSimpleName(String fileSimpleName) {
        this.fileSimpleName = fileSimpleName;
    }

    public String getFileType() {
        return fileType;
    }

    public void setFileType(String fileType) {
        this.fileType = fileType;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }

    public Map<Integer, String> getNotes() {
        return notes;
    }

    public void setNotes(Map<Integer, String> notes) {
        this.notes = notes;
    }

    public Map<Integer, String> getAnchors() {
        return anchors;
    }

    public void setAnchors(Map<Integer, String> anchors) {
        this.anchors = anchors;
    }

    public Map<Integer, Context> getContexts() {
        return contexts;
    }

    public void setContexts(Map<Integer, Context> contexts) {
        this.contexts = contexts;
    }

    public Context getContext(int lineNumber) {
        return contexts == null ? null : contexts.get(lineNumber);
    }

    public void setContext(int lineNumber, Context context) {
        if (contexts == null) {
            contexts = new HashMap<>();
        }
        if (context == null) {
            contexts.remove(lineNumber);
        } else {
            contexts.put(lineNumber, context);
        }
    }

    public boolean isMigrated() {
        return Boolean.TRUE.equals(migrated);
    }

    public void setMigrated(boolean migrated) {
        // false 时不写入字段，保持存储文件干净
        this.migrated = migrated ? Boolean.TRUE : null;
    }

    public List<Orphan> getOrphans() {
        return orphans;
    }

    public void setOrphans(List<Orphan> orphans) {
        this.orphans = orphans;
    }

    public List<Orphan> orphans() {
        if (orphans == null) {
            orphans = new ArrayList<>();
        }
        return orphans;
    }

    public String getFilePath() {
        return filePath;
    }

    public void setFilePath(String filePath) {
        this.filePath = filePath;
    }

    public String getNode(int lineNumber) {
        if (Objects.isNull(notes)) {
            return null;
        }
        return notes.get(lineNumber);
    }

    public String getAnchor(int lineNumber) {
        if (Objects.isNull(anchors)) {
            return null;
        }
        return anchors.get(lineNumber);
    }

    public void setAnchor(int lineNumber, String anchor) {
        if (Objects.isNull(anchors)) {
            anchors = new HashMap<>();
        }
        if (anchor == null) {
            anchors.remove(lineNumber);
        } else {
            anchors.put(lineNumber, anchor);
        }
    }

    public int getNodeSize() {
        return notes == null ? 0 : notes.size();
    }

    public int getOrphanSize() {
        return orphans == null ? 0 : orphans.size();
    }

    /**
     * 既没有注释也没有待恢复注释时，存储文件可以删除
     */
    public boolean isEmpty() {
        return getNodeSize() == 0 && getOrphanSize() == 0;
    }

    public void setNode(int lineNumber, String content) {
        if (Objects.isNull(notes)) {
            notes = new HashMap<>();
        }
        notes.put(lineNumber, content);
    }

    public void removeNode(int lineNumber) {
        if (Objects.nonNull(notes)) {
            notes.remove(lineNumber);
        }
        if (Objects.nonNull(anchors)) {
            anchors.remove(lineNumber);
        }
        if (Objects.nonNull(contexts)) {
            contexts.remove(lineNumber);
        }
    }

}
