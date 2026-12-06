package com.jobpilot.common.contract;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 前后端 API 契约静态检查（E.18）：只读源码，验证前端 api 模块中的每个 URL
 * 字面量都能在后端 Controller 找到对应映射。
 *
 * <p><b>测试层级</b>：源码静态检查（不启动服务、不连数据库），因此不能替代
 * HTTP 端点测试或真实数据库验证；只防"前端调用不存在的路径"这类断链。
 *
 * <p><b>已处理的两种合法写法</b>：
 * <ul>
 *   <li>类级 {@code @RequestMapping(ApiConstants.API_V1)}（常量 → {@code /api/v1}）；</li>
 *   <li>方法级 {@code @GetMapping} 无 value（继承类级路径）。</li>
 * </ul>
 */
class FrontendApiContractTest {

    private static final Pattern CLASS_MAPPING = Pattern.compile(
            "@RequestMapping\\(\\s*\"([^\"]+)\"\\s*\\)|@RequestMapping\\(\\s*([A-Za-z0-9_.]+)\\s*\\)");

    private static final Pattern METHOD_MAPPING = Pattern.compile(
            "@(Get|Post|Put|Delete|Patch)Mapping\\((?:(?!\\))[\\s\\S])*?\\)|@(Get|Post|Put|Delete|Patch)Mapping\\b");

    private static final Pattern VALUE_LITERAL = Pattern.compile("\"([^\"]+)\"");

    private static final Pattern FRONTEND_URL = Pattern.compile(
            "url:\\s*'([^']+)'|url:\\s*`([^`]+)`");

    @Test
    @DisplayName("E.18：前端 api/*.ts 的每个 URL 都有后端 Controller 映射（无断链）")
    void frontendUrlsResolveToBackendMappings() throws IOException {
        Path webApi = locate(Paths.get("..", "web", "src", "api"),
                Paths.get("web", "src", "api"));
        Path javaRoot = locate(Paths.get("src", "main", "java"),
                Paths.get("server", "src", "main", "java"));

        Set<String> backendPaths = collectBackendPaths(javaRoot);
        assertFalse(backendPaths.isEmpty(), "未扫描到任何后端映射");

        Set<String> frontendUrls = new HashSet<>();
        try (Stream<Path> files = Files.list(webApi)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".ts")).toList()) {
                String source = Files.readString(file);
                Matcher matcher = FRONTEND_URL.matcher(source);
                while (matcher.find()) {
                    String url = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
                    frontendUrls.add(normalize(url.split("\\?")[0]));
                }
            }
        }
        assertFalse(frontendUrls.isEmpty(), "未扫描到任何前端 URL");

        for (String url : frontendUrls) {
            String full = url.startsWith("/api/v1") ? url : "/api/v1" + (url.startsWith("/") ? url : "/" + url);
            assertTrue(backendPaths.contains(normalize(full)),
                    "前端调用路径在后端无对应映射：" + full);
        }
    }

    /** 从 Controller 源码收集类级 + 方法级映射的完整路径（归一化路径变量）。 */
    private Set<String> collectBackendPaths(Path javaRoot) throws IOException {
        Set<String> result = new HashSet<>();
        List<Path> controllers;
        try (Stream<Path> files = Files.walk(javaRoot)) {
            controllers = files.filter(p -> p.getFileName().toString().endsWith("Controller.java"))
                    .toList();
        }
        for (Path controller : controllers) {
            String source = Files.readString(controller);
            String base = "";
            Matcher classMatch = CLASS_MAPPING.matcher(source);
            if (classMatch.find()) {
                String value = classMatch.group(1);
                base = value != null ? value
                        : (classMatch.group(2).endsWith("API_V1") ? "/api/v1" : "");
            }
            Matcher methodMatch = METHOD_MAPPING.matcher(source);
            while (methodMatch.find()) {
                String call = methodMatch.group();
                Matcher literal = VALUE_LITERAL.matcher(call);
                if (literal.find()) {
                    result.add(normalize(base + literal.group(1)));
                } else {
                    result.add(normalize(base.isEmpty() ? "/" : base));
                }
            }
        }
        return result;
    }

    private static Path locate(Path first, Path second) {
        if (Files.isDirectory(first)) {
            return first;
        }
        if (Files.isDirectory(second)) {
            return second;
        }
        throw new IllegalStateException(
                "无法定位前端/后端源码目录（请从 server/ 或仓库根目录运行测试）");
    }

    /** 归一化路径变量：${id} / {id} → {}，压缩重复斜杠。 */
    private static String normalize(String path) {
        String value = path.replaceAll("\\$\\{[^}]+\\}", "{}")
                .replaceAll("\\{[^}]+\\}", "{}")
                .replaceAll("/+", "/");
        return value.endsWith("/") && value.length() > 1
                ? value.substring(0, value.length() - 1) : value;
    }
}
