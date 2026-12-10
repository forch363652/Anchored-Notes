package com.theblind.privatenotes.core.service.impl;

import com.theblind.privatenotes.core.Config;
import com.theblind.privatenotes.core.NoteFile;
import com.theblind.privatenotes.core.service.ConfigService;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 分支切换场景的headless验证（不启动IDE）。
 * 用真实的 NoteFileServiceImpl 模拟“磁盘上的文件内容变化（git checkout）”，
 * 然后调用插件在 VFS 内容变化事件里使用的 updateVersion，观察注释是否跟随。
 * <p>
 * 这是观察性脚本：打印实际结果，不做断言。
 */
public class BranchSwitchHarness {

    static final String[] BRANCH_A = {
            "class Foo {",
            "  int a = 1;",
            "  int b = 2;",
            "}"
    };
    static final String[] BRANCH_B = {
            "// new header",
            "class Foo {",
            "  int a = 1;",
            "  int b = 2;",
            "}"
    };

    public static void main(String[] args) throws Exception {
        scenarioOpenedBeforeSwitch();
        System.out.println();
        scenarioNotOpenedBeforeSwitch();
    }

    /**
     * 场景 A：切分支前，文件在本次会话中被访问过（版本缓存已建立）
     */
    static void scenarioOpenedBeforeSwitch() throws Exception {
        System.out.println("=== 场景A：切换前文件已在本次会话中访问过 ===");
        Config cfg = newConfig("A");
        Path src = newSourceFile("A", BRANCH_A);
        File f = src.toFile();

        NoteFileServiceImpl s = newService(cfg);
        s.saveNote(f, 2, "注释B", new Object[0]);
        print("添加注释后", s, f, src);

        write(src, BRANCH_B);
        s.updateVersion(src.toString());
        print("切到分支B（updateVersion）后", s, f, src);

        write(src, BRANCH_A);
        s.updateVersion(src.toString());
        print("切回分支A（updateVersion）后", s, f, src);
    }

    /**
     * 场景 B：切分支前，这个文件在本次会话中没有被访问过（模拟 IDE 关闭或未打开该文件时切分支）
     */
    static void scenarioNotOpenedBeforeSwitch() throws Exception {
        System.out.println("=== 场景B：切换前文件未在本次会话中访问过（新会话里切分支） ===");
        Config cfg = newConfig("B");
        Path src = newSourceFile("B", BRANCH_A);
        File f = src.toFile();

        // 上一次会话：添加注释，然后关闭 IDE
        NoteFileServiceImpl previous = newService(cfg);
        previous.saveNote(f, 2, "注释B", new Object[0]);
        print("上一次会话添加注释后", previous, f, src);

        // 新会话：全新的服务实例，版本缓存为空；此时在终端切换分支
        NoteFileServiceImpl session = newService(cfg);
        write(src, BRANCH_B);
        session.updateVersion(src.toString());
        print("新会话中切到分支B（updateVersion）后", session, f, src);

        // 新会话中打开文件（插件会调用 realign -> get）
        session.realign(src.toString(), f, Arrays.asList(BRANCH_B));
        print("新会话打开文件（realign）后", session, f, src);

        write(src, BRANCH_A);
        session.updateVersion(src.toString());
        print("切回分支A（updateVersion）后", session, f, src);
    }

    // ------------------------------------------------------------------ 辅助

    static Config newConfig(String tag) throws Exception {
        Path home = Files.createTempDirectory("pn-home-" + tag + "-");
        System.setProperty("user.home", home.toString());
        Config c = new Config();
        c.setUser("harness");
        return c;
    }

    static Path newSourceFile(String tag, String[] lines) throws IOException {
        Path dir = Files.createTempDirectory("pn-work-" + tag + "-");
        Path src = dir.resolve("Foo.java");
        write(src, lines);
        return src;
    }

    static void write(Path p, String... lines) throws IOException {
        Files.write(p, Arrays.asList(lines));
    }

    static NoteFileServiceImpl newService(Config cfg) {
        NoteFileServiceImpl s = new NoteFileServiceImpl();
        s.configService = new ConfigService() {
            @Override
            public Config get() {
                return cfg;
            }

            @Override
            public void save(Config config) {
            }
        };
        s.linesResolver = path -> {
            try {
                return Files.readAllLines(Paths.get(path));
            } catch (IOException e) {
                return null;
            }
        };
        // 模拟 IDE 关闭或文件没打开：文档未加载
        s.documentLoaded = path -> false;
        return s;
    }

    static void print(String step, NoteFileServiceImpl s, File f, Path src) throws Exception {
        NoteFile nf = s.get(f);
        String notes = nf == null ? "null（读不到注释文件）" : String.valueOf(nf.getNotes());
        System.out.println("- " + step + "：注释=" + notes);
        System.out.println("    存储目录中的文件: " + storageFiles(src));
    }

    static String storageFiles(Path src) throws IOException {
        Path dir = Paths.get(System.getProperty("user.home"), ".privateNotes", "harness");
        if (!Files.isDirectory(dir)) {
            return "(无)";
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.map(p -> p.getFileName().toString()).sorted().collect(Collectors.joining(", "));
        }
    }
}
