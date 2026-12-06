package com.jobpilot.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.application.service.MaterialVersionDiffEngine.DiffLine;
import com.jobpilot.application.service.MaterialVersionDiffEngine.LineType;
import com.jobpilot.application.service.MaterialVersionDiffEngine.Result;

/**
 * 材料版本差分器单元测试（E.20-A）。
 *
 * <p>纯函数，不连数据库、不启 Spring、不依赖时钟与仓储。
 * 覆盖：完全一致、单侧新增/删除、行替换、空正文、CJK、换行符归一、尾部换行、
 * 行号口径、确定性、以及超出 {@code MAX_LCS_CELLS} 时的降级路径。
 */
class MaterialVersionDiffEngineTest {

    @Test
    @DisplayName("两段完全一致：identical=true，全部为 unchanged，行号两侧对齐")
    void identicalContents() {
        Result result = MaterialVersionDiffEngine.diff("第一行\n第二行", "第一行\n第二行");

        assertThat(result.identical()).isTrue();
        assertThat(result.addedLines()).isZero();
        assertThat(result.removedLines()).isZero();
        assertThat(result.unchangedLines()).isEqualTo(2);
        assertThat(result.lines()).extracting(DiffLine::type)
                .containsExactly(LineType.UNCHANGED, LineType.UNCHANGED);
        assertThat(result.lines().get(1).baseLineNo()).isEqualTo(2);
        assertThat(result.lines().get(1).targetLineNo()).isEqualTo(2);
    }

    @Test
    @DisplayName("中间插入一行：只产生 1 处 added，其余 unchanged 行号两侧均正确")
    void insertedLine() {
        Result result = MaterialVersionDiffEngine.diff("A\nC", "A\nB\nC");

        assertThat(result.addedLines()).isEqualTo(1);
        assertThat(result.removedLines()).isZero();
        assertThat(result.unchangedLines()).isEqualTo(2);

        DiffLine added = result.lines().stream()
                .filter(line -> line.type() == LineType.ADDED).findFirst().orElseThrow();
        assertThat(added.text()).isEqualTo("B");
        assertThat(added.baseLineNo()).isNull();
        assertThat(added.targetLineNo()).isEqualTo(2);
    }

    @Test
    @DisplayName("删除一行：只产生 1 处 removed，基准侧行号保留")
    void removedLine() {
        Result result = MaterialVersionDiffEngine.diff("A\nB\nC", "A\nC");

        assertThat(result.addedLines()).isZero();
        assertThat(result.removedLines()).isEqualTo(1);

        DiffLine removed = result.lines().stream()
                .filter(line -> line.type() == LineType.REMOVED).findFirst().orElseThrow();
        assertThat(removed.text()).isEqualTo("B");
        assertThat(removed.baseLineNo()).isEqualTo(2);
        assertThat(removed.targetLineNo()).isNull();
    }

    @Test
    @DisplayName("替换一行：表现为 removed + added（行语义不做字符级高亮）")
    void replacedLine() {
        Result result = MaterialVersionDiffEngine.diff("负责后端开发", "负责后端与前端开发");

        assertThat(result.addedLines()).isEqualTo(1);
        assertThat(result.removedLines()).isEqualTo(1);
        assertThat(result.unchangedLines()).isZero();
        assertThat(result.lines()).extracting(DiffLine::type)
                .containsExactlyInAnyOrder(LineType.REMOVED, LineType.ADDED);
    }

    @Test
    @DisplayName("空基准 → 目标全部为 added；空目标 → 基准全部为 removed")
    void emptySides() {
        Result fromEmpty = MaterialVersionDiffEngine.diff("", "A\nB");
        assertThat(fromEmpty.addedLines()).isEqualTo(2);
        assertThat(fromEmpty.removedLines()).isZero();
        assertThat(fromEmpty.unchangedLines()).isZero();

        Result toEmpty = MaterialVersionDiffEngine.diff("A\nB", "");
        assertThat(toEmpty.addedLines()).isZero();
        assertThat(toEmpty.removedLines()).isEqualTo(2);
        assertThat(toEmpty.unchangedLines()).isZero();

        Result bothEmpty = MaterialVersionDiffEngine.diff("", "");
        assertThat(bothEmpty.lines()).isEmpty();
        assertThat(bothEmpty.identical()).isTrue();
    }

    @Test
    @DisplayName("空正文是 0 行，不是 1 个空行")
    void emptyContentHasNoLines() {
        assertThat(MaterialVersionDiffEngine.splitLines("")).isEmpty();
        assertThat(MaterialVersionDiffEngine.splitLines(null)).isEmpty();
        assertThat(MaterialVersionDiffEngine.splitLines("A")).containsExactly("A");
    }

    @Test
    @DisplayName("CRLF 与 LF 视为同一行内容（仅归一换行符，不归一空白）")
    void crlfEqualsLf() {
        Result result = MaterialVersionDiffEngine.diff("A\r\nB", "A\nB");
        assertThat(result.identical()).isTrue();

        Result withSpaces = MaterialVersionDiffEngine.diff("A\nB", "A \nB");
        assertThat(withSpaces.identical()).isFalse();
    }

    @Test
    @DisplayName("尾部换行差异被如实体现为一行删除（不静默吞掉）")
    void trailingNewlineIsVisible() {
        Result result = MaterialVersionDiffEngine.diff("A\n", "A");
        assertThat(result.unchangedLines()).isEqualTo(1);
        assertThat(result.removedLines()).isEqualTo(1);
        assertThat(result.lines().get(result.lines().size() - 1).text()).isEmpty();
    }

    @Test
    @DisplayName("CJK 与标点原样保留，不做任何裁剪或转义")
    void cjkPreserved() {
        String text = "熟悉 Java、Spring Boot；有 3 年经验（含实习）。";
        Result result = MaterialVersionDiffEngine.diff(text, text + "\n加分项：开源贡献");

        assertThat(result.addedLines()).isEqualTo(1);
        assertThat(result.lines().get(0).text()).isEqualTo(text);
        assertThat(result.lines().get(1).text()).isEqualTo("加分项：开源贡献");
    }

    @Test
    @DisplayName("相同输入重复计算结果完全一致（确定性，无隐式状态）")
    void deterministic() {
        String base = "A\nB\nC\nD";
        String target = "A\nC\nD\nE";

        Result first = MaterialVersionDiffEngine.diff(base, target);
        Result second = MaterialVersionDiffEngine.diff(base, target);

        assertThat(first.lines()).isEqualTo(second.lines());
        assertThat(first.addedLines()).isEqualTo(second.addedLines());
        assertThat(first.removedLines()).isEqualTo(second.removedLines());
    }

    @Test
    @DisplayName("超出 LCS 单元上限时降级为整段替换：仍不漏变化、不编造变化")
    void degradesButStaysCorrect() {
        int baseSize = 600;
        int targetSize = 600;
        List<String> base = new ArrayList<>();
        List<String> target = new ArrayList<>();
        for (int index = 0; index < baseSize; index++) {
            base.add("旧-" + index);
        }
        for (int index = 0; index < targetSize; index++) {
            target.add("新-" + index);
        }
        // 600 × 600 = 360000 > MAX_LCS_CELLS(250000)，走降级分支
        assertThat((long) baseSize * targetSize)
                .isGreaterThan(MaterialVersionDiffEngine.MAX_LCS_CELLS);

        Result result = MaterialVersionDiffEngine.diffLines(base, target);

        assertThat(result.removedLines()).isEqualTo(baseSize);
        assertThat(result.addedLines()).isEqualTo(targetSize);
        assertThat(result.lines()).hasSize(baseSize + targetSize);
        assertThat(result.lines().get(0).type()).isEqualTo(LineType.REMOVED);
        assertThat(result.lines().get(result.lines().size() - 1).type()).isEqualTo(LineType.ADDED);
    }

    @Test
    @DisplayName("降级分支同样保留公共前后缀（只对中段整段替换）")
    void degradationKeepsCommonEdges() {
        List<String> base = new ArrayList<>(List.of("HEAD"));
        List<String> target = new ArrayList<>(List.of("HEAD"));
        for (int index = 0; index < 600; index++) {
            base.add("旧-" + index);
            target.add("新-" + index);
        }
        base.add("TAIL");
        target.add("TAIL");

        Result result = MaterialVersionDiffEngine.diffLines(base, target);

        assertThat(result.lines().get(0).type()).isEqualTo(LineType.UNCHANGED);
        assertThat(result.lines().get(0).text()).isEqualTo("HEAD");
        DiffLine last = result.lines().get(result.lines().size() - 1);
        assertThat(last.type()).isEqualTo(LineType.UNCHANGED);
        assertThat(last.text()).isEqualTo("TAIL");
        assertThat(result.unchangedLines()).isEqualTo(2);
        assertThat(result.removedLines()).isEqualTo(600);
        assertThat(result.addedLines()).isEqualTo(600);
    }
}
