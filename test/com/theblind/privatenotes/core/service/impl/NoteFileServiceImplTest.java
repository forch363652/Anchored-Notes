package com.theblind.privatenotes.core.service.impl;

import com.theblind.privatenotes.core.Config;
import com.theblind.privatenotes.core.NoteFile;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Map;
import java.util.HashMap;
import java.util.stream.Stream;

/**
 * NoteFileServiceImpl 的回归测试：分支切换相关的注释迁移。
 * 运行方式与 run-line-tracker-tests.sh 相同（需要 IDE lib、Gson、Hutool 在 classpath 中）。
 */
public class NoteFileServiceImplTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        run("切换前文件在本次会话中打开过：切分支后注释保留", NoteFileServiceImplTest::switchWithCachedVersion);
        run("新会话中切分支（文件未打开）：注释跟随迁移", NoteFileServiceImplTest::switchWithoutCachedVersion);
        run("新会话切分支后再切回：注释保留且旧存储被清理", NoteFileServiceImplTest::switchBackAndForthInNewSession);
        run("[端到端] IDE 关闭时切分支：\"}\" 上的注释经磁盘读写后仍能按上下文定位", NoteFileServiceImplTest::braceNoteSurvivesOfflineSwitch);
        run("[端到端] IDE 关闭时切分支：无锚点旧数据转为待恢复", NoteFileServiceImplTest::legacyNoteOfflineSwitchOrphaned);
        run("[端到端] 文档已加载时切分支：不标记为未校验", NoteFileServiceImplTest::loadedDocumentNotMarkedMigrated);

        System.out.println();
        System.out.println("通过: " + passed + "  失败: " + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    static void switchWithCachedVersion() throws Exception {
        Config cfg = BranchSwitchHarness.newConfig("T1");
        Path src = BranchSwitchHarness.newSourceFile("T1", BranchSwitchHarness.BRANCH_A);
        File f = src.toFile();
        NoteFileServiceImpl s = BranchSwitchHarness.newService(cfg);

        s.saveNote(f, 2, "注释B", new Object[0]);
        BranchSwitchHarness.write(src, BranchSwitchHarness.BRANCH_B);
        s.updateVersion(src.toString());

        expectNotes("切分支后", s.get(f), map(2, "注释B"));
        expectStorageCount("切分支后", 1);
    }

    static void switchWithoutCachedVersion() throws Exception {
        Config cfg = BranchSwitchHarness.newConfig("T2");
        Path src = BranchSwitchHarness.newSourceFile("T2", BranchSwitchHarness.BRANCH_A);
        File f = src.toFile();

        // 上一次会话：添加注释后关闭
        BranchSwitchHarness.newService(cfg).saveNote(f, 2, "注释B", new Object[0]);

        // 新会话：版本缓存为空，终端切换分支后 IDE 收到内容变化事件
        NoteFileServiceImpl session = BranchSwitchHarness.newService(cfg);
        BranchSwitchHarness.write(src, BranchSwitchHarness.BRANCH_B);
        session.updateVersion(src.toString());

        expectNotes("新会话切分支后", session.get(f), map(2, "注释B"));
        expectStorageCount("新会话切分支后", 1);

        // 打开文件时的 realign：注释锚定的是 "int b = 2;"，它在分支B中下移到第 3 行（索引 3），注释应跟随
        session.realign(src.toString(), f, Arrays.asList(BranchSwitchHarness.BRANCH_B));
        expectNotes("新会话打开文件（realign）后", session.get(f), map(3, "注释B"));
        check("注释锚点仍为 int b = 2;", "int b = 2;".equals(session.get(f).getAnchor(3)));
    }

    static void switchBackAndForthInNewSession() throws Exception {
        Config cfg = BranchSwitchHarness.newConfig("T3");
        Path src = BranchSwitchHarness.newSourceFile("T3", BranchSwitchHarness.BRANCH_A);
        File f = src.toFile();
        BranchSwitchHarness.newService(cfg).saveNote(f, 2, "注释B", new Object[0]);

        NoteFileServiceImpl session = BranchSwitchHarness.newService(cfg);
        BranchSwitchHarness.write(src, BranchSwitchHarness.BRANCH_B);
        session.updateVersion(src.toString());
        BranchSwitchHarness.write(src, BranchSwitchHarness.BRANCH_A);
        session.updateVersion(src.toString());

        expectNotes("新会话切回分支A后", session.get(f), map(2, "注释B"));
        expectStorageCount("新会话切回分支A后", 1);
    }

    static final String[] BRACE_A = {"class A {", "  void f() {", "    run();", "  }", "}"};
    static final String[] BRACE_B = {"class A {", "  int x;", "  int y;", "  void f() {", "    run();", "  }", "}"};

    static void braceNoteSurvivesOfflineSwitch() throws Exception {
        Config cfg = BranchSwitchHarness.newConfig("T4");
        Path src = BranchSwitchHarness.newSourceFile("T4", BRACE_A);
        File f = src.toFile();
        BranchSwitchHarness.newService(cfg).saveNote(f, 3, "f的结尾", new Object[0]);   // 注释在 f() 的 "}" 上

        // 新会话（只能从磁盘读到上下文）中切分支，然后打开文件
        NoteFileServiceImpl session = BranchSwitchHarness.newService(cfg);
        BranchSwitchHarness.write(src, BRACE_B);
        session.updateVersion(src.toString());
        check("迁移后标记为未校验", session.get(f).isMigrated());
        session.realign(src.toString(), f, Arrays.asList(BRACE_B));

        expectNotes("打开文件后", session.get(f), map(5, "f的结尾"));
        check("校验后清除未校验标记", !session.get(f).isMigrated());
        // 再开一个会话，确认结果已写回磁盘
        expectNotes("重新读取磁盘后", BranchSwitchHarness.newService(cfg).get(f), map(5, "f的结尾"));
    }

    static void legacyNoteOfflineSwitchOrphaned() throws Exception {
        Config cfg = BranchSwitchHarness.newConfig("T5");
        Path src = BranchSwitchHarness.newSourceFile("T5", BranchSwitchHarness.BRANCH_A);
        File f = src.toFile();
        // 手工写一份插件旧版本格式的数据：只有行号和内容，没有锚点、上下文
        NoteFileServiceImpl writer = BranchSwitchHarness.newService(cfg);
        NoteFile legacy = new NoteFile();
        legacy.setFileName("Foo.java");
        legacy.setFileSimpleName("Foo");
        legacy.setFileType("java");
        legacy.setVersion(writer.generateVersion(true, f));
        legacy.setFilePath(f.getCanonicalPath());
        legacy.setNode(2, "旧注释");
        writer.saveNote(legacy);

        NoteFileServiceImpl session = BranchSwitchHarness.newService(cfg);
        BranchSwitchHarness.write(src, BranchSwitchHarness.BRANCH_B);
        session.updateVersion(src.toString());
        session.realign(src.toString(), f, Arrays.asList(BranchSwitchHarness.BRANCH_B));

        NoteFile nf = session.get(f);
        expectNotes("打开文件后", nf, map());
        check("旧注释转为待恢复", nf.getOrphanSize() == 1 && "旧注释".equals(nf.getOrphans().get(0).getContent()));
    }

    static void loadedDocumentNotMarkedMigrated() throws Exception {
        Config cfg = BranchSwitchHarness.newConfig("T6");
        Path src = BranchSwitchHarness.newSourceFile("T6", BranchSwitchHarness.BRANCH_A);
        File f = src.toFile();
        NoteFileServiceImpl s = BranchSwitchHarness.newService(cfg);
        s.documentLoaded = path -> true;
        s.saveNote(f, 2, "注释B", new Object[0]);

        BranchSwitchHarness.write(src, BranchSwitchHarness.BRANCH_B);
        s.updateVersion(src.toString());
        check("文档已加载：行号由文档修改事件维护，不标记为未校验", !s.get(f).isMigrated());
    }

    // ------------------------------------------------------------------ 辅助

    static void expectNotes(String step, NoteFile nf, Map<Integer, String> expected) {
        Map<Integer, String> actual = nf == null || nf.getNotes() == null ? null : nf.getNotes();
        check(step + "注释应为 " + expected + "，实际 " + actual, expected.equals(actual));
    }

    static void expectStorageCount(String step, int expected) throws Exception {
        Path dir = Paths.get(System.getProperty("user.home"), ".privateNotes", "harness");
        long count;
        try (Stream<Path> stream = Files.list(dir)) {
            count = stream.filter(p -> p.getFileName().toString().endsWith(".txt")).count();
        }
        check(step + "存储文件应为 " + expected + " 个，实际 " + count, count == expected);
    }

    static Map<Integer, String> map(Object... kv) {
        Map<Integer, String> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((Integer) kv[i], (String) kv[i + 1]);
        }
        return m;
    }

    static void check(String name, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("  失败: " + name);
        }
    }

    static void run(String name, ThrowingRunnable test) {
        int before = failed;
        try {
            test.run();
        } catch (Throwable t) {
            failed++;
            System.out.println("  异常: " + t);
        }
        System.out.println((failed == before ? "[通过] " : "[失败] ") + name);
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }
}
