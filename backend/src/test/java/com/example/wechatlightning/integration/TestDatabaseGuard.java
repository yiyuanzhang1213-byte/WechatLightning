package com.example.wechatlightning.integration;

import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * 集成测试会以 {@code ddl-auto=create-drop} 启动完整 Spring 上下文，必须在 Hibernate 初始化之前
 * 确认目标库名符合测试库前缀，避免误把 SPRING_DATASOURCE_URL 指向业务库而删除 article_tasks。
 */
final class TestDatabaseGuard {

    private static final String REQUIRED_PREFIX = "wechat_lightning_test";

    private TestDatabaseGuard() {
    }

    static void register(DynamicPropertyRegistry registry) {
        String url = System.getenv("SPRING_DATASOURCE_URL");
        if (url == null || url.isBlank()) {
            throw new IllegalStateException(
                    "WL_MYSQL_IT=true 时必须设置 SPRING_DATASOURCE_URL，且库名必须以 "
                            + REQUIRED_PREFIX + " 开头（当前为空）。");
        }
        String database = databaseName(url);
        if (database == null || !database.startsWith(REQUIRED_PREFIX)) {
            throw new IllegalStateException(
                    "拒绝在非测试库上运行集成测试（ddl-auto=create-drop 可能删表）。"
                            + "目标库名必须以 " + REQUIRED_PREFIX + " 开头，当前 URL 解析到的库为："
                            + database + "。请创建独立的 wechat_lightning_test 库后再运行。");
        }
        registry.add("spring.datasource.url", () -> url);
    }

    private static String databaseName(String jdbcUrl) {
        int scheme = jdbcUrl.indexOf("//");
        if (scheme < 0) {
            return null;
        }
        int slash = jdbcUrl.indexOf('/', scheme + 2);
        if (slash < 0 || slash == jdbcUrl.length() - 1) {
            return null;
        }
        int query = jdbcUrl.indexOf('?', slash + 1);
        return query < 0 ? jdbcUrl.substring(slash + 1) : jdbcUrl.substring(slash + 1, query);
    }
}
