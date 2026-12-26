package org.wwz.ai.hotspot;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.application.hotspot.publication.HotspotMarkdown;

public class HotspotMarkdownTest {

    @Test
    public void convertsCommonBlocksAndResolvesLinks() {
        String markdown = HotspotMarkdown.bodyToMarkdown("""
                <h2>标题</h2>
                <p>Hello <strong>world</strong> and <a href="/docs">docs</a>.</p>
                <p>line<br>next</p>
                <ul><li>one</li><li>two</li></ul>
                <blockquote><p>quote</p></blockquote>
                <pre><code class="language-java">int x = 1;</code></pre>
                """, "https://example.com/article");

        Assert.assertEquals("""
                ## 标题

                Hello **world** and [docs](https://example.com/docs).

                line \s
                next

                - one
                - two

                > quote

                ```java
                int x = 1;
                ```""", markdown);
    }

    @Test
    public void rendersImagesTablesAndKeptVideoHtml() {
        String markdown = HotspotMarkdown.bodyToMarkdown("""
                <p><img src="/a.png" alt="A"></p>
                <table><thead><tr><th align="right">A</th><th>B</th></tr></thead>
                <tbody><tr><td>1</td><td>x|y</td></tr></tbody></table>
                <video src="https://v.test/a.mp4" poster="/p.png"></video>
                """, "https://example.com/article");

        Assert.assertEquals("""
                ![A](https://example.com/a.png)

                | A | B |
                | ---: | --- |
                | 1 | x\\|y |

                <video src="https://v.test/a.mp4" poster="https://example.com/p.png"></video>""",
                markdown);
    }

    @Test
    public void dropsScriptsAttributesAndEmptyLinks() {
        String markdown = HotspotMarkdown.bodyToMarkdown(
                "<script>bad()</script><p onclick=\"x\">ok <a href=\"\"> </a></p>");

        Assert.assertEquals("ok", markdown);
    }

    @Test
    public void complexTableFallsBackToHtml() {
        String markdown = HotspotMarkdown.bodyToMarkdown(
                "<table><tr><th colspan=\"2\">A</th></tr><tr><td>1</td><td>2</td></tr></table>");

        Assert.assertTrue(markdown.startsWith("<table>"));
        Assert.assertTrue(markdown.contains("colspan=\"2\""));
    }
}
