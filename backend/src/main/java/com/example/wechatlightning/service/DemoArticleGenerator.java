package com.example.wechatlightning.service;

import java.nio.charset.StandardCharsets;

import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

/**
 * 离线演示模式的本地文章生成器：不访问任何外部网络，只用本地模板与 /demo/*.svg 图片。
 * 输出会与 live 模式一样再经过 HTML 清洗与长度校验，然后写入真实 MySQL 任务表。
 */
@Service
public class DemoArticleGenerator {

    public String buildArticleHtml(String title, String topic, String digest) {
        String safeTitle = escape(title);
        String safeTopic = escape(topic);
        String safeDigest = escape(digest == null || digest.isBlank() ? "本地模板生成的演示摘要" : digest);
        return """
                <h1>%s</h1>
                <p style="text-indent:2em;">围绕“<strong>%s</strong>”，我们整理了一份结构化的观察笔记。本文由本地模板生成，用于演示 Wechat Lightning 从任务受理、内容生成、状态推进到草稿预览的完整工作流，不调用通义千问，也不会上传到微信公众号。</p>
                <img src="/demo/cover.svg" alt="%s 主题封面（离线演示）" style="max-width:100%%;height:auto;" />
                <h2>一、为什么现在值得关注</h2>
                <p style="text-indent:2em;">当讨论“%s”时，真正重要的问题往往不是概念本身，而是它能否被拆解成可执行、可验证的步骤。把复杂话题讲清楚，需要先界定边界，再找到可以观察的信号。</p>
                <blockquote><p>好的内容不是信息的堆叠，而是帮助读者建立一条从理解到行动的路径。</p></blockquote>
                <p style="text-indent:2em;">本演示以“%s”为例，模拟一篇公众号文章的典型结构：开篇给出背景，中段用小标题展开关键变化，结尾回到可落地的行动建议。页面底部的摘要来自本次提交：%s。</p>
                <h2>二、三个正在发生的变化</h2>
                <ul>
                  <li><strong>表达更结构化：</strong>从零散观点走向“背景—变化—行动”的清晰叙事，读者更容易跟上逻辑。</li>
                  <li><strong>工具更流程化：</strong>生成、校验、上传与保存被串成可追踪的阶段，每一步都有明确状态。</li>
                  <li><strong>质量更可度量：</strong>标题长度、正文体积、HTML 安全与图片来源都可以被自动检查。</li>
                </ul>
                <img src="/demo/insight.svg" alt="从信息到洞察的示意图（离线演示）" style="max-width:100%%;height:auto;" />
                <h2>三、把趋势变成行动</h2>
                <ol>
                  <li><strong>先定义问题：</strong>明确读者是谁、希望读完获得什么，再决定内容结构。</li>
                  <li><strong>再构建流程：</strong>把重复步骤交给工具，把判断与取舍留给自己。</li>
                  <li><strong>最后做校验：</strong>用可复核的规则检查输出，而不是只凭直觉判断“看起来不错”。</li>
                </ol>
                <p style="text-indent:2em;">回到“%s”这个主题，最有价值的行动或许不是追逐每一个新概念，而是选择一个小场景，完成一次从输入到输出的闭环，并记录下可以改进的地方。</p>
                <img src="/demo/action.svg" alt="三步行动清单（离线演示）" style="max-width:100%%;height:auto;" />
                <hr />
                <p style="text-indent:2em;"><em>离线演示内容：本文由本地模板生成，仅用于展示界面、异步状态与排版预览，不代表真实 AI 生成结果，也未上传到微信草稿箱。</em></p>
                """.formatted(safeTitle, safeTopic, safeTopic, safeTopic, safeTopic, safeDigest, safeTopic);
    }

    private String escape(String value) {
        return HtmlUtils.htmlEscape(value == null ? "" : value, StandardCharsets.UTF_8.name());
    }
}
