// 简单的 Markdown 渲染：先整体转义再套标签，所以不会执行消息里的任何 HTML。
// 支持：代码块、行内代码、标题、粗体、斜体、链接（只放行 http/https）、列表、引用、分隔线。
(function () {
  var ESC = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };

  function esc(s) {
    return String(s).replace(/[&<>"']/g, function (c) { return ESC[c]; });
  }

  function inline(raw) {
    var codes = [];
    var s = esc(raw).replace(/`([^`\n]+)`/g, function (_, c) {
      codes.push(c);
      return '\u0000' + (codes.length - 1) + '\u0000';
    });
    s = s.replace(/\*\*([^*\n]+)\*\*/g, '<strong>$1</strong>');
    s = s.replace(/(^|[^*])\*([^*\n]+)\*/g, '$1<em>$2</em>');
    s = s.replace(/\[([^\]\n]+)\]\((https?:\/\/[^\s)]+)\)/g, '<a href="$2" target="_blank" rel="noopener noreferrer">$1</a>');
    return s.replace(/\u0000(\d+)\u0000/g, function (_, i) { return '<code>' + codes[+i] + '</code>'; });
  }

  function render(src) {
    var lines = String(src).replace(/\r\n?/g, '\n').split('\n');
    var out = [];
    var para = [];
    var list = null; // { tag, items }
    var i = 0;

    function flushPara() {
      if (para.length) out.push('<p>' + para.map(inline).join('<br>') + '</p>');
      para = [];
    }
    function flushList() {
      if (list) out.push('<' + list.tag + '>' + list.items.map(function (t) { return '<li>' + inline(t) + '</li>'; }).join('') + '</' + list.tag + '>');
      list = null;
    }
    function flush() { flushPara(); flushList(); }

    while (i < lines.length) {
      var line = lines[i];
      var m;
      if ((m = /^```\s*([\w+-]*)\s*$/.exec(line))) {
        flush();
        var code = [];
        i++;
        while (i < lines.length && !/^```\s*$/.test(lines[i])) { code.push(lines[i]); i++; }
        i++; // 跳过收尾的 ```（流式输出时可能还没有，也没关系）
        out.push('<pre><code>' + esc(code.join('\n')) + '</code></pre>');
        continue;
      }
      if (/^\s*$/.test(line)) { flush(); i++; continue; }
      if ((m = /^(#{1,4})\s+(.*)$/.exec(line))) {
        flush();
        var level = Math.min(m[1].length + 2, 6);
        out.push('<h' + level + '>' + inline(m[2]) + '</h' + level + '>');
        i++; continue;
      }
      if (/^\s*([-*_])\1\1+\s*$/.test(line)) { flush(); out.push('<hr>'); i++; continue; }
      if ((m = /^\s*>\s?(.*)$/.exec(line))) {
        flush();
        var quote = [m[1]];
        i++;
        while (i < lines.length && (m = /^\s*>\s?(.*)$/.exec(lines[i]))) { quote.push(m[1]); i++; }
        out.push('<blockquote>' + quote.map(inline).join('<br>') + '</blockquote>');
        continue;
      }
      if ((m = /^\s*([-*+]|\d+[.)])\s+(.*)$/.exec(line))) {
        flushPara();
        var tag = /\d/.test(m[1]) ? 'ol' : 'ul';
        if (list && list.tag !== tag) flushList();
        if (!list) list = { tag: tag, items: [] };
        list.items.push(m[2]);
        i++; continue;
      }
      flushList();
      para.push(line);
      i++;
    }
    flush();
    return out.join('');
  }

  window.KMd = { render: render, esc: esc };
})();
