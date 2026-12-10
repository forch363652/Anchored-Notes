package com.theblind.privatenotes.core.service.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.crypto.digest.MD5;
import com.intellij.openapi.vfs.VirtualFile;
import com.theblind.privatenotes.core.Config;
import com.theblind.privatenotes.core.NoteFile;
import com.theblind.privatenotes.core.PrivateNotesFactory;
import com.theblind.privatenotes.core.service.ConfigService;
import com.theblind.privatenotes.core.service.NoteFileService;
import com.theblind.privatenotes.core.util.IdeaApiUtil;
import com.theblind.privatenotes.core.util.JsonUtil;
import com.theblind.privatenotes.core.util.LineTracker;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * 注释存储：每个源文件的注释保存为 {用户目录}/.privateNotes/{user}/{文件名}{类型}{内容MD5}.txt。
 * <p>
 * 修复说明（注释整体下移/串行）：
 * 原实现的缓存以“存储文件名(含内容 MD5)”为 key。文件保存后存储文件被重命名为新版本，
 * 但旧版本的缓存对象没有失效；回滚代码后内容 MD5 变回旧值，就会取到这个过期对象并写回磁盘，
 * 导致注释整体错位。是否触发取决于 VFS 事件与文档重载的先后顺序以及 LRU 是否已淘汰，
 * 所以表现为“高频但无法稳定复现”。
 * <p>
 * 现在缓存以“源文件路径”为 key，每个源文件在内存中只有一个活对象；版本变化时迁移同一个对象，
 * 不会再读到过期数据。
 */
public class NoteFileServiceImpl implements NoteFileService {

    private static final Object LOCK = NoteFileService.class;
    private static final int CACHE_SIZE = 64;

    ConfigService configService = PrivateNotesFactory.getConfigService();

    /**
     * 源文件路径 -> 内容版本
     */
    final Map<String, String> versionCache = new ConcurrentHashMap<>();

    /**
     * 源文件路径 -> 该文件当前的注释对象（唯一的活对象）
     */
    final Map<String, NoteFile> noteFileCache = new LinkedHashMap<String, NoteFile>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, NoteFile> eldest) {
            // 每次修改都会立即落盘，淘汰的对象下次从磁盘读取即可
            return size() > CACHE_SIZE;
        }
    };

    private final List<Runnable> changeListeners = new CopyOnWriteArrayList<>();

    /**
     * 源文件路径 -> 当前全部行文本，用于新建/恢复/移动注释时记录锚点和上下文
     */
    Function<String, List<String>> linesResolver = IdeaApiUtil::linesOf;

    /**
     * 源文件的文档是否已加载到内存（已加载时，文件变化后注释行号由文档修改事件精确更新）
     */
    Predicate<String> documentLoaded = IdeaApiUtil::isDocumentLoaded;


    // ------------------------------------------------------------------ 读取

    @Override
    public NoteFile get(File file, Object... params) throws Exception {
        String key = file.getCanonicalPath();
        String version = generateVersionByCache(file, src(params));
        synchronized (LOCK) {
            NoteFile cached = noteFileCache.get(key);
            if (cached != null && version.equals(cached.getVersion())) {
                return cached;
            }
            NoteFile noteFile = read(getAbsolutePath(configService.get(), file.getName(), version).toFile());
            if (noteFile == null) {
                noteFileCache.remove(key);
                return null;
            }
            noteFile.setVersion(version);
            noteFileCache.put(key, noteFile);
            return noteFile;
        }
    }

    @Override
    public NoteFile get(String path, Object... params) throws Exception {
        return get(new File(path), params);
    }

    public File getStorage(Config config, File file, String version) {
        return getAbsolutePath(config, file.getName(), version).toFile();
    }

    @Override
    public String getNote(File file, int lineNumber, Object... params) throws Exception {
        NoteFile noteFile = get(file, params);
        if (Objects.isNull(noteFile)) {
            return null;
        }
        return noteFile.getNode(lineNumber);
    }

    @Override
    public String getNote(String path, int lineNumber, Object... params) throws Exception {
        return getNote(new File(path), lineNumber, params);
    }

    @Override
    public boolean exist(String path, Object... params) {
        return exist(new File(path), params);
    }

    @Override
    public boolean exist(File file, Object... params) {
        return false;
    }

    @Override
    public boolean noteExist(File file, int lineNumber, Object... params) throws Exception {
        return getNote(file, lineNumber, params) != null;
    }

    @Override
    public boolean noteExist(String path, int lineNumber, Object... params) throws Exception {
        return noteExist(new File(path), lineNumber, params);
    }

    @Override
    public List<NoteFile> loadAll() {
        List<NoteFile> result = new ArrayList<>();
        Path dir = Paths.get(configService.get().getUserSavePath());
        if (!Files.isDirectory(dir)) {
            return result;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(p -> p.getFileName().toString().endsWith(".txt"))
                    .forEach(p -> {
                        NoteFile nf = read(p.toFile());
                        if (nf != null && !nf.isEmpty()) {
                            result.add(nf);
                        }
                    });
        } catch (IOException ignored) {
        }
        return result;
    }

    NoteFile read(File storage) {
        if (!storage.isFile()) {
            return null;
        }
        try {
            String json = new String(Files.readAllBytes(storage.toPath()), StandardCharsets.UTF_8);
            return StrUtil.isBlank(json) ? null : JsonUtil.fromJson(json, NoteFile.class);
        } catch (Exception e) {
            return null;
        }
    }


    // ------------------------------------------------------------------ 版本

    @Override
    public String generateVersion(boolean cacheInvalid, Object... params) throws Exception {
        if (!(params[0] instanceof File)) {
            throw new RuntimeException("params[0] not instanceof File");
        }
        String ver;
        File file = (File) params[0];
        String key = file.getCanonicalPath();
        // 是否走缓存
        if (!cacheInvalid && Objects.nonNull(ver = versionCache.get(key))) {
            return ver;
        }
        Object source = params.length > 1 ? params[1] : null;
        MD5 md5 = MD5.create();
        if (file.exists()) {
            ver = md5.digestHex16(file);
        } else if (source instanceof byte[]) {
            ver = md5.digestHex16((byte[]) source);
        } else if (source instanceof VirtualFile) {
            ver = md5.digestHex16(((VirtualFile) source).contentsToByteArray());
        } else {
            throw new RuntimeException("cannot compute version of " + key);
        }
        versionCache.put(key, ver);
        return ver;
    }

    @Override
    public String generateVersionByCache(Object... params) throws Exception {
        return generateVersion(false, params);
    }

    @Override
    public void updateVersion(String path, Object... params) throws Exception {
        File file = new File(path);
        String key = file.getCanonicalPath();
        String before = versionCache.get(key);
        String after = generateVersion(true, file, src(params));
        if (before != null && before.equals(after)) {
            return;
        }
        synchronized (LOCK) {
            Config config = configService.get();
            // 版本缓存为空（新会话中文件未打开过）时，从磁盘上的注释文件反查它原来的版本，
            // 否则切换分支后注释会留在旧版本的存储文件里，新版本读不到
            List<File> oldStorages = before != null
                    ? Collections.singletonList(getAbsolutePath(config, file.getName(), before).toFile())
                    : findStaleStorages(config, file, key, after);
            if (oldStorages.isEmpty()) {
                return;
            }
            // 磁盘上的注释文件总是与内存对象一致（每次修改都会立即落盘），因此直接从磁盘读取
            NoteFile noteFile = null;
            for (File old : oldStorages) {
                NoteFile part = read(old);
                if (part == null) {
                    continue;
                }
                if (noteFile == null) {
                    noteFile = part;
                } else {
                    mergeInto(noteFile, part);
                }
            }
            if (noteFile == null) {
                noteFileCache.remove(key);
                return;
            }
            File newStorage = getAbsolutePath(config, file.getName(), after).toFile();
            // 目标版本已有注释文件（例如在该内容版本上单独加过注释）时合并，任何注释都不丢弃
            mergeInto(noteFile, read(newStorage));
            noteFile.setVersion(after);
            noteFile.setFilePath(key);
            // 文档未加载时，注释行号不会随文档修改事件更新，仍是旧内容里的行号：
            // 标记为未校验，打开文件时按锚点和上下文重新定位（见 LineTracker.realign）
            if (!documentLoaded.test(key)) {
                noteFile.setMigrated(true);
            }
            saveNote(noteFile);
            for (File old : oldStorages) {
                if (!old.equals(newStorage)) {
                    Files.deleteIfExists(old.toPath());
                }
            }
            noteFileCache.put(key, noteFile);
        }
    }

    /**
     * 查找同一个源文件（filePath 相同）在其它内容版本下的注释存储文件，按修改时间从新到旧排列。
     * 只用于版本缓存缺失的情况。
     */
    private List<File> findStaleStorages(Config config, File file, String key, String after) {
        List<File> result = new ArrayList<>();
        Path dir = Paths.get(config.getUserSavePath());
        if (!Files.isDirectory(dir)) {
            return result;
        }
        String prefix = file.getName().split("\\.")[0];
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(p -> p.getFileName().toString().endsWith(".txt"))
                    .filter(p -> p.getFileName().toString().startsWith(prefix))
                    .forEach(p -> {
                        NoteFile nf = read(p.toFile());
                        if (nf != null && key.equals(nf.getFilePath())
                                && nf.getVersion() != null && !nf.getVersion().equals(after)) {
                            result.add(p.toFile());
                        }
                    });
        } catch (IOException ignored) {
        }
        result.sort(Comparator.comparingLong(File::lastModified).reversed());
        return result;
    }

    @Override
    public void updateFileName(String nowPath, String oldFileName, Object... params) throws Exception {
        File now = new File(nowPath);
        File old = new File(now.getParentFile(), oldFileName);
        String newKey = now.getCanonicalPath();
        String oldKey = old.getCanonicalPath();
        String version = generateVersion(true, now, src(params));
        versionCache.remove(oldKey);
        synchronized (LOCK) {
            Config config = configService.get();
            NoteFile noteFile = noteFileCache.remove(oldKey);
            if (noteFile == null || !version.equals(noteFile.getVersion())) {
                noteFile = read(getAbsolutePath(config, oldFileName, version).toFile());
            }
            if (noteFile == null) {
                return;
            }
            File oldStorage = getAbsolutePath(config, oldFileName, version).toFile();
            applyName(noteFile, now.getName());
            noteFile.setVersion(version);
            noteFile.setFilePath(newKey);
            saveNote(noteFile);
            if (!oldStorage.equals(getAbsolutePath(config, noteFile).toFile())) {
                Files.deleteIfExists(oldStorage.toPath());
            }
            noteFileCache.put(newKey, noteFile);
        }
    }


    // ------------------------------------------------------------------ 写入

    @Override
    public void saveNote(NoteFile noteFile) throws Exception {
        Config config = configService.get();
        Path path = getAbsolutePath(config, noteFile);
        if (noteFile.isEmpty()) {
            Files.deleteIfExists(path);
        } else {
            Files.createDirectories(path.getParent());
            Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
            Files.write(tmp, JsonUtil.toJson(noteFile).getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        fireChanged();
    }

    @Override
    public void saveNote(String path, int lineNumber, String note, Object... params) throws Exception {
        this.saveNote(new File(path), lineNumber, note, params);
    }

    @Override
    public void saveNote(File file, int lineNumber, String note, Object... params) throws Exception {
        if (StrUtil.isBlank(note)) {
            return;
        }
        synchronized (LOCK) {
            String key = file.getCanonicalPath();
            NoteFile noteFile = get(file, params);
            if (Objects.isNull(noteFile)) {
                noteFile = new NoteFile();
                applyName(noteFile, file.getName());
                noteFile.setVersion(generateVersionByCache(file, src(params)));
            }
            noteFile.setNode(lineNumber, note.trim());
            LineTracker.bind(noteFile, lineNumber, linesResolver.apply(key));
            noteFile.setFilePath(key);
            saveNote(noteFile);
            noteFileCache.put(key, noteFile);
        }
    }

    @Override
    public void saveNote(List<NoteFile> noteFileList) {

    }

    @Override
    public void delNote(String path, int lineNumber, Object... params) throws Exception {
        delNote(new File(path), lineNumber, params);
    }

    @Override
    public void delNote(File file, int lineNumber, Object... params) throws Exception {
        synchronized (LOCK) {
            NoteFile noteFile = get(file, params);
            if (noteFile == null) {
                return;
            }
            noteFile.removeNode(lineNumber);
            saveNote(noteFile);
        }
    }

    @Override
    public void delNoteFile(NoteFile noteFile) throws Exception {
        synchronized (LOCK) {
            Files.deleteIfExists(getAbsolutePath(configService.get(), noteFile));
            noteFileCache.values().removeIf(v -> v == noteFile);
        }
        fireChanged();
    }

    @Override
    public void applyDocumentChange(String path, Object versionSource, int startLine, int oldEndLine,
                                    List<String> oldLines, List<String> newLines) throws Exception {
        applyDocumentChange(path, versionSource, startLine, oldEndLine, oldLines, newLines, null);
    }

    @Override
    public void applyDocumentChange(String path, Object versionSource, int startLine, int oldEndLine,
                                    List<String> oldLines, List<String> newLines, List<String> newDoc) throws Exception {
        synchronized (LOCK) {
            File file = new File(path);
            NoteFile noteFile = get(file, versionSource);
            if (noteFile == null || noteFile.isEmpty()) {
                return;
            }
            if (LineTracker.applyChange(noteFile, startLine, oldEndLine, oldLines, newLines, newDoc)) {
                noteFile.setFilePath(file.getCanonicalPath());
                saveNote(noteFile);
            }
        }
    }

    @Override
    public void realign(String path, Object versionSource, List<String> lines) throws Exception {
        synchronized (LOCK) {
            File file = new File(path);
            NoteFile noteFile = get(file, versionSource);
            if (noteFile == null || noteFile.isEmpty()) {
                return;
            }
            String key = file.getCanonicalPath();
            boolean changed = LineTracker.realign(noteFile, lines);
            if (changed || !key.equals(noteFile.getFilePath())) {
                noteFile.setFilePath(key);
                saveNote(noteFile);
            }
        }
    }

    @Override
    public void removeOrphan(String path, NoteFile.Orphan orphan, Object... params) throws Exception {
        synchronized (LOCK) {
            NoteFile noteFile = get(path, params);
            if (noteFile != null && noteFile.getOrphans() != null
                    && noteFile.getOrphans().removeIf(o -> o.sameAs(orphan))) {
                saveNote(noteFile);
            }
        }
    }

    @Override
    public void restoreOrphan(String path, NoteFile.Orphan orphan, int lineNumber, Object... params) throws Exception {
        synchronized (LOCK) {
            NoteFile noteFile = get(path, params);
            if (noteFile == null || noteFile.getOrphans() == null) {
                return;
            }
            if (noteFile.getNode(lineNumber) != null) {
                throw new IllegalStateException(String.format("第 %d 行已有私人注释", lineNumber + 1));
            }
            if (noteFile.getOrphans().removeIf(o -> o.sameAs(orphan))) {
                noteFile.setNode(lineNumber, orphan.getContent());
                LineTracker.bind(noteFile, lineNumber, linesResolver.apply(new File(path).getCanonicalPath()));
                saveNote(noteFile);
            }
        }
    }

    /**
     * 把注释移到下一行（“换行”操作）；下一行已有注释时两者交换，不再覆盖
     */
    @Override
    public void wrapDownNote(String path, int lineNumber, Object... params) throws Exception {
        synchronized (LOCK) {
            NoteFile noteFile = get(path, params);
            if (LineTracker.move(noteFile, lineNumber, lineNumber + 1)) {
                // 移动后按两行当前的代码重新记录锚点和上下文
                List<String> lines = linesResolver.apply(new File(path).getCanonicalPath());
                LineTracker.bind(noteFile, lineNumber + 1, lines);
                if (noteFile.getNode(lineNumber) != null) {
                    LineTracker.bind(noteFile, lineNumber, lines);
                }
                saveNote(noteFile);
            }
        }
    }

    /**
     * 旧接口：lineNumber 及之后的注释下移 wrapCount 行。现在由 {@link #applyDocumentChange} 取代。
     */
    @Override
    public void continueToWrapDown(String path, int lineNumber, int wrapCount, Object... params) throws Exception {
        shift(path, lineNumber, wrapCount, params);
    }

    /**
     * 旧接口：lineNumber 及之后的注释上移 wrapCount 行。现在由 {@link #applyDocumentChange} 取代。
     */
    @Override
    public void continueToWrapUp(String path, int lineNumber, int wrapCount, Object... params) throws Exception {
        shift(path, lineNumber, -wrapCount, params);
    }

    private void shift(String path, int fromLine, int delta, Object... params) throws Exception {
        synchronized (LOCK) {
            NoteFile noteFile = get(path, params);
            if (noteFile == null || noteFile.getNotes() == null || delta == 0) {
                return;
            }
            Map<Integer, String> notes = new HashMap<>();
            Map<Integer, String> anchors = new HashMap<>();
            Map<Integer, NoteFile.Context> contexts = new HashMap<>();
            // 先处理不移动的注释，保证移动的注释不会覆盖它们
            for (Map.Entry<Integer, String> e : noteFile.getNotes().entrySet()) {
                if (e.getKey() < fromLine) {
                    notes.put(e.getKey(), e.getValue());
                    putIfNotNull(anchors, e.getKey(), noteFile.getAnchor(e.getKey()));
                    putIfNotNull(contexts, e.getKey(), noteFile.getContext(e.getKey()));
                }
            }
            for (Map.Entry<Integer, String> e : new TreeMap<>(noteFile.getNotes()).entrySet()) {
                int line = e.getKey();
                if (line < fromLine) {
                    continue;
                }
                int target = line + delta;
                if (target < 0 || notes.containsKey(target)) {
                    noteFile.orphans().add(new NoteFile.Orphan(e.getValue(), noteFile.getAnchor(line), line,
                            noteFile.getContext(line)));
                } else {
                    notes.put(target, e.getValue());
                    putIfNotNull(anchors, target, noteFile.getAnchor(line));
                    putIfNotNull(contexts, target, noteFile.getContext(line));
                }
            }
            noteFile.setNotes(notes);
            noteFile.setAnchors(anchors);
            noteFile.setContexts(contexts);
            saveNote(noteFile);
        }
    }


    // ------------------------------------------------------------------ 缓存 / 监听

    @Override
    public void loadCache(String path, Object... params) throws Exception {

    }

    @Override
    public void removeCache(String path, Object... params) throws Exception {
        String key = new File(path).getCanonicalPath();
        synchronized (LOCK) {
            noteFileCache.remove(key);
        }
        versionCache.remove(key);
    }

    /**
     * 注释仓库被 git pull 更新后，内存中的对象可能已过期，全部丢弃后从磁盘重新读取
     */
    @Override
    public void removeCache(long lastTime) {
        synchronized (LOCK) {
            noteFileCache.clear();
        }
        fireChanged();
    }

    @Override
    public void addChangeListener(Runnable listener) {
        changeListeners.add(listener);
    }

    @Override
    public void removeChangeListener(Runnable listener) {
        changeListeners.remove(listener);
    }

    private void fireChanged() {
        for (Runnable listener : changeListeners) {
            try {
                listener.run();
            } catch (Throwable ignored) {
            }
        }
    }


    // ------------------------------------------------------------------ 工具

    private static Object src(Object[] params) {
        return params != null && params.length > 0 ? params[0] : null;
    }

    private static <T> void putIfNotNull(Map<Integer, T> map, int key, T value) {
        if (value != null) {
            map.put(key, value);
        }
    }

    /**
     * 把 other 中的注释合并进 target：行号冲突的转为孤立注释
     */
    private static void mergeInto(NoteFile target, NoteFile other) {
        if (other == null) {
            return;
        }
        if (other.getNotes() != null) {
            for (Map.Entry<Integer, String> e : other.getNotes().entrySet()) {
                String mine = target.getNode(e.getKey());
                if (mine == null) {
                    target.setNode(e.getKey(), e.getValue());
                    target.setAnchor(e.getKey(), other.getAnchor(e.getKey()));
                    target.setContext(e.getKey(), other.getContext(e.getKey()));
                } else if (!mine.equals(e.getValue())) {
                    target.orphans().add(new NoteFile.Orphan(e.getValue(), other.getAnchor(e.getKey()), e.getKey(),
                            other.getContext(e.getKey())));
                }
            }
        }
        if (other.isMigrated()) {
            target.setMigrated(true);
        }
        if (other.getOrphans() != null) {
            for (NoteFile.Orphan o : other.getOrphans()) {
                if (target.orphans().stream().noneMatch(x -> x.sameAs(o))) {
                    target.orphans().add(o);
                }
            }
        }
    }

    private static void applyName(NoteFile noteFile, String fileName) {
        String[] split = fileName.split("\\.");
        noteFile.setFileName(fileName);
        noteFile.setFileType(split.length == 2 ? split[1] : " ");
        noteFile.setFileSimpleName(split[0]);
    }

    public Path getAbsolutePath(Config config, NoteFile noteFile) {
        return Paths.get(config.getUserSavePath(), fileNamingRules(noteFile) + ".txt");
    }

    public Path getAbsolutePath(Config config, String fileName, String version) {
        String[] nameSplit = fileName.split("\\.");
        String defaultType = nameSplit.length == 2 ? nameSplit[1] : " ";
        return Paths.get(config.getUserSavePath(), fileNamingRules(nameSplit[0], defaultType, version) + ".txt");
    }

    /**
     * 根据规则 生成文件名称
     */
    public String fileNamingRules(NoteFile noteFile) {
        return fileNamingRules(noteFile.getFileSimpleName(), noteFile.getFileType(), noteFile.getVersion());
    }

    public String fileNamingRules(String fileName, String type, String version) {
        return fileName + type + version;
    }

}
