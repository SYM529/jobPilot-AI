package com.jobpilot.claim.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.claim.domain.ClaimLocator;

import tools.jackson.databind.json.JsonMapper;

/**
 * {@code claim_evidence.locator} 的 JSON 编解码测试。
 *
 * <p><b>为什么有这个测试</b>：{@link LocatorJson} 是"四要素锚点"落库与回读的唯一通道，
 * 一旦 JSON 层"缺键补 0"或"类型放宽"，就会产生"看起来有定位、实际指向第 0 个字符"的假证据。
 *
 * <p><b>本文档化的契约</b>：
 * <ul>
 *   <li>四个键 {@code page / paragraph / char_start / char_end} 必须<b>同时存在</b>；缺任一个即拒绝；</li>
 *   <li>{@code page} 允许显式 {@code null}（Q-25：PDF 无页码场景）；</li>
 *   <li>{@code paragraph} <b>1-based</b>（E.9-R1：第一段 = 1；0 与负数拒绝）；</li>
 *   <li>{@code paragraph} 允许显式 {@code null}（E.9-R2：= 无法确定段落），
 *       但<b>缺键</b>与<b>显式 null</b> 语义不同，前者拒绝；</li>
 *   <li>数值键必须是整数、且落在 int 范围内；</li>
 *   <li>char 区间必须有效（{@code char_end > char_start}），由 {@link ClaimLocator} 兜底。</li>
 * </ul>
 */
class LocatorJsonTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    // ------------------------------------------------------------------
    // 写入
    // ------------------------------------------------------------------

    @Test
    @DisplayName("写入：四要素原样序列化，键名与冻结设计一致（page/paragraph/char_start/char_end）")
    void write_usesFrozenKeyNames() {
        String raw = LocatorJson.write(new ClaimLocator(2, 3, 100, 113));

        assertThat(raw).isEqualTo(
                "{\"page\":2,\"paragraph\":3,\"char_start\":100,\"char_end\":113}");
    }

    @Test
    @DisplayName("写入：page 为 null 时写成 JSON null（不是省略键，也不是 0）")
    void write_nullPage_serializesAsNull() {
        String raw = LocatorJson.write(new ClaimLocator(null, 1, 0, 6));

        assertThat(raw).isEqualTo("{\"page\":null,\"paragraph\":1,\"char_start\":0,\"char_end\":6}");
    }

    @Test
    @DisplayName("写入：paragraph 为 null 时写成 JSON null（键仍在，绝不折算成 0 或 1）")
    void write_nullParagraph_serializesAsNull() {
        String raw = LocatorJson.write(new ClaimLocator(1, null, 0, 6));

        assertThat(raw).isEqualTo("{\"page\":1,\"paragraph\":null,\"char_start\":0,\"char_end\":6}");
    }

    // ------------------------------------------------------------------
    // 往返
    // ------------------------------------------------------------------

    @Test
    @DisplayName("往返：read(write(x)) 与原对象相等（含 page=null）")
    void roundTrip_preservesAllFourFields() {
        ClaimLocator withPage = new ClaimLocator(7, 12, 240, 252);
        assertThat(LocatorJson.read(JSON, LocatorJson.write(withPage))).isEqualTo(withPage);

        ClaimLocator withoutPage = new ClaimLocator(null, 1, 5, 11);
        assertThat(LocatorJson.read(JSON, LocatorJson.write(withoutPage))).isEqualTo(withoutPage);
    }

    @Test
    @DisplayName("往返：paragraph=null 完整往返（编码 → 解码仍是 null，不被补成 0）")
    void roundTrip_nullParagraph_staysNull() {
        ClaimLocator locator = new ClaimLocator(null, null, 3, 9);

        ClaimLocator read = LocatorJson.read(JSON, LocatorJson.write(locator));

        assertThat(read).isEqualTo(locator);
        assertThat(read.paragraph()).isNull();
        assertThat(read.page()).isNull();
    }

    // ------------------------------------------------------------------
    // 缺键：绝不补默认值
    // ------------------------------------------------------------------

    @Test
    @DisplayName("缺 page 键 → 拒绝（不补 null，也不补 0）")
    void read_missingPageKey_isRejected() {
        assertThatThrownBy(() -> LocatorJson.read(JSON,
                "{\"paragraph\":1,\"char_start\":0,\"char_end\":4}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("缺少四要素键");
    }

    @Test
    @DisplayName("缺 paragraph 键 → 拒绝（缺键 ≠ 显式 null）")
    void read_missingParagraphKey_isRejected() {
        assertThatThrownBy(() -> LocatorJson.read(JSON,
                "{\"page\":1,\"char_start\":0,\"char_end\":4}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("缺少四要素键");
    }

    @Test
    @DisplayName("缺 char_start 键 → 拒绝")
    void read_missingCharStartKey_isRejected() {
        assertThatThrownBy(() -> LocatorJson.read(JSON,
                "{\"page\":1,\"paragraph\":1,\"char_end\":4}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("缺少四要素键");
    }

    @Test
    @DisplayName("缺 char_end 键 → 拒绝")
    void read_missingCharEndKey_isRejected() {
        assertThatThrownBy(() -> LocatorJson.read(JSON,
                "{\"page\":1,\"paragraph\":1,\"char_start\":0}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("缺少四要素键");
    }

    // ------------------------------------------------------------------
    // 显式 NULL：page 与 paragraph 允许，char_* 不允许
    // ------------------------------------------------------------------

    @Test
    @DisplayName("显式 page:null 允许（Q-25：不替用户决定页码语义）")
    void read_explicitNullPage_isAllowed() {
        ClaimLocator locator = LocatorJson.read(JSON,
                "{\"page\":null,\"paragraph\":2,\"char_start\":10,\"char_end\":18}");

        assertThat(locator.page()).isNull();
        assertThat(locator.paragraph()).isEqualTo(2);
        assertThat(locator.charStart()).isEqualTo(10);
        assertThat(locator.charEnd()).isEqualTo(18);
    }

    @Test
    @DisplayName("显式 paragraph:null 允许（E.9-R2：= 无法确定段落，保持 null 不折算）")
    void read_explicitNullParagraph_isAllowed() {
        ClaimLocator locator = LocatorJson.read(JSON,
                "{\"page\":3,\"paragraph\":null,\"char_start\":10,\"char_end\":18}");

        assertThat(locator.paragraph()).isNull();
        assertThat(locator.page()).isEqualTo(3);
    }

    @Test
    @DisplayName("page 与 paragraph 独立校验：page=null + paragraph=1 合法")
    void read_nullPage_withParagraph_isAllowed() {
        ClaimLocator locator = LocatorJson.read(JSON,
                "{\"page\":null,\"paragraph\":1,\"char_start\":0,\"char_end\":4}");

        assertThat(locator.page()).isNull();
        assertThat(locator.paragraph()).isEqualTo(1);
    }

    @Test
    @DisplayName("page 与 paragraph 独立校验：page=1 + paragraph=null 合法")
    void read_page_withNullParagraph_isAllowed() {
        ClaimLocator locator = LocatorJson.read(JSON,
                "{\"page\":1,\"paragraph\":null,\"char_start\":0,\"char_end\":4}");

        assertThat(locator.page()).isEqualTo(1);
        assertThat(locator.paragraph()).isNull();
    }

    @Test
    @DisplayName("显式 char_start:null 拒绝（键存在但无值 = 无法定位，不能当 0 用）")
    void read_explicitNullCharStart_isRejected() {
        assertThatThrownBy(() -> LocatorJson.read(JSON,
                "{\"page\":1,\"paragraph\":1,\"char_start\":null,\"char_end\":4}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("char_start");
    }

    // ------------------------------------------------------------------
    // 类型与范围
    // ------------------------------------------------------------------

    @Test
    @DisplayName("类型错误：paragraph 是字符串 → 拒绝（不做隐式转换）")
    void read_nonNumericParagraph_isRejected() {
        assertThatThrownBy(() -> LocatorJson.read(JSON,
                "{\"page\":1,\"paragraph\":\"1\",\"char_start\":0,\"char_end\":4}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("必须是整数");
    }

    @Test
    @DisplayName("1-based：paragraph=0 拒绝（第 0 段不存在）")
    void read_zeroParagraph_isRejected() {
        assertThatThrownBy(() -> LocatorJson.read(JSON,
                "{\"page\":1,\"paragraph\":0,\"char_start\":0,\"char_end\":4}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("paragraph");
    }

    @Test
    @DisplayName("1-based：paragraph=-1 拒绝")
    void read_negativeParagraph_isRejected() {
        assertThatThrownBy(() -> LocatorJson.read(JSON,
                "{\"page\":1,\"paragraph\":-1,\"char_start\":0,\"char_end\":4}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("paragraph");
    }

    @Test
    @DisplayName("paragraph 超出 int 范围 → 拒绝")
    void read_outOfIntRangeParagraph_isRejected() {
        assertThatThrownBy(() -> LocatorJson.read(JSON,
                "{\"page\":1,\"paragraph\":3000000000,\"char_start\":0,\"char_end\":4}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("超出 int 范围");
    }

    @Test
    @DisplayName("超出 int 范围 → 拒绝（CHAR 偏移是 int，超界说明数据本身有问题）")
    void read_outOfIntRange_isRejected() {
        assertThatThrownBy(() -> LocatorJson.read(JSON,
                "{\"page\":1,\"paragraph\":1,\"char_start\":0,\"char_end\":3000000000}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("超出 int 范围");
    }

    @Test
    @DisplayName("空 locator 文本 → 拒绝")
    void read_blank_isRejected() {
        assertThatThrownBy(() -> LocatorJson.read(JSON, "  "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("locator 为空");
    }

    @Test
    @DisplayName("char 区间无效（end <= start）→ 拒绝：空区间不是证据")
    void read_invalidCharRange_isRejected() {
        assertThatThrownBy(() -> LocatorJson.read(JSON,
                "{\"page\":1,\"paragraph\":1,\"char_start\":8,\"char_end\":8}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("charEnd");
    }

    @Test
    @DisplayName("负偏移 → 拒绝")
    void read_negativeOffset_isRejected() {
        assertThatThrownBy(() -> LocatorJson.read(JSON,
                "{\"page\":1,\"paragraph\":1,\"char_start\":-1,\"char_end\":4}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("charStart");
    }
}
