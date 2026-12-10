package com.theblind.privatenotes.core.util;

import com.theblind.privatenotes.core.NoteFile;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * LineTracker 的单元测试（不依赖 JUnit，直接运行 main）。
 * <p>
 * 覆盖三类场景：
 * 1. 文档编辑时注释跟随代码行移动（插入、删除、整体替换），不会互相覆盖或串行；
 * 2. 所在行被删除的注释成为孤立注释，回滚（相同代码行重新出现）后自动恢复到原行；
 * 3. 文件在 IDE 之外被修改后（realign），注释按锚点重新定位。
 * <p>
 * 运行方式见同目录说明：javac 编译后 java com.theblind.privatenotes.core.util.LineTrackerTest
 */
public class LineTrackerTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        run("插入行：注释整体下移一行", LineTrackerTest::insertAboveMovesNoteDown);
        run("删除上方的行：注释上移一行", LineTrackerTest::deleteAboveMovesNoteUp);
        run("删除注释所在行：注释变为孤立注释，不挂到相邻行", LineTrackerTest::deleteNotedLineOrphansNote);
        run("回滚（恢复被删行）：孤立注释自动回到原行", LineTrackerTest::revertRestoresOrphan);
        run("整体替换文件内容再回滚：注释回到原行", LineTrackerTest::wholeFileReplaceThenRevert);
        run("连续多条注释移动时互不覆盖、不丢失", LineTrackerTest::multipleNotesDoNotCollide);
        run("外部修改后 realign：按锚点移动注释", LineTrackerTest::realignMovesByAnchor);
        run("外部删除锚点行后 realign：变为孤立注释，再出现时恢复", LineTrackerTest::realignOrphanThenRestore);
        run("重复代码行：选择离原行号最近的一处", LineTrackerTest::duplicateAnchorPicksNearest);
        run("孤立注释数量上限：超过 MAX_ORPHANS 时丢弃最旧的", LineTrackerTest::orphanCapIsEnforced);

        // ---- 串行回归：之前会错位的场景
        run("[修复1] 切分支时注释所在代码块被整块替换：转为待恢复，不挂到别的代码上", LineTrackerTest::blockReplacedOrphansNote);
        run("[修复1] 整块替换中只改了几个字符的行：注释跟随", LineTrackerTest::blockReplacedSimilarLineFollows);
        run("[修复1] 替换后再回滚：注释自动回到原行", LineTrackerTest::blockReplacedThenRevertRestores);
        run("[修复2] IDE 外修改：\"}\" 上的注释按上下文找到原位置", LineTrackerTest::closingBraceRelocatedByContext);
        run("[修复2] IDE 外修改：\"}\" 的上下文对不上时转为待恢复，不留在原行号", LineTrackerTest::closingBraceWithoutMatchOrphans);
        run("[修复2] IDE 外修改：重复代码行按上下文选对位置", LineTrackerTest::duplicateResolvedByContext);
        run("[修复2] 同一行号上恰好是另一处相同代码：按上下文移到正确位置", LineTrackerTest::sameIndexWrongDuplicateMoves);
        run("[修复2] 文档编辑时刷新上下文，之后 IDE 外修改仍能定位", LineTrackerTest::contextRefreshedByEditsThenRealign);
        run("[修复3] 无锚点旧数据 + 未校验的版本迁移：转为待恢复", LineTrackerTest::legacyWithoutAnchorAfterMigrationOrphans);
        run("[修复3] 无锚点旧数据 + 行号可信：补上锚点和上下文", LineTrackerTest::legacyWithoutAnchorBackfilled);
        run("[修复3] 未校验期间的文档编辑不固化锚点，交给 realign", LineTrackerTest::migratedEditDoesNotCementAnchors);

        // ---- 日常编辑行为保持不变
        run("[保持] 在注释所在行打字：注释跟随", LineTrackerTest::typingOnNotedLineFollows);
        run("[保持] 清空注释所在行再重写：注释跟随", LineTrackerTest::clearingNotedLineFollows);
        run("[保持] 在注释所在行中间回车拆行：注释留在第一段", LineTrackerTest::enterSplitKeepsNote);
        run("[保持] 删除重复代码时只孤立被删的那一处", LineTrackerTest::deleteOneOfDuplicates);
        run("[兼容] 没有上下文的旧数据：重复行仍按就近选择", LineTrackerTest::noContextFallsBackToNearest);

        System.out.println();
        System.out.println("通过: " + passed + "  失败: " + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------------------------------------------------------- 测试用例

    static void insertAboveMovesNoteDown() {
        List<String> old = doc("a", "b", "c", "d", "e");
        NoteFile nf = notesAt(old, 3);            // 注释在 d 上
        edit(nf, old, doc("a", "X", "b", "c", "d", "e"));

        expectNotes(nf, map(4, "n3"));
        expectAnchor(nf, 4, "d");
    }

    static void deleteAboveMovesNoteUp() {
        List<String> old = doc("a", "b", "c", "d", "e");
        NoteFile nf = notesAt(old, 3);
        edit(nf, old, doc("a", "c", "d", "e"));    // 删除 b

        expectNotes(nf, map(2, "n3"));
        expectAnchor(nf, 2, "d");
    }

    static void deleteNotedLineOrphansNote() {
        List<String> old = doc("a", "b", "c", "d", "e");
        NoteFile nf = notesAt(old, 3);
        edit(nf, old, doc("a", "b", "c", "e"));    // 删除 d（注释所在行）

        expectNotes(nf, map());                    // 不能被挤到别的行上
        expectOrphans(nf, "n3", "d");
    }

    static void revertRestoresOrphan() {
        // 使用真实代码行：LineTracker 只用有字母或数字、长度 >= 2 的行做锚点
        List<String> old = doc("int a = 1;", "int b = 2;", "int c = 3;", "int d = 4;", "int e = 5;");
        NoteFile nf = notesAt(old, 3);             // 注释在 "int d = 4;" 上
        List<String> afterDelete = doc("int a = 1;", "int b = 2;", "int c = 3;", "int e = 5;");
        edit(nf, old, afterDelete);
        expectNotes(nf, map());
        expectOrphans(nf, "n3", "int d = 4;");

        edit(nf, afterDelete, old);                // 回滚
        expectNotes(nf, map(3, "n3"));
        expectAnchor(nf, 3, "int d = 4;");
        expectOrphans(nf);                         // 孤立注释已消费
    }

    static void wholeFileReplaceThenRevert() {
        List<String> original = doc("L0", "L1", "L2", "L3", "L4", "L5", "L6", "L7", "L8", "L9");
        NoteFile nf = notesAt(original, 2, 7);     // 注释在 L2 和 L7 上

        // 模拟 git checkout 到另一版本：删掉前两行，中间插入 NEW
        List<String> changed = doc("L2", "L3", "L4", "NEW", "L5", "L6", "L7", "L8", "L9");
        edit(nf, original, changed);
        expectNotes(nf, map(0, "n2", 6, "n7"));

        // 再回滚到原始版本
        edit(nf, changed, original);
        expectNotes(nf, map(2, "n2", 7, "n7"));
        expectAnchor(nf, 2, "L2");
        expectAnchor(nf, 7, "L7");
    }

    static void multipleNotesDoNotCollide() {
        List<String> old = doc("a", "b", "c", "d", "e", "f", "g", "h");
        NoteFile nf = notesAt(old, 5, 6, 7);       // f, g, h 上各有注释
        edit(nf, old, doc("a", "b", "f", "g", "h")); // 删除 c d e

        expectNotes(nf, map(2, "n5", 3, "n6", 4, "n7"));
        expectOrphans(nf);
    }

    static void realignMovesByAnchor() {
        NoteFile nf = new NoteFile();
        nf.setNotes(map(4, "n"));
        nf.setAnchors(map(4, "target"));
        List<String> lines = doc("x", "y", "z", "w", "other", "v", "target");

        LineTracker.realign(nf, lines);

        expectNotes(nf, map(6, "n"));
        expectAnchor(nf, 6, "target");
    }

    static void realignOrphanThenRestore() {
        NoteFile nf = new NoteFile();
        nf.setNotes(map(4, "n"));
        nf.setAnchors(map(4, "gone"));

        LineTracker.realign(nf, doc("x", "y", "z", "w", "q"));
        expectNotes(nf, map());
        expectOrphans(nf, "n", "gone");

        LineTracker.realign(nf, doc("x", "gone", "z"));
        expectNotes(nf, map(1, "n"));
        expectOrphans(nf);
    }

    static void duplicateAnchorPicksNearest() {
        NoteFile nf = new NoteFile();
        nf.setNotes(map(8, "n"));
        nf.setAnchors(map(8, "return null;"));
        // 原行 8 的内容被改掉；文件中 return null; 出现在第 1 行和第 7 行，应选第 7 行
        List<String> lines = doc("a", "return null;", "b", "c", "d", "e", "f", "return null;", "g", "h");

        LineTracker.realign(nf, lines);

        expectNotes(nf, map(7, "n"));
    }

    static void orphanCapIsEnforced() {
        NoteFile nf = new NoteFile();
        nf.setNotes(map(0, "keep"));
        nf.setAnchors(map(0, "keep-line"));
        for (int i = 0; i < LineTracker.MAX_ORPHANS + 50; i++) {
            nf.orphans().add(new NoteFile.Orphan("o" + i, "anchor-" + i, i));
        }

        // 任意一次改动都会触发裁剪
        LineTracker.applyChange(nf, 0, 0, doc("keep-line"), doc("keep-line"));

        check("孤立注释裁剪到上限", nf.orphans().size() == LineTracker.MAX_ORPHANS,
                "实际 " + nf.orphans().size());
        String newest = "o" + (LineTracker.MAX_ORPHANS + 49);
        String last = nf.orphans().get(nf.orphans().size() - 1).getContent();
        check("保留的是最新的注释", newest.equals(last), "实际 " + last);
    }

    // ---------------------------------------------------------------- 串行回归

    static void blockReplacedOrphansNote() {
        List<String> old = doc("void f() {", "  init();", "  foo();", "  done();", "}");
        List<String> now = doc("void f() {", "  setup();", "  bar();", "  done();", "}");
        NoteFile nf = notesAt(old, 2);                     // 注释在 foo(); 上
        reload(nf, old, now);

        expectNotes(nf, map());
        expectOrphans(nf, "n2", "foo();");
    }

    static void blockReplacedSimilarLineFollows() {
        List<String> old = doc("void f() {", "  init(a);", "  foo(a, b);", "  done();", "}");
        List<String> now = doc("void f() {", "  setupAll();", "  foo(a, c);", "  done();", "}");
        NoteFile nf = notesAt(old, 2);
        reload(nf, old, now);

        expectNotes(nf, map(2, "n2"));
        expectAnchor(nf, 2, "foo(a, c);");
    }

    static void blockReplacedThenRevertRestores() {
        List<String> old = doc("void f() {", "  init();", "  foo();", "  done();", "}");
        List<String> now = doc("void f() {", "  setup();", "  bar();", "  done();", "}");
        NoteFile nf = notesAt(old, 2);
        reload(nf, old, now);
        reload(nf, now, old);

        expectNotes(nf, map(2, "n2"));
        expectOrphans(nf);
    }

    static void closingBraceRelocatedByContext() {
        List<String> old = doc("class A {", "  void f() {", "    run();", "  }", "}");
        NoteFile nf = notesAt(old, 3);                     // 注释在 f() 的 "}" 上
        LineTracker.realign(nf, doc("class A {", "  int x;", "  int y;", "  void f() {", "    run();", "  }", "}"));

        expectNotes(nf, map(5, "n3"));
    }

    static void closingBraceWithoutMatchOrphans() {
        List<String> old = doc("class A {", "  void f() {", "    run();", "  }", "}");
        NoteFile nf = notesAt(old, 3);
        // f() 整个被删掉，换成了别的方法
        LineTracker.realign(nf, doc("class A {", "  int x;", "  int y;", "  void g() {", "    other();", "  }", "}"));

        expectNotes(nf, map());
        expectOrphans(nf, "n3", "}");
    }

    static void duplicateResolvedByContext() {
        List<String> old = doc("void a() {", "  log();", "  log2();", "  log3();", "  check();", "  x();",
                "  y();", "  z();", "  w();", "  return null;", "}", "void b() {", "  return null;", "}");
        NoteFile nf = notesAt(old, 9);                     // a() 中的 return null;
        // a() 中间删了 8 行；b() 前面插入了几行，使 b() 中的 return null; 离原行号更近
        List<String> now = doc("void a() {", "  return null;", "}", "void c() {", "  q();", "}", "void d() {",
                "  r();", "}", "void b() {", "  return null;", "}");
        LineTracker.realign(nf, now);

        expectNotes(nf, map(1, "n9"));
    }

    static void sameIndexWrongDuplicateMoves() {
        List<String> old = doc("void a() {", "  prepare();", "  return null;", "}",
                "void b() {", "  cleanup();", "  return null;", "}");
        NoteFile nf = notesAt(old, 2);                     // a() 中的 return null;
        // a() 被移到了文件末尾，第 2 行现在是 b() 中的 return null;
        List<String> now = doc("void b() {", "  cleanup();", "  return null;", "}",
                "void a() {", "  prepare();", "  return null;", "}");
        LineTracker.realign(nf, now);

        expectNotes(nf, map(6, "n2"));
    }

    static void contextRefreshedByEditsThenRealign() {
        List<String> v1 = doc("class A {", "  void f() {", "    run();", "  }", "}");
        NoteFile nf = notesAt(v1, 3);                      // f() 的 "}"
        // 在 IDE 里把 run(); 改成 runFast();（打字），上下文随之刷新
        List<String> v2 = doc("class A {", "  void f() {", "    runFast();", "  }", "}");
        edit(nf, v1, v2, true);
        // 之后在 IDE 外上方插入两行
        LineTracker.realign(nf, doc("class A {", "  int x;", "  int y;", "  void f() {", "    runFast();", "  }", "}"));

        expectNotes(nf, map(5, "n3"));
    }

    static void legacyWithoutAnchorAfterMigrationOrphans() {
        NoteFile nf = new NoteFile();
        nf.setNotes(map(2, "legacy"));                     // 旧数据：没有锚点
        nf.setMigrated(true);
        LineTracker.realign(nf, doc("// header", "import x;", "class A {", "  void target() {}", "}"));

        expectNotes(nf, map());
        check("转为待恢复", nf.getOrphanSize() == 1 && "legacy".equals(nf.getOrphans().get(0).getContent()), "");
        check("校验后清除未校验标记", !nf.isMigrated(), "");
    }

    static void legacyWithoutAnchorBackfilled() {
        NoteFile nf = new NoteFile();
        nf.setNotes(map(1, "legacy"));
        List<String> lines = doc("class A {", "  void target() {}", "}");
        LineTracker.realign(nf, lines);

        expectNotes(nf, map(1, "legacy"));
        expectAnchor(nf, 1, "void target() {}");
        check("补上了上下文", nf.getContext(1) != null && nf.getContext(1).size() > 0, "");
    }

    static void migratedEditDoesNotCementAnchors() {
        // 1) 有锚点的注释：行号 1 实际对应旧内容里的 "foo();"，当前内容里第 1 行是别的代码
        NoteFile nf = new NoteFile();
        nf.setNotes(map(1, "n"));
        nf.setAnchors(map(1, "foo();"));
        nf.setMigrated(true);
        List<String> before = doc("a();", "other();", "b();", "foo();");
        List<String> after = doc("a();", "other();", "b();", "foo();", "c();");
        edit(nf, before, after, true);                     // 在文件末尾追加一行
        expectAnchor(nf, 1, "foo();");                     // 没有被改成 other();
        LineTracker.realign(nf, after);
        expectNotes(nf, map(3, "n"));

        // 2) 没有锚点的旧注释：未校验期间的编辑不能把当前行（other();）补成它的锚点
        NoteFile legacy = new NoteFile();
        legacy.setNotes(map(1, "legacy"));
        legacy.setMigrated(true);
        edit(legacy, before, after, true);
        check("未校验期间不补锚点", legacy.getAnchor(1) == null, "实际 " + legacy.getAnchor(1));
        LineTracker.realign(legacy, after);
        expectNotes(legacy, map());
        check("转为待恢复", legacy.getOrphanSize() == 1, "");
    }

    // ---------------------------------------------------------------- 日常编辑

    static void typingOnNotedLineFollows() {
        List<String> v1 = doc("a();", "foo();", "b();");
        NoteFile nf = notesAt(v1, 1);
        List<String> v2 = doc("a();", "foo(1);", "b();");
        edit(nf, v1, v2, true);
        List<String> v3 = doc("a();", "completelyDifferent();", "b();");
        edit(nf, v2, v3, true);

        expectNotes(nf, map(1, "n1"));
        expectAnchor(nf, 1, "completelyDifferent();");
    }

    static void clearingNotedLineFollows() {
        List<String> v1 = doc("a();", "foo();", "b();");
        NoteFile nf = notesAt(v1, 1);
        List<String> v2 = doc("a();", "", "b();");
        edit(nf, v1, v2, true);
        List<String> v3 = doc("a();", "bar();", "b();");
        edit(nf, v2, v3, true);

        expectNotes(nf, map(1, "n1"));
    }

    static void enterSplitKeepsNote() {
        List<String> v1 = doc("a();", "foo(); bar();", "b();");
        NoteFile nf = notesAt(v1, 1);
        // 只有被拆的那一行作为修改区域（与真实的回车事件一致）
        LineTracker.applyChange(nf, 1, 1, doc("foo(); bar();"), doc("foo();", " bar();"),
                doc("a();", "foo();", " bar();", "b();"));

        expectNotes(nf, map(1, "n1"));
    }

    static void deleteOneOfDuplicates() {
        List<String> v1 = doc("x();", "return null;", "y();", "return null;", "z();");
        NoteFile nf = notesAt(v1, 1, 3);
        List<String> v2 = doc("x();", "y();", "return null;", "z();");   // 删掉第一处
        edit(nf, v1, v2, true);

        expectNotes(nf, map(2, "n3"));
        expectOrphans(nf, "n1", "return null;");
    }

    static void noContextFallsBackToNearest() {
        NoteFile nf = new NoteFile();
        nf.setNotes(map(8, "n"));
        nf.setAnchors(map(8, "return null;"));             // 旧数据：有锚点、没有上下文
        LineTracker.realign(nf, doc("a", "return null;", "b", "c", "d", "e", "f", "return null;", "g", "h"));

        expectNotes(nf, map(7, "n"));
    }

    // ---------------------------------------------------------------- 辅助方法

    /**
     * 模拟切分支 / 回滚时的整文件重载：一次替换整个文档
     */
    static void reload(NoteFile nf, List<String> oldDoc, List<String> newDoc) {
        LineTracker.applyChange(nf, 0, oldDoc.size() - 1, new ArrayList<>(oldDoc), new ArrayList<>(newDoc),
                new ArrayList<>(newDoc));
    }

    /**
     * 构造一个 NoteFile：指定行上有注释，内容为 "n" + 行号，锚点和上下文按该行当前内容记录
     */
    static NoteFile notesAt(List<String> doc, int... lines) {
        NoteFile nf = new NoteFile();
        Map<Integer, String> notes = new HashMap<>();
        for (int line : lines) {
            notes.put(line, "n" + line);
        }
        nf.setNotes(notes);
        for (int line : lines) {
            LineTracker.bind(nf, line, doc);
        }
        return nf;
    }

    static void edit(NoteFile nf, List<String> oldDoc, List<String> newDoc) {
        edit(nf, oldDoc, newDoc, false);
    }

    /**
     * 模拟一次文档编辑：找出公共前缀和后缀，把中间的差异区域交给 LineTracker。
     * 与 PrivateNotesDocumentListener 一样，修改区域至少包含一行旧文本。
     *
     * @param withDoc 是否同时传入完整的新文档（真实监听器会传入，用于刷新上下文）
     */
    static void edit(NoteFile nf, List<String> oldDoc, List<String> newDoc, boolean withDoc) {
        int p = 0;
        while (p < oldDoc.size() && p < newDoc.size() && oldDoc.get(p).equals(newDoc.get(p))) {
            p++;
        }
        if (p >= oldDoc.size()) {
            p = oldDoc.size() - 1;
        }
        int s = 0;
        while (s < oldDoc.size() - p - 1 && s < newDoc.size() - p
                && oldDoc.get(oldDoc.size() - 1 - s).equals(newDoc.get(newDoc.size() - 1 - s))) {
            s++;
        }
        int oldEnd = oldDoc.size() - 1 - s;
        List<String> oldLines = new ArrayList<>(oldDoc.subList(p, oldEnd + 1));
        List<String> newLines = new ArrayList<>(newDoc.subList(p, newDoc.size() - s));
        LineTracker.applyChange(nf, p, oldEnd, oldLines, newLines, withDoc ? new ArrayList<>(newDoc) : null);
    }

    static List<String> doc(String... lines) {
        return new ArrayList<>(Arrays.asList(lines));
    }

    static Map<Integer, String> map(Object... kv) {
        Map<Integer, String> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((Integer) kv[i], (String) kv[i + 1]);
        }
        return m;
    }

    static void expectNotes(NoteFile nf, Map<Integer, String> expected) {
        Map<Integer, String> actual = nf.getNotes() == null ? new HashMap<>() : nf.getNotes();
        check("注释位置 " + expected + "，实际 " + actual, actual.equals(expected),
                "expected=" + expected + " actual=" + actual);
    }

    static void expectAnchor(NoteFile nf, int line, String anchor) {
        String actual = nf.getAnchor(line);
        check("第 " + line + " 行锚点为 " + anchor + "，实际 " + actual, Objects.equals(anchor, actual), "");
    }

    static void expectOrphans(NoteFile nf, String... contentAndAnchor) {
        List<NoteFile.Orphan> orphans = nf.getOrphans() == null ? new ArrayList<>() : nf.getOrphans();
        int expectedCount = contentAndAnchor.length / 2;
        boolean ok = orphans.size() == expectedCount;
        for (int i = 0; ok && i < expectedCount; i++) {
            NoteFile.Orphan o = orphans.get(i);
            ok = Objects.equals(o.getContent(), contentAndAnchor[2 * i])
                    && Objects.equals(o.getAnchor(), contentAndAnchor[2 * i + 1]);
        }
        check("孤立注释 " + Arrays.toString(contentAndAnchor) + "，实际数量 " + orphans.size(), ok, "");
    }

    static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("  失败: " + name + (detail.isEmpty() ? "" : " (" + detail + ")"));
        }
    }

    static void run(String name, Runnable test) {
        int before = failed;
        try {
            test.run();
        } catch (Throwable t) {
            failed++;
            System.out.println("  异常: " + t);
        }
        System.out.println((failed == before ? "[通过] " : "[失败] ") + name);
    }
}
