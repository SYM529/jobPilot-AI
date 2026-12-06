package com.jobpilot.user.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.exc.UnrecognizedPropertyException;
import tools.jackson.databind.json.JsonMapper;
import com.jobpilot.user.domain.UserProfile;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;

/**
 * DTO 映射与校验测试（E.2-B3 / E.2-B7）。
 *
 * <p>覆盖：领域→响应映射、请求体反序列化、未知字段策略、Bean Validation 规则。
 */
class UserProfileDtoTest {

    private static final Instant NOW = Instant.parse("2026-11-26T14:00:00Z");

    /** 与生产配置一致：开启"未知字段即失败"。 */
    private static final JsonMapper STRICT_MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private static final Validator VALIDATOR =
            Validation.buildDefaultValidatorFactory().getValidator();

    // ------------------------------------------------------------------
    // 响应映射
    // ------------------------------------------------------------------

    @Test
    @DisplayName("响应：null 列表呈现为 null（E.2-D1 U-7 正式裁决，不再转空数组）")
    void response_nullListsStayNull() {
        UserProfile profile =
                new UserProfile(1L, 7L, "标题", null, null, null, null, NOW);

        UserProfileResponse response = UserProfileResponse.from(profile);

        assertThat(response.targetRoles()).isNull();
        assertThat(response.workplacePrefs()).isNull();
    }

    @Test
    @DisplayName("响应：不暴露 id / userId（避免内部标识外泄）")
    void response_doesNotExposeInternalIds() {
        List<String> componentNames = java.util.Arrays
                .stream(UserProfileResponse.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName)
                .toList();

        assertThat(componentNames).doesNotContain("id", "userId", "createdAt");
    }

    // ------------------------------------------------------------------
    // 请求反序列化
    // ------------------------------------------------------------------

    @Test
    @DisplayName("请求：合法 JSON 正常解析")
    void request_validJsonIsParsed() throws Exception {
        String json = """
                {"headline":"架构师","summary":"十年","location":"重庆",
                 "targetRoles":["Backend"],"workplacePrefs":["remote"]}
                """;

        UserProfileUpdateRequest request =
                STRICT_MAPPER.readValue(json, UserProfileUpdateRequest.class);

        assertThat(request.headline()).isEqualTo("架构师");
        assertThat(request.targetRoles()).containsExactly("Backend");
    }

    @Test
    @DisplayName("请求：未知字段被拒绝（防止前端字段名拼错却静默成功）")
    void request_unknownField_isRejected() {
        String json = "{\"headline\":\"x\",\"userId\":999}";

        assertThatThrownBy(() -> STRICT_MAPPER.readValue(json, UserProfileUpdateRequest.class))
                .isInstanceOf(UnrecognizedPropertyException.class);
    }

    @Test
    @DisplayName("请求：空对象解析为全 null（PUT 语义下表示清空全部字段）")
    void request_emptyObject_parsesAsAllNull() throws Exception {
        UserProfileUpdateRequest request =
                STRICT_MAPPER.readValue("{}", UserProfileUpdateRequest.class);

        assertThat(request.headline()).isNull();
        assertThat(request.summary()).isNull();
        assertThat(request.location()).isNull();
        assertThat(request.targetRoles()).isNull();
        assertThat(request.workplacePrefs()).isNull();
    }

    @Test
    @DisplayName("请求：字段缺省 → 整体替换后该字段被清空（\"没写\" 不等于 \"不改\"）")
    void request_absentFields_clearProfile() throws Exception {
        // 只提交 headline，其余四个字段在 JSON 中完全不出现。
        // PUT 语义下它们应被清空——若某天有人改回"缺省即不改"，本测试会立刻失败。
        UserProfileUpdateRequest request = STRICT_MAPPER.readValue(
                "{\"headline\":\"架构师\"}", UserProfileUpdateRequest.class);

        UserProfile stored = new UserProfile(
                1L, 7L, "旧标题", "旧描述", "重庆",
                List.of("Backend"), List.of("remote"), NOW);

        UserProfile replaced = stored.replace(
                request.headline(),
                request.summary(),
                request.location(),
                request.targetRoles(),
                request.workplacePrefs());

        assertThat(replaced.headline()).isEqualTo("架构师");
        assertThat(replaced.summary()).isNull();
        assertThat(replaced.location()).isNull();
        assertThat(replaced.targetRoles()).isNull();
        assertThat(replaced.workplacePrefs()).isNull();
    }

    // ------------------------------------------------------------------
    // Bean Validation
    // ------------------------------------------------------------------

    @Test
    @DisplayName("校验：headline 超 200 被拒绝")
    void validation_headlineTooLong() {
        UserProfileUpdateRequest request =
                new UserProfileUpdateRequest("h".repeat(201), null, null, null, null);

        Set<ConstraintViolation<UserProfileUpdateRequest>> violations =
                VALIDATOR.validate(request);

        assertThat(violations).hasSize(1);
        assertThat(violations.iterator().next().getMessage()).contains("headline");
    }

    @Test
    @DisplayName("校验：location 超 128 被拒绝")
    void validation_locationTooLong() {
        UserProfileUpdateRequest request =
                new UserProfileUpdateRequest(null, null, "l".repeat(129), null, null);

        assertThat(VALIDATOR.validate(request)).hasSize(1);
    }

    @Test
    @DisplayName("校验：列表含空白元素被拒绝")
    void validation_blankListElement() {
        UserProfileUpdateRequest request =
                new UserProfileUpdateRequest(null, null, null, List.of("ok", "  "), null);

        assertThat(VALIDATOR.validate(request)).hasSize(1);
    }

    @Test
    @DisplayName("校验：全部合法时无违规")
    void validation_validRequestHasNoViolation() {
        UserProfileUpdateRequest request = new UserProfileUpdateRequest(
                "架构师", "十年经验", "重庆", List.of("Backend"), List.of("remote"));

        assertThat(VALIDATOR.validate(request)).isEmpty();
    }

    @Test
    @DisplayName("校验：空白 headline 允许（长度约束不拦截空串，由领域层归一为 null）")
    void validation_blankHeadlinePassesLengthCheck() {
        UserProfileUpdateRequest request =
                new UserProfileUpdateRequest("   ", null, null, null, null);

        assertThat(VALIDATOR.validate(request)).isEmpty();
    }

    // ------------------------------------------------------------------
    // E.2-D1 裁决上限（U-3/U-4）：校验在数据库写入之前完成，40001 + data.errors[]
    // ------------------------------------------------------------------

    @Test
    @DisplayName("校验（U-3）：summary 超 2000 字符被拒绝（含 2001 个中文字符）")
    void validation_summaryOver2000() {
        UserProfileUpdateRequest request =
                new UserProfileUpdateRequest(null, "中".repeat(2001), null, null, null);

        Set<ConstraintViolation<UserProfileUpdateRequest>> violations =
                VALIDATOR.validate(request);

        assertThat(violations).hasSize(1);
        assertThat(violations.iterator().next().getMessage()).contains("summary");
    }

    @Test
    @DisplayName("校验（U-3）：summary 恰好 2000 字符通过；2000 个 emoji（4000 码元）拒绝")
    void validation_summaryBoundary() {
        assertThat(VALIDATOR.validate(
                new UserProfileUpdateRequest(null, "中".repeat(2000), null, null, null))).isEmpty();
        // emoji 是增补字符（UTF-16 计 2）：1001 个 = 2002 码元 > 2000 → 拒绝
        String emoji = "\uD83D\uDE00".repeat(1001);
        assertThat(VALIDATOR.validate(
                new UserProfileUpdateRequest(null, emoji, null, null, null))).hasSize(1);
    }

    @Test
    @DisplayName("校验（U-4）：数组超 20 项被拒绝")
    void validation_listOver20Items() {
        List<String> items = java.util.stream.IntStream.rangeClosed(1, 21)
                .mapToObj(i -> "r" + i).toList();

        Set<ConstraintViolation<UserProfileUpdateRequest>> violations =
                VALIDATOR.validate(new UserProfileUpdateRequest(null, null, null, items, null));

        assertThat(violations).hasSize(1);
        assertThat(violations.iterator().next().getMessage()).contains("targetRoles");
    }

    @Test
    @DisplayName("校验（U-4）：元素超 100 字符被拒绝")
    void validation_listElementOver100() {
        UserProfileUpdateRequest request =
                new UserProfileUpdateRequest(null, null, null, List.of("长".repeat(101)), null);

        Set<ConstraintViolation<UserProfileUpdateRequest>> violations =
                VALIDATOR.validate(request);

        assertThat(violations).hasSize(1);
        assertThat(violations.iterator().next().getMessage()).contains("targetRoles");
    }

    @Test
    @DisplayName("校验（U-4）：恰 20 项 × 100 字符无违规")
    void validation_listBoundaryPasses() {
        List<String> items = java.util.stream.IntStream.rangeClosed(1, 20)
                .mapToObj(i -> "长".repeat(100)).toList();

        assertThat(VALIDATOR.validate(
                new UserProfileUpdateRequest(null, null, null, items, null))).isEmpty();
    }
}
