package com.theblind.privatenotes.core.util;

import com.intellij.util.diff.Diff;
import com.intellij.util.diff.FilesTooBigForDiffException;
import com.theblind.privatenotes.core.NoteFile;

import java.util.*;

/**
 * 注释行号跟踪（纯逻辑，只依赖 IntelliJ 的 Diff 算法，不依赖 IDE 运行时）。
 * <p>
 * 原实现只根据换行符数量整体平移行号，并在 HashMap 上原地修改，存在两个问题：
 * 1. 平移方向/偏移量为负时，注释会互相覆盖（串行、丢失）；
 * 2. 被删除行上的注释直接被挤到别的行上，回滚代码后无法恢复。
 * <p>
 * 现在的做法：
 * <ul>
 * <li>文档修改时（{@link #applyChange}）对“发生变化的行区域”做一次行级 diff，精确计算每一行的新位置。
 * 多行替换的代码块里，注释只跟随足够相似的新行；所在行被删除或被替换成别的代码时转为“孤立注释”(orphan)，
 * 当相同代码行重新出现时自动恢复。</li>
 * <li>文件在 IDE 之外变化时（{@link #realign}），按注释所在行的代码文本（锚点）和上下各几行代码（上下文）
 * 重新定位。上下文用于区分重复的代码行，以及定位 "}"、空行这类到处都有的行；定位不到时转为孤立注释，
 * 而不是留在原行号上显示到别的代码旁边。</li>
 * </ul>
 */
public final class LineTracker {

    /**
     * 每个文件最多保留的孤立注释数
     */
    static final int MAX_ORPHANS = 100;

    /**
     * 上下文：注释行上方、下方各记录几行有意义的代码
     */
    static final int CONTEXT_SIZE = 3;

    /**
     * 匹配上下文时，在候选行上下各多少行有意义的代码里查找（比记录的多一些，容忍附近插入了少量代码）
     */
    static final int CONTEXT_WINDOW = CONTEXT_SIZE + 2;

    /**
     * "}"、空行这类锚点，至少要匹配几行上下文才认为找到了原来的位置
     */
    static final int MIN_CONTEXT_SCORE = 2;

    /**
     * 多行替换的代码块中，旧行与新行的相似度达到多少才让注释跟随过去
     */
    static final double SIMILARITY = 0.6;

    /**
     * 在替换块中为一行寻找相似行时，最多向前后各查找多少行
     */
    static final int SIMILAR_SEARCH = 50;

    /**
     * 计算相似度时每行最多比较的字符数
     */
    static final int SIMILAR_MAX_CHARS = 200;

    private LineTracker() {
    }

    /**
     * 应用一次文档修改（不刷新上下文，供不知道完整文档内容的调用方使用）。
     */
    public static boolean applyChange(NoteFile nf, int startLine, int oldEndLine,
                                      List<String> oldLines, List<String> newLines) {
        return applyChange(nf, startLine, oldEndLine, oldLines, newLines, null);
    }

    /**
     * 应用一次文档修改。
     *
     * @param startLine  修改起始偏移所在的行（修改前文档）
     * @param oldEndLine 修改结束偏移所在的行（修改前文档）
     * @param oldLines   修改前 [startLine, oldEndLine] 区域的完整行文本
     * @param newLines   修改后对应区域的完整行文本
     * @param newDoc     修改后的完整文档，可为 null；提供时会刷新注释的上下文、并为旧数据补上锚点
     * @return 注释数据是否发生变化（需要持久化）
     */
    public static boolean applyChange(NoteFile nf, int startLine, int oldEndLine,
                                      List<String> oldLines, List<String> newLines, List<String> newDoc) {
        if (nf == null || nf.isEmpty()) {
            return false;
        }
        int newCount = newLines.size();
        int delta = newCount - oldLines.size();
        String[] oldTrim = trim(oldLines);
        String[] newTrim = trim(newLines);

        Map<Integer, String> notes = nf.getNotes() == null ? Collections.emptyMap() : nf.getNotes();
        boolean[] wanted = new boolean[oldTrim.length];
        for (Integer line : notes.keySet()) {
            if (line >= startLine && line <= oldEndLine) {
                wanted[line - startLine] = true;
            }
        }
        // 打字、回车、退格这类一两行内的小编辑：注释跟随所在行（用户正在编辑这一行）；
        // 更大范围的替换（切分支、回滚、粘贴整块代码）：只跟随足够相似的行
        boolean interactive = oldLines.size() <= 2 && newLines.size() <= 2;
        int[] map = regionMap(oldTrim, newTrim, wanted, interactive);

        boolean changed = false;
        Map<Integer, String> newNotes = new HashMap<>();
        Map<Integer, String> newAnchors = new HashMap<>();
        Map<Integer, NoteFile.Context> newContexts = new HashMap<>();
        List<NoteFile.Orphan> lost = new ArrayList<>();

        for (Map.Entry<Integer, String> e : new TreeMap<>(notes).entrySet()) {
            int line = e.getKey();
            String anchor = nf.getAnchor(line);
            NoteFile.Context context = nf.getContext(line);
            boolean inRegion = line >= startLine && line <= oldEndLine;
            int target;
            if (line < startLine) {
                target = line;
            } else if (line > oldEndLine) {
                target = line + delta;
            } else {
                int m = map[line - startLine];
                target = m < 0 ? -1 : startLine + m;
            }

            if (target < 0 || newNotes.containsKey(target)) {
                // 所在行被删除或被替换成别的代码：转为孤立注释保留，不覆盖任何其它注释
                String text = inRegion ? oldTrim[line - startLine] : anchor;
                lost.add(new NoteFile.Orphan(e.getValue(), isMeaningful(text) || anchor == null ? text : anchor,
                        line, context));
                changed = true;
                continue;
            }

            String newAnchor = anchor;
            if (target >= startLine && target < startLine + newCount) {
                newAnchor = newTrim[target - startLine];
            }
            if (target != line || !Objects.equals(newAnchor, anchor)) {
                changed = true;
            }
            newNotes.put(target, e.getValue());
            if (newAnchor != null) {
                newAnchors.put(target, newAnchor);
            }
            if (context != null) {
                newContexts.put(target, context);
            }
        }

        List<NoteFile.Orphan> orphans = nf.orphans();
        for (NoteFile.Orphan o : orphans) {
            if (o.getLastLine() > oldEndLine && delta != 0) {
                o.setLastLine(o.getLastLine() + delta);
                changed = true;
            }
        }
        orphans.addAll(lost);

        // 修改后的区域中如果出现了孤立注释原来所在的代码行（例如回滚），自动恢复
        String[] doc = newDoc == null ? null : trim(newDoc);
        Iterator<NoteFile.Orphan> it = orphans.iterator();
        while (it.hasNext()) {
            NoteFile.Orphan o = it.next();
            int best;
            if (doc != null) {
                best = locate(doc, o.getAnchor(), o.getContext(), o.getLastLine(), newNotes.keySet(),
                        startLine, Math.min(doc.length, startLine + newCount) - 1);
            } else {
                best = nearestInRegion(newTrim, startLine, o, newNotes.keySet());
            }
            if (best >= 0) {
                newNotes.put(best, o.getContent());
                newAnchors.put(best, o.getAnchor());
                if (o.getContext() != null) {
                    newContexts.put(best, o.getContext());
                }
                it.remove();
                changed = true;
            }
        }
        while (orphans.size() > MAX_ORPHANS) {
            orphans.remove(0);
        }

        // 用完整文档刷新上下文、为旧数据补锚点。
        // 行号未经校验（migrated）时不做：此时行号可能对不上当前内容，写入就会把错误位置固化下来，留给 realign 处理
        if (doc != null && !nf.isMigrated()) {
            for (Integer line : newNotes.keySet()) {
                if (line >= doc.length) {
                    continue;
                }
                String anchor = newAnchors.get(line);
                if (anchor == null) {
                    newAnchors.put(line, doc[line]);
                    anchor = doc[line];
                    changed = true;
                }
                if (anchor.equals(doc[line])) {
                    NoteFile.Context ctx = contextAt(doc, line);
                    if (!ctx.equals(newContexts.get(line))) {
                        newContexts.put(line, ctx);
                        changed = true;
                    }
                }
            }
        }

        nf.setNotes(newNotes);
        nf.setAnchors(newAnchors);
        nf.setContexts(newContexts);
        return changed;
    }

    /**
     * 用文件当前内容校验注释位置（用于文件在 IDE 之外被修改、或文档未加载时发生的变更）：
     * 1. 锚点与当前行一致且上下文吻合：保持不动，并刷新上下文；
     * 2. 否则在全文中查找锚点相同的行，按上下文吻合程度、再按距离挑选；"}"、空行这类锚点必须有足够的上下文吻合；
     *    找不到则转为孤立注释，而不是留在原行号上显示到别的代码旁边；
     * 3. 没有锚点的旧数据：行号可信时以当前行内容补上锚点；行号未经校验（migrated）时转为孤立注释；
     * 4. 孤立注释：如果文件中重新出现了对应代码行，自动恢复。
     *
     * @return 是否发生变化
     */
    public static boolean realign(NoteFile nf, List<String> lines) {
        if (nf == null || nf.isEmpty()) {
            return false;
        }
        String[] t = trim(lines);
        boolean changed = false;
        boolean migrated = nf.isMigrated();
        Map<Integer, String> notes = nf.getNotes() == null ? new HashMap<>() : nf.getNotes();
        nf.setNotes(notes);
        Set<Integer> occupied = new HashSet<>(notes.keySet());
        List<NoteFile.Orphan> newlyOrphaned = new ArrayList<>();

        for (Integer line : new TreeSet<>(notes.keySet())) {
            String anchor = nf.getAnchor(line);
            NoteFile.Context context = nf.getContext(line);
            String cur = line < t.length ? t[line] : null;

            if (anchor == null) {
                if (!migrated && cur != null) {
                    nf.setAnchor(line, cur);
                    nf.setContext(line, contextAt(t, line));
                } else {
                    // 旧数据没有锚点，行号又对不上当前内容：无法判断它原来在哪一行，交给用户手动恢复
                    newlyOrphaned.add(new NoteFile.Orphan(notes.remove(line), null, line));
                    nf.removeNode(line);
                    occupied.remove(line);
                }
                changed = true;
                continue;
            }

            if (anchor.equals(cur) && (context == null || score(t, line, context) == context.size())) {
                NoteFile.Context fresh = contextAt(t, line);
                if (!fresh.equals(context)) {
                    nf.setContext(line, fresh);
                    changed = true;
                }
                continue;
            }

            occupied.remove(line);
            int j = locate(t, anchor, context, line, occupied, 0, t.length - 1);
            if (j < 0 && anchor.equals(cur) && (context == null || context.size() == 0)) {
                // 没有上下文可用、当前行内容又与锚点一致（例如旧数据里挂在 "}" 上的注释）：保持原位
                j = line;
            }
            String content = notes.remove(line);
            nf.setAnchor(line, null);
            nf.setContext(line, null);
            if (j >= 0) {
                notes.put(j, content);
                nf.setAnchor(j, anchor);
                nf.setContext(j, contextAt(t, j));
                occupied.add(j);
            } else {
                // 文件中已找不到这行代码（例如切到了没有这行的分支）：转为待恢复；代码行重新出现时自动归位
                newlyOrphaned.add(new NoteFile.Orphan(content, anchor, line, context));
            }
            changed = true;
        }

        if (nf.getOrphans() != null) {
            Iterator<NoteFile.Orphan> it = nf.getOrphans().iterator();
            while (it.hasNext()) {
                NoteFile.Orphan o = it.next();
                int j = locate(t, o.getAnchor(), o.getContext(), o.getLastLine(), occupied, 0, t.length - 1);
                if (j >= 0) {
                    notes.put(j, o.getContent());
                    nf.setAnchor(j, o.getAnchor());
                    nf.setContext(j, contextAt(t, j));
                    occupied.add(j);
                    it.remove();
                    changed = true;
                }
            }
        }
        if (!newlyOrphaned.isEmpty()) {
            nf.orphans().addAll(newlyOrphaned);
            while (nf.orphans().size() > MAX_ORPHANS) {
                nf.orphans().remove(0);
            }
        }
        if (migrated) {
            nf.setMigrated(false);
            changed = true;
        }
        return changed;
    }

    /**
     * 为 line 行上的注释记录锚点和上下文（新建注释、手动恢复、移动注释后调用）。
     */
    public static void bind(NoteFile nf, int line, List<String> lines) {
        if (nf == null || lines == null || line < 0 || line >= lines.size()) {
            return;
        }
        String[] t = trim(lines);
        nf.setAnchor(line, t[line]);
        nf.setContext(line, contextAt(t, line));
    }

    /**
     * 把注释从 from 行移动到 to 行；to 行已有注释时两者交换。
     */
    public static boolean move(NoteFile nf, int from, int to) {
        if (nf == null || nf.getNode(from) == null || from == to || to < 0) {
            return false;
        }
        // 锚点和上下文描述的是代码行而不是注释，因此留在原行；未知的锚点在下次校验时按当前行内容补上
        String a = nf.getNode(from), aAnchor = nf.getAnchor(from);
        String b = nf.getNode(to), bAnchor = nf.getAnchor(to);
        NoteFile.Context aContext = nf.getContext(from), bContext = nf.getContext(to);
        nf.removeNode(from);
        nf.removeNode(to);
        nf.setNode(to, a);
        nf.setAnchor(to, bAnchor);
        nf.setContext(to, bContext);
        if (b != null) {
            nf.setNode(from, b);
            nf.setAnchor(from, aAnchor);
            nf.setContext(from, aContext);
        }
        return true;
    }

    // ------------------------------------------------------------------ 定位

    /**
     * 在 [lo, hi] 中查找锚点为 anchor 的空闲行：上下文吻合度高者优先，相同时离 around 近者优先。
     * "}"、空行这类锚点必须有足够的上下文吻合；没有锚点时返回 -1。
     */
    static int locate(String[] t, String anchor, NoteFile.Context context, int around,
                      Set<Integer> occupied, int lo, int hi) {
        if (anchor == null) {
            return -1;
        }
        boolean meaningful = isMeaningful(anchor);
        int ctxSize = context == null ? 0 : context.size();
        if (!meaningful && ctxSize == 0) {
            return -1;
        }
        int minScore = meaningful ? 0 : Math.min(MIN_CONTEXT_SCORE, ctxSize);
        int best = -1, bestScore = -1;
        for (int j = Math.max(0, lo); j <= hi && j < t.length; j++) {
            if (!anchor.equals(t[j]) || occupied.contains(j)) {
                continue;
            }
            int s = ctxSize == 0 ? 0 : score(t, j, context);
            if (s < minScore) {
                continue;
            }
            if (s > bestScore || (s == bestScore && Math.abs(j - around) < Math.abs(best - around))) {
                best = j;
                bestScore = s;
            }
        }
        return best;
    }

    /**
     * 不知道完整文档时，在修改后的区域中按锚点恢复孤立注释（只处理有意义的锚点）
     */
    private static int nearestInRegion(String[] newTrim, int startLine, NoteFile.Orphan o, Set<Integer> occupied) {
        if (!isMeaningful(o.getAnchor())) {
            return -1;
        }
        int best = -1;
        for (int j = 0; j < newTrim.length; j++) {
            int abs = startLine + j;
            if (o.getAnchor().equals(newTrim[j]) && !occupied.contains(abs)
                    && (best < 0 || Math.abs(abs - o.getLastLine()) < Math.abs(best - o.getLastLine()))) {
                best = abs;
            }
        }
        return best;
    }

    /**
     * 记录 line 行上方、下方最近的 CONTEXT_SIZE 行有意义的代码
     */
    static NoteFile.Context contextAt(String[] t, int line) {
        return new NoteFile.Context(collect(t, line, -1, CONTEXT_SIZE), collect(t, line, 1, CONTEXT_SIZE));
    }

    /**
     * 上下文吻合度：记录的上下文中，有多少行出现在候选行附近（上方的只和上方比，下方的只和下方比）
     */
    static int score(String[] t, int j, NoteFile.Context context) {
        return overlap(context.getBefore(), collect(t, j, -1, CONTEXT_WINDOW))
                + overlap(context.getAfter(), collect(t, j, 1, CONTEXT_WINDOW));
    }

    private static int overlap(List<String> expected, List<String> actual) {
        List<String> pool = new ArrayList<>(actual);
        int n = 0;
        for (String s : expected) {
            if (pool.remove(s)) {
                n++;
            }
        }
        return n;
    }

    private static List<String> collect(String[] t, int line, int step, int max) {
        List<String> r = new ArrayList<>();
        for (int i = line + step; i >= 0 && i < t.length && r.size() < max; i += step) {
            if (isMeaningful(t[i])) {
                r.add(t[i]);
            }
        }
        return r;
    }

    /**
     * 行内容是否足以用来定位（排除空行和 "}"、");" 这类到处都有的行）
     */
    static boolean isMeaningful(String s) {
        if (s == null || s.length() < 2) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetterOrDigit(s.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    static String[] trim(List<String> lines) {
        String[] r = new String[lines.size()];
        for (int i = 0; i < r.length; i++) {
            r[i] = lines.get(i).trim();
        }
        return r;
    }

    // ------------------------------------------------------------------ 区域映射

    /**
     * 计算旧区域每一行在新区域中的位置，-1 表示该行被删除。
     * 未改变的行按 diff 对应；被替换的块内：
     * positional 为 true 时按位置一一对应（打字等小编辑），多出来的旧行视为删除；
     * 否则只对应到足够相似的新行（只为 wanted 标记的行计算），找不到视为删除。
     */
    static int[] regionMap(String[] a, String[] b, boolean[] wanted, boolean positional) {
        int[] map = new int[a.length];
        Arrays.fill(map, -1);
        List<int[]> blocks = new ArrayList<>();
        try {
            Diff.Change change = Diff.buildChanges(a, b);
            int ai = 0, bi = 0;
            for (Diff.Change c = change; c != null; c = c.link) {
                while (ai < c.line0) {
                    map[ai++] = bi++;
                }
                blocks.add(new int[]{c.line0, c.deleted, c.line1, c.inserted});
                ai = c.line0 + c.deleted;
                bi = c.line1 + c.inserted;
            }
            while (ai < a.length) {
                map[ai++] = bi++;
            }
        } catch (FilesTooBigForDiffException | RuntimeException e) {
            // diff 失败（区域过大）时的退化方案：相同前缀/后缀对应，中间作为一个替换块
            Arrays.fill(map, -1);
            blocks.clear();
            int p = 0;
            while (p < a.length && p < b.length && a[p].equals(b[p])) {
                map[p] = p;
                p++;
            }
            int s = 0;
            while (s < a.length - p && s < b.length - p && a[a.length - 1 - s].equals(b[b.length - 1 - s])) {
                map[a.length - 1 - s] = b.length - 1 - s;
                s++;
            }
            blocks.add(new int[]{p, a.length - p - s, p, b.length - p - s});
        }

        for (int[] blk : blocks) {
            int aStart = blk[0], aLen = blk[1], bStart = blk[2], bLen = blk[3];
            if (positional) {
                for (int k = 0; k < aLen; k++) {
                    map[aStart + k] = k < bLen ? bStart + k : -1;
                }
            } else {
                matchSimilar(a, b, aStart, aLen, bStart, bLen, wanted, map);
            }
        }
        return map;
    }

    /**
     * 在替换块中为旧行寻找足够相似的新行（保持先后顺序，不交叉）
     */
    private static void matchSimilar(String[] a, String[] b, int aStart, int aLen, int bStart, int bLen,
                                     boolean[] wanted, int[] map) {
        int next = bStart;
        int bEnd = bStart + bLen;
        for (int k = 0; k < aLen; k++) {
            int i = aStart + k;
            if (wanted != null && !wanted[i]) {
                continue;
            }
            int pos = bStart + Math.min(k, Math.max(0, bLen - 1));
            int from = Math.max(next, pos - SIMILAR_SEARCH);
            int to = Math.min(bEnd - 1, pos + SIMILAR_SEARCH);
            int best = -1;
            double bestSim = 0;
            for (int j = from; j <= to; j++) {
                double sim = similarity(a[i], b[j]);
                if (sim < SIMILARITY) {
                    continue;
                }
                if (best < 0 || sim > bestSim || (sim == bestSim && Math.abs(j - pos) < Math.abs(best - pos))) {
                    best = j;
                    bestSim = sim;
                }
            }
            if (best >= 0) {
                map[i] = best;
                next = best + 1;
            }
        }
    }

    /**
     * 两行代码的相似度：1 - 编辑距离 / 较长行的长度
     */
    static double similarity(String x, String y) {
        if (x.equals(y)) {
            return 1;
        }
        if (x.length() > SIMILAR_MAX_CHARS) {
            x = x.substring(0, SIMILAR_MAX_CHARS);
        }
        if (y.length() > SIMILAR_MAX_CHARS) {
            y = y.substring(0, SIMILAR_MAX_CHARS);
        }
        int max = Math.max(x.length(), y.length());
        if (max == 0) {
            return 1;
        }
        int[] prev = new int[y.length() + 1];
        int[] cur = new int[y.length() + 1];
        for (int j = 0; j <= y.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= x.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= y.length(); j++) {
                int cost = x.charAt(i - 1) == y.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] tmp = prev;
            prev = cur;
            cur = tmp;
        }
        return 1 - (double) prev[y.length()] / max;
    }
}
