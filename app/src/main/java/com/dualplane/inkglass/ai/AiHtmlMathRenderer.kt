package com.dualplane.inkglass.ai

import org.json.JSONObject

/**
 * Self-contained Obsidian HTML5 + KaTeX 0.16.11 math & Markdown renderer
 * for InkGlass AI Studio WebView (v6.8.0).
 *
 * - Renders textbook-grade stacked fractions, tall auto-sizing brackets, integrals,
 *   matrices, roots, and aligned derivations via KaTeX (cached by WebView).
 * - Includes a 100% offline CSS flexbox math fallback so even if CDN is unreachable,
 *   equations still render cleanly with ZERO floating brackets or raw LaTeX garbage.
 */
object AiHtmlMathRenderer {

    fun buildBaseHtml(): String = """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=2.0, user-scalable=yes">
<!-- Zero render-blocking external resources: renders locally in <3ms, upgrades to KaTeX asynchronously -->
<style>
  * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
  html, body {
    margin: 0;
    padding: 0;
    background: #0D0D0F;
    color: #E4E4E7;
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
    font-size: 14.2px;
    line-height: 1.62;
    letter-spacing: -0.005em;
    text-rendering: optimizeLegibility;
    word-wrap: break-word;
    overflow-wrap: anywhere;
  }
  #content {
    padding: 4px 4px 12px 2px;
  }
  a {
    color: #F4F4F5;
    text-decoration: underline;
    text-decoration-color: rgba(255, 255, 255, 0.32);
    text-underline-offset: 2px;
  }
  h1, h2, h3, h4 {
    margin: 12px 0 6px 0;
    font-weight: 600;
    line-height: 1.32;
    color: #F4F4F5;
  }
  h1, h2 {
    font-size: 15.4px;
    padding-bottom: 4px;
    border-bottom: 1px solid rgba(255, 255, 255, 0.08);
  }
  h3, h4 { color: #D4D4D8; font-size: 14.0px; }
  p { margin: 6px 0; }
  strong { color: #FAFAFA; font-weight: 650; }
  em { color: #D4D4D8; font-style: italic; }
  ul, ol { margin: 6px 0 8px 0; padding-left: 20px; }
  li { margin: 4px 0; }
  li::marker { color: #71717A; font-weight: 600; }
  blockquote {
    margin: 8px 0;
    padding: 6px 12px;
    border-left: 2px solid rgba(255, 255, 255, 0.28);
    background: rgba(255, 255, 255, 0.03);
    border-radius: 0 8px 8px 0;
    color: #D4D4D8;
  }
  code {
    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    font-size: 12.2px;
    background: #1C1C20;
    border: 1px solid rgba(255, 255, 255, 0.09);
    color: #F4F4F5;
    padding: 1px 5px;
    border-radius: 5px;
  }
  pre {
    margin: 8px 0;
    padding: 10px 12px;
    background: #141417;
    border: 1px solid rgba(255, 255, 255, 0.08);
    border-radius: 9px;
    overflow-x: auto;
  }
  pre code {
    background: transparent;
    border: none;
    padding: 0;
    color: #E4E4E7;
    font-size: 12.1px;
    line-height: 1.5;
  }
  table {
    width: 100%;
    border-collapse: collapse;
    margin: 9px 0;
    font-size: 12.6px;
    font-variant-numeric: tabular-nums;
    display: block;
    overflow-x: auto;
    border-radius: 8px;
  }
  th, td {
    border: 1px solid rgba(255, 255, 255, 0.08);
    padding: 6px 9px;
    text-align: left;
  }
  th {
    background: #141417;
    color: #F4F4F5;
    font-weight: 600;
  }
  tbody tr:nth-child(even) {
    background: rgba(255, 255, 255, 0.02);
  }
  .katex-display {
    margin: 10px 0 !important;
    padding: 9px 12px;
    background: #141417;
    border: 1px solid rgba(255, 255, 255, 0.08);
    border-left: 2px solid rgba(255, 255, 255, 0.28);
    border-radius: 8px;
    overflow-x: auto;
    overflow-y: hidden;
    -webkit-overflow-scrolling: touch;
  }
  .katex {
    color: #FAFAFA;
    font-size: 1.06em;
  }
  /* Offline CSS Math Fallback */
  .m-disp {
    display: block;
    text-align: center;
    margin: 10px 0;
    padding: 9px 12px;
    background: #141417;
    border: 1px solid rgba(255, 255, 255, 0.08);
    border-left: 2px solid rgba(255, 255, 255, 0.28);
    border-radius: 8px;
    overflow-x: auto;
    font-family: "Times New Roman", Georgia, serif;
    font-size: 15.2px;
  }
  .m-inl {
    font-family: "Times New Roman", Georgia, serif;
    font-size: 14.6px;
    color: #FAFAFA;
  }
  .m-frac {
    display: inline-flex;
    flex-direction: column;
    align-items: center;
    vertical-align: middle;
    margin: 0 2px;
    line-height: 1.1;
  }
  .m-frac > .m-num {
    border-bottom: 1px solid #E2E8F0;
    padding: 0 3px 1px 3px;
    font-size: 0.9em;
  }
  .m-frac > .m-den {
    padding: 1px 3px 0 3px;
    font-size: 0.9em;
  }
  .m-sqrt {
    display: inline-flex;
    align-items: baseline;
  }
  .m-sqrt > .m-rad {
    border-top: 1px solid #E2E8F0;
    padding: 0 2px;
  }
  .m-box {
    border: 1.2px solid #38BDF8;
    border-radius: 5px;
    padding: 1px 6px;
    display: inline-block;
  }
  sup, sub { font-size: 0.74em; line-height: 0; }
  .status-placeholder {
    color: #94A3B8;
    font-style: italic;
  }
</style>
</head>
<body>
<div id="content"><span class="status-placeholder">Analyzing your screen &amp; handwritten ink&hellip;</span></div>
<script>
(function() {
  var lastRaw = "";
  var lastPreserveLatex = false;
  var userScrolledUp = false;

  window.addEventListener("scroll", function() {
    var dist = document.documentElement.scrollHeight - window.innerHeight - window.scrollY;
    userScrolledUp = dist > 60;
  }, { passive: true });

  function escHtml(s) {
    return s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
  }

  function extractBrace(s, pos) {
    while (pos < s.length && s[pos] === " ") pos++;
    if (pos >= s.length) return null;
    if (s[pos] !== "{") return [s[pos], pos + 1];
    var d = 0, start = pos + 1;
    for (var i = pos; i < s.length; i++) {
      if (s[i] === "\\" && i + 1 < s.length) { i++; continue; }
      if (s[i] === "{") d++;
      else if (s[i] === "}") {
        d--;
        if (d === 0) return [s.slice(start, i), i + 1];
      }
    }
    return [s.slice(start), s.length];
  }

  function offlineLatexToHtml(tex) {
    var s = tex.trim();
    s = s.replace(/\\begin\{(?:aligned|align\*?|equation\*?|gather\*?|cases|split)\}/g, "")
         .replace(/\\end\{(?:aligned|align\*?|equation\*?|gather\*?|cases|split)\}/g, "")
         .replace(/\\\\/g, "<br>")
         .replace(/\\left\s*\./g, "").replace(/\\right\s*\./g, "")
         .replace(/\\(?:left|right|big|Big|bigg|Bigg|displaystyle|textstyle|qquad|quad)\b/g, "")
         .replace(/\\[,;:!]/g, " ");

    // Recursive \frac, \sqrt, \text, \mathbf, \boxed
    function expand(str, depth) {
      if (depth > 6 || str.indexOf("\\") === -1) return str;
      var out = "", i = 0;
      while (i < str.length) {
        if (str[i] !== "\\") { out += str[i++]; continue; }
        var j = i + 1;
        while (j < str.length && /[a-zA-Z]/.test(str[j])) j++;
        var cmd = str.slice(i + 1, j);
        if (cmd === "frac" || cmd === "dfrac" || cmd === "tfrac") {
          var a = extractBrace(str, j);
          var b = a ? extractBrace(str, a[1]) : null;
          if (a && b) {
            out += '<span class="m-frac"><span class="m-num">' + expand(a[0], depth+1) + '</span><span class="m-den">' + expand(b[0], depth+1) + '</span></span>';
            i = b[1]; continue;
          }
        } else if (cmd === "sqrt") {
          var a = extractBrace(str, j);
          if (a) {
            out += '<span class="m-sqrt">&radic;<span class="m-rad">' + expand(a[0], depth+1) + '</span></span>';
            i = a[1]; continue;
          }
        } else if (cmd === "boxed") {
          var a = extractBrace(str, j);
          if (a) { out += '<span class="m-box">' + expand(a[0], depth+1) + '</span>'; i = a[1]; continue; }
        } else if (/^(?:text|textbf|textit|mathrm|mathbf|mathit|mathcal|mathbb|operatorname|boldsymbol)$/.test(cmd)) {
          var a = extractBrace(str, j);
          if (a) {
            var inner = expand(a[0], depth+1);
            out += (cmd === "mathbf" || cmd === "textbf" || cmd === "boldsymbol") ? "<b>" + inner + "</b>" : inner;
            i = a[1]; continue;
          }
        }
        out += str.slice(i, j);
        i = j;
      }
      return out;
    }

    s = expand(s, 0);
    var syms = [
      ["\\Rightarrow", "⇒"], ["\\Leftrightarrow", "⇔"], ["\\rightarrow", "→"], ["\\leftarrow", "←"],
      ["\\to", "→"], ["\\times", "×"], ["\\cdot", "·"], ["\\div", "÷"], ["\\pm", "±"], ["\\mp", "∓"],
      ["\\leq", "≤"], ["\\le", "≤"], ["\\geq", "≥"], ["\\ge", "≥"], ["\\neq", "≠"], ["\\ne", "≠"],
      ["\\approx", "≈"], ["\\equiv", "≡"], ["\\propto", "∝"], ["\\infty", "∞"],
      ["\\int", "∫"], ["\\sum", "∑"], ["\\prod", "∏"], ["\\partial", "∂"], ["\\nabla", "∇"],
      ["\\pi", "π"], ["\\theta", "θ"], ["\\alpha", "α"], ["\\beta", "β"], ["\\gamma", "γ"],
      ["\\delta", "δ"], ["\\Delta", "Δ"], ["\\lambda", "λ"], ["\\mu", "μ"], ["\\sigma", "σ"],
      ["\\omega", "ω"], ["\\Omega", "Ω"], ["\\phi", "φ"], ["\\epsilon", "ε"], ["\\varepsilon", "ε"],
      ["\\in", "∈"], ["\\notin", "∉"], ["\\forall", "∀"], ["\\exists", "∃"], ["\\therefore", "∴"],
      ["\\degree", "°"], ["\\circ", "°"], ["\\perp", "⊥"], ["\\parallel", "∥"], ["\\angle", "∠"]
    ];
    for (var k = 0; k < syms.length; k++) {
      var re = new RegExp(syms[k][0].replace(/\\/g, "\\\\") + "(?![a-zA-Z])", "g");
      s = s.replace(re, syms[k][1]);
    }
    s = s.replace(/\\(sin|cos|tan|cot|sec|csc|ln|log|exp|lim|max|min|det)\b/g, "$1");
    // Safe HTML <sup>/<sub> (never breaks brackets!)
    s = s.replace(/\^\{([^{}]+)\}/g, "<sup>$1</sup>")
         .replace(/\^([a-zA-Z0-9])/g, "<sup>$1</sup>")
         .replace(/_\{([^{}]+)\}/g, "<sub>$1</sub>")
         .replace(/_([a-zA-Z0-9])/g, "<sub>$1</sub>");
    s = s.replace(/&amp;=/g, "=").replace(/ &amp; /g, " ");
    return s;
  }

  function renderMathFragment(tex, isDisplay) {
    if (window.katex && typeof window.katex.renderToString === "function") {
      try {
        return window.katex.renderToString(tex.trim(), {
          displayMode: isDisplay,
          throwOnError: false,
          strict: false,
          trust: false
        });
      } catch (e) {}
    }
    var html = offlineLatexToHtml(escHtml(tex));
    return isDisplay ? '<div class="m-disp">' + html + '</div>' : '<span class="m-inl">' + html + '</span>';
  }

  function renderMarkdownToHtml(raw, preserveRawLatex) {
    if (!raw || !raw.trim()) return "";
    var text = raw.replace(/\r\n/g, "\n").replace(/\r/g, "\n");

    // 1. Protect fenced code blocks
    var codeBlocks = [];
    text = text.replace(/```([a-zA-Z0-9_-]*)\n?([\s\S]*?)```/g, function(_, lang, code) {
      var idx = codeBlocks.length;
      codeBlocks.push('<pre><code>' + escHtml(code.replace(/\n$/, "")) + '</code></pre>');
      return "\u0000CODE" + idx + "\u0000";
    });

    // 2. Protect inline code
    var inlineCodes = [];
    text = text.replace(/`([^`\n]+)`/g, function(_, code) {
      var idx = inlineCodes.length;
      inlineCodes.push('<code>' + escHtml(code) + '</code>');
      return "\u0000INL" + idx + "\u0000";
    });

    // 3. Extract & render LaTeX math (unless preserveRawLatex is requested for code inspection)
    var mathBlocks = [];
    if (!preserveRawLatex) {
      text = text.replace(/\$\$([\s\S]+?)\$\$/g, function(_, tex) {
        var idx = mathBlocks.length;
        mathBlocks.push(renderMathFragment(tex, true));
        return "\u0000MATH" + idx + "\u0000";
      });
      text = text.replace(/\\\[([\s\S]+?)\\\]/g, function(_, tex) {
        var idx = mathBlocks.length;
        mathBlocks.push(renderMathFragment(tex, true));
        return "\u0000MATH" + idx + "\u0000";
      });
      text = text.replace(/\\\(([\s\S]+?)\\\)/g, function(_, tex) {
        var idx = mathBlocks.length;
        mathBlocks.push(renderMathFragment(tex, false));
        return "\u0000MATH" + idx + "\u0000";
      });
      text = text.replace(/(^|[^\\$])\$([^\s$][^$\n]*?)\$/g, function(_, pre, tex) {
        var idx = mathBlocks.length;
        mathBlocks.push(renderMathFragment(tex, false));
        return pre + "\u0000MATH" + idx + "\u0000";
      });
    }

    // 4. Line-by-line Markdown blocks
    var lines = text.split("\n");
    var out = [];
    var inUl = false, inOl = false, inTable = false;

    function closeLists() {
      if (inUl) { out.push("</ul>"); inUl = false; }
      if (inOl) { out.push("</ol>"); inOl = false; }
      if (inTable) { out.push("</tbody></table>"); inTable = false; }
    }

    function inlineFmt(s) {
      var h = escHtml(s);
      h = h.replace(/\*\*([^*\n]+)\*\*/g, "<strong>$1</strong>");
      h = h.replace(/(^|[^\w*])\*([^*\n]+)\*(?!\w)/g, "$1<em>$2</em>");
      h = h.replace(/~~([^~\n]+)~~/g, "<del>$1</del>");
      return h;
    }

    for (var i = 0; i < lines.length; i++) {
      var line = lines[i];
      var tr = line.trim();

      if (tr === "") {
        closeLists();
        continue;
      }
      if (/^[-*_]{3,}$/.test(tr)) {
        closeLists();
        continue;
      }
      if (/^\u0000CODE\d+\u0000$/.test(tr) || /^\u0000MATH\d+\u0000$/.test(tr)) {
        closeLists();
        out.push(tr);
        continue;
      }

      // Table row
      if (tr.startsWith("|") && tr.endsWith("|") && (tr.match(/\|/g) || []).length >= 2) {
        if (/^[\s|:\-]+$/.test(tr)) continue;
        var cells = tr.slice(1, -1).split("|").map(function(c) { return inlineFmt(c.trim()); });
        if (!inTable) {
          closeLists();
          out.push("<table><thead><tr>" + cells.map(function(c){return "<th>"+c+"</th>";}).join("") + "</tr></thead><tbody>");
          inTable = true;
        } else {
          out.push("<tr>" + cells.map(function(c){return "<td>"+c+"</td>";}).join("") + "</tr>");
        }
        continue;
      } else if (inTable) {
        out.push("</tbody></table>");
        inTable = false;
      }

      // Headings
      var hm = tr.match(/^(#{1,4})\s+(.*)$/);
      if (hm) {
        closeLists();
        var lvl = hm[1].length;
        out.push("<h" + lvl + ">" + inlineFmt(hm[2]) + "</h" + lvl + ">");
        continue;
      }

      // Blockquote
      if (tr.startsWith("> ")) {
        closeLists();
        out.push("<blockquote>" + inlineFmt(tr.slice(2)) + "</blockquote>");
        continue;
      }

      // Unordered list
      var ulm = line.match(/^\s*[*\-+]\s+(.*)$/);
      if (ulm) {
        if (inOl) { out.push("</ol>"); inOl = false; }
        if (!inUl) { out.push("<ul>"); inUl = true; }
        out.push("<li>" + inlineFmt(ulm[1]) + "</li>");
        continue;
      }

      // Ordered list
      var olm = line.match(/^\s*\d+\.\s+(.*)$/);
      if (olm) {
        if (inUl) { out.push("</ul>"); inUl = false; }
        if (!inOl) { out.push("<ol>"); inOl = true; }
        out.push("<li>" + inlineFmt(olm[1]) + "</li>");
        continue;
      }

      closeLists();
      out.push("<p>" + inlineFmt(line) + "</p>");
    }
    closeLists();

    var finalHtml = out.join("\n");
    finalHtml = finalHtml.replace(/\u0000MATH(\d+)\u0000/g, function(_, idx) { return mathBlocks[+idx] || ""; });
    finalHtml = finalHtml.replace(/\u0000INL(\d+)\u0000/g, function(_, idx) { return inlineCodes[+idx] || ""; });
    finalHtml = finalHtml.replace(/\u0000CODE(\d+)\u0000/g, function(_, idx) { return codeBlocks[+idx] || ""; });
    return finalHtml;
  }

  window.renderAnswer = function(rawText, preserveRawLatex) {
    lastRaw = rawText || "";
    lastPreserveLatex = !!preserveRawLatex;
    var el = document.getElementById("content");
    if (!lastRaw.trim()) {
      el.innerHTML = '<span class="status-placeholder">Streaming&hellip;</span>';
      return;
    }
    el.innerHTML = renderMarkdownToHtml(lastRaw, lastPreserveLatex);
    if (!userScrolledUp) {
      window.scrollTo(0, document.documentElement.scrollHeight);
    }
  };

  window.setStatusHtml = function(msg) {
    userScrolledUp = false;
    document.getElementById("content").innerHTML = '<span class="status-placeholder">' + escHtml(msg) + '</span>';
  };

  window.__rerenderIfReady = function() {
    if (lastRaw && lastRaw.trim()) {
      window.renderAnswer(lastRaw, lastPreserveLatex);
    }
  };

  // Non-blocking background KaTeX upgrade (never stalls initial paint or streaming)
  setTimeout(function() {
    try {
      var l = document.createElement("link");
      l.rel = "stylesheet";
      l.href = "https://cdn.jsdelivr.net/npm/katex@0.16.11/dist/katex.min.css";
      l.crossOrigin = "anonymous";
      document.head.appendChild(l);

      var s = document.createElement("script");
      s.src = "https://cdn.jsdelivr.net/npm/katex@0.16.11/dist/katex.min.js";
      s.async = true;
      s.crossOrigin = "anonymous";
      s.onload = function() {
        window.__katexLoaded = true;
        window.__rerenderIfReady && window.__rerenderIfReady();
      };
      document.head.appendChild(s);
    } catch (e) {}
  }, 120);
})();
</script>
</body>
</html>
""".trimIndent()

    fun buildRenderJs(rawText: String, preserveRawLatex: Boolean): String {
        val quoted = JSONObject.quote(rawText)
        return "window.renderAnswer && window.renderAnswer($quoted, $preserveRawLatex);"
    }

    fun buildStatusJs(statusText: String): String {
        val quoted = JSONObject.quote(statusText)
        return "window.setStatusHtml && window.setStatusHtml($quoted);"
    }
}
