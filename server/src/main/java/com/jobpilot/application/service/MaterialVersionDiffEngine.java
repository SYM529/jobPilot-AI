package com.jobpilot.application.service;

import java.util.ArrayList;
import java.util.List;

/**
 * 材料版本正文的行级差分器（E.20-A）。
 *
 * <h2>为什么是一个不依赖任何仓储的纯函数</h2>
 * <p>版本对比只做"两段已存在的不可变正文之间发生了什么"，不读库、不写状态、
 * 不改变任何版本记录。把它做成无状态纯函数有三个直接好处：
 * <ol>
 *   <li><b>可判定</b>：同样的两段输入永远得到同样的输出，便于单测穷举边界；</li>
 *   <li><b>不引入新依赖</b>：不注入 Clock、不注入仓储，装配点不需要改动；</li>
 *   <li><b>不会伪造</b>：算法只陈述"这些行在基准里存在 / 在目标里存在"，
 *       不对业务含义做任何推断。</li>
 * </ol>
 *
 * <h2>口径（必须诚实声明的三点）</h2>
 * <ul>
 *   <li><b>行语义、非字符语义</b>：按 {@code \n} 切行（兼容 {@code \r\n} / {@code \r}），
 *       行内字符级改动会表现为"删一行 + 加一行"，不做字符级高亮；</li>
 *   <li><b>尾部换行会被如实体现</b>：{@code "a\n"} 与 {@code "a"} 相差一个空行，
 *       因此会显示为一处删除。若业务上认为二者等价，以 {@code contentHash} 为准
 *       ——本引擎不替业务做归一化判断；</li>
 *   <li><b>大文本降级但仍正确</b>：中段行数乘积超过 {@link #MAX_LCS_CELLS} 时，
 *       退化为"整段删除 + 整段新增"。这是<b>正确但非最小</b>的差分，
 *       不会漏掉任何变化，也不会编造未发生的变化。</li>
 * </ul>
 *
 * <h2>不含业务判断</h2>
 * <p>本类不判断"是否可审批""是否超过版本上限""引用是否有效"——那些是
 * {@code ApplicationVersionRepository} 与 {@code ApprovalService} 的既有约束。
 */
public final class MaterialVersionDiffEngine {

    /**
     * 明细矩阵单元上限（中段 base 行数 × target 行数）。
     *
     * <p>取 250000：约等于 500×500 行，足够覆盖正常求职材料（正文通常几十行），
     * 超过后改用整段替换，避免为超长文本付出 O(n×m) 内存。
     */
    public static final int MAX_LCS_CELLS = 250_000;

    private MaterialVersionDiffEngine() {
    }

    /** 行类型（API 取值固定为小写字面量，前端按此渲染）。 */
    public enum LineType {

        /** 两侧都存在且内容相同。 */
        UNCHANGED("unchanged"),

        /** 仅目标（新版本）存在。 */
        ADDED("added"),

        /** 仅基准（旧版本）存在。 */
        REMOVED("removed");

        private final String apiValue;

        LineType(String apiValue) {
            this.apiValue = apiValue;
        }

        public String apiValue() {
            return apiValue;
        }
    }

    /**
     * 一行差分结果。
     *
     * @param baseLineNo   基准版本中的行号（1-based）；REMOVED/UNCHANGED 有值，ADDED 为 null
     * @param targetLineNo 目标版本中的行号（1-based）；ADDED/UNCHANGED 有值，REMOVED 为 null
     * @param text         该行原文（不裁剪、不改写）
     */
    public record DiffLine(LineType type, Integer baseLineNo, Integer targetLineNo, String text) {
    }

    /**
     * 差分结果。
     *
     * @param lines 按文档顺序排列的差分行（UNCHANGED / REMOVED / ADDED 混合）
     */
    public record Result(
            List<DiffLine> lines, int addedLines, int removedLines, int unchangedLines) {

        public Result {
            lines = List.copyOf(lines);
        }

        /** 两段正文在"行集合与顺序"上完全一致（注意：不代表字节一致，字节一致性看 contentHash）。 */
        public boolean identical() {
            return addedLines == 0 && removedLines == 0;
        }
    }

    /**
     * 按行切分正文。
     *
     * <p>统一换行符为 {@code \n} 后切分；末尾换行会产生一个空行元素（如实体现），
     * 空正文返回空列表（0 行，而不是 1 个空行）。
     */
    public static List<String> splitLines(String content) {
        if (content == null || content.isEmpty()) {
            return List.of();
        }
        String normalized = content.replace("\r\n", "\n").replace('\r', '\n');
        List<String> lines = new ArrayList<>();
        int start = 0;
        for (int index = 0; index < normalized.length(); index++) {
            if (normalized.charAt(index) == '\n') {
                lines.add(normalized.substring(start, index));
                start = index + 1;
            }
        }
        // 始终收尾最后一段：末尾换行时它是空串（因此 "a\n" 与 "a" 相差一行）
        lines.add(normalized.substring(start));
        return lines;
    }

    /** 对两段正文求行级差分（{@code null} 视为空正文）。 */
    public static Result diff(String baseContent, String targetContent) {
        List<String> base = splitLines(baseContent);
        List<String> target = splitLines(targetContent);
        return diffLines(base, target);
    }

    /** 对两个已切分的行列表求行级差分（便于调用方复用已切分结果）。 */
    public static Result diffLines(List<String> base, List<String> target) {
        List<DiffLine> out = new ArrayList<>();

        int prefix = 0;
        while (prefix < base.size() && prefix < target.size()
                && base.get(prefix).equals(target.get(prefix))) {
            prefix++;
        }
        int suffix = 0;
        while (suffix < base.size() - prefix && suffix < target.size() - prefix
                && base.get(base.size() - 1 - suffix).equals(target.get(target.size() - 1 - suffix))) {
            suffix++;
        }

        for (int index = 0; index < prefix; index++) {
            out.add(new DiffLine(LineType.UNCHANGED, index + 1, index + 1, base.get(index)));
        }

        int baseMidEnd = base.size() - suffix;
        int targetMidEnd = target.size() - suffix;
        List<String> baseMiddle = base.subList(prefix, baseMidEnd);
        List<String> targetMiddle = target.subList(prefix, targetMidEnd);

        if (baseMiddle.isEmpty()) {
            for (int index = 0; index < targetMiddle.size(); index++) {
                out.add(new DiffLine(LineType.ADDED, null,
                        prefix + index + 1, targetMiddle.get(index)));
            }
        } else if (targetMiddle.isEmpty()) {
            for (int index = 0; index < baseMiddle.size(); index++) {
                out.add(new DiffLine(LineType.REMOVED,
                        prefix + index + 1, null, baseMiddle.get(index)));
            }
        } else if ((long) baseMiddle.size() * targetMiddle.size() <= MAX_LCS_CELLS) {
            out.addAll(lcsDiff(baseMiddle, targetMiddle, prefix));
        } else {
            // 降级：整段删除 + 整段新增（正确、非最小；不猜测行间对应关系）
            for (int index = 0; index < baseMiddle.size(); index++) {
                out.add(new DiffLine(LineType.REMOVED,
                        prefix + index + 1, null, baseMiddle.get(index)));
            }
            for (int index = 0; index < targetMiddle.size(); index++) {
                out.add(new DiffLine(LineType.ADDED, null,
                        prefix + index + 1, targetMiddle.get(index)));
            }
        }

        for (int index = 0; index < suffix; index++) {
            out.add(new DiffLine(LineType.UNCHANGED,
                    baseMidEnd + index + 1, targetMidEnd + index + 1, target.get(targetMidEnd + index)));
        }

        int added = 0;
        int removed = 0;
        int unchanged = 0;
        for (DiffLine line : out) {
            switch (line.type()) {
                case ADDED -> added++;
                case REMOVED -> removed++;
                case UNCHANGED -> unchanged++;
            }
        }
        return new Result(out, added, removed, unchanged);
    }

    /**
     * 中段 LCS 差分；{@code offset} 是已确定相同的前缀行数，用于还原绝对行号。
     */
    private static List<DiffLine> lcsDiff(List<String> baseMid, List<String> targetMid, int offset) {
        int baseSize = baseMid.size();
        int targetSize = targetMid.size();
        int[][] table = new int[baseSize + 1][targetSize + 1];
        for (int i = baseSize - 1; i >= 0; i--) {
            for (int j = targetSize - 1; j >= 0; j--) {
                table[i][j] = baseMid.get(i).equals(targetMid.get(j))
                        ? table[i + 1][j + 1] + 1
                        : Math.max(table[i + 1][j], table[i][j + 1]);
            }
        }

        List<DiffLine> out = new ArrayList<>(baseSize + targetSize);
        int i = 0;
        int j = 0;
        while (i < baseSize && j < targetSize) {
            if (baseMid.get(i).equals(targetMid.get(j))) {
                out.add(new DiffLine(LineType.UNCHANGED,
                        offset + i + 1, offset + j + 1, baseMid.get(i)));
                i++;
                j++;
            } else if (table[i + 1][j] >= table[i][j + 1]) {
                out.add(new DiffLine(LineType.REMOVED, offset + i + 1, null, baseMid.get(i)));
                i++;
            } else {
                out.add(new DiffLine(LineType.ADDED, null, offset + j + 1, targetMid.get(j)));
                j++;
            }
        }
        while (i < baseSize) {
            out.add(new DiffLine(LineType.REMOVED, offset + i + 1, null, baseMid.get(i)));
            i++;
        }
        while (j < targetSize) {
            out.add(new DiffLine(LineType.ADDED, null, offset + j + 1, targetMid.get(j)));
            j++;
        }
        return out;
    }
}
