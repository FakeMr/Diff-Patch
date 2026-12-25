/* 单个文本文件的左右对照：点差异树里的「详情」按钮时，现场向服务端要这一个文件的新旧内容与逐行差异。
   依赖 app.js 暴露的 window.DP（取当前任务的差异条目与 taskId）。 */
(function () {
  var CONTEXT = 3;
  var BIG_FILE_LINES = 2000;

  var state = {
    taskId: null,
    change: null,
    rows: [],
    diffIndexes: [],
    current: -1,
    onlyChanges: false,
    viewable: false
  };

  function $(id) { return document.getElementById(id); }

  function esc(text) {
    return String(text).replace(/[&<>"']/g, function (ch) {
      return { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[ch];
    });
  }

  function humanSize(bytes) {
    if (bytes === null || bytes === undefined || isNaN(bytes)) { return "-"; }
    var units = ["B", "KB", "MB", "GB", "TB"];
    var value = Number(bytes), index = 0;
    while (value >= 1024 && index < units.length - 1) { value = value / 1024; index++; }
    return value.toFixed(index === 0 ? 0 : (value >= 100 ? 0 : 1)) + " " + units[index];
  }

  function modal() { return $("textDiffModal"); }

  function isOpen() { return modal().classList.contains("show"); }

  function close() {
    modal().classList.remove("show");
    $("cmpBody").innerHTML = "";
    state.taskId = null;
    state.change = null;
    state.rows = [];
    state.diffIndexes = [];
    state.current = -1;
    state.onlyChanges = false;
    state.viewable = false;
  }

  function fail(message) {
    state.viewable = false;
    state.rows = [];
    state.diffIndexes = [];
    $("cmpStat").textContent = "";
    $("cmpOldMeta").textContent = "";
    $("cmpNewMeta").textContent = "";
    $("cmpOnlyChanges").disabled = true;
    $("cmpBody").innerHTML = '<div class="cmp-loading">' + esc(message) + '</div>';
  }

  /** 行内变动区间标注：hunk 为 [start, end)，start>=end 时说明这一侧没变（纯插入/纯删除的另一侧） */
  function withMarks(text, hunk, markClass) {
    if (!hunk || hunk.length < 2) { return esc(text); }
    var start = hunk[0], end = hunk[1];
    if (start >= end) { return esc(text); }
    return esc(text.slice(0, start))
      + '<mark class="' + markClass + '">' + esc(text.slice(start, end)) + "</mark>"
      + esc(text.slice(end));
  }

  function cellHtml(side, no, text, hunk, markClass) {
    var empty = (text === null || text === undefined);
    var cls = "cmp-cell " + side + (empty ? " empty" : "");
    var noText = (no === null || no === undefined) ? "" : no;
    var content = empty ? "" : withMarks(text, hunk, markClass);
    return '<div class="' + cls + '"><span class="no">' + noText + '</span>'
      + '<span class="code">' + content + "</span></div>";
  }

  function rowHtml(row, index) {
    var oldCell = cellHtml("old", row.oldNo, row.oldText, row.oldHunk, "del-char");
    var newCell = cellHtml("new", row.newNo, row.newText, row.newHunk, "add-char");
    return '<div class="cmp-row ' + row.type + '" data-i="' + index + '">' + oldCell + newCell + "</div>";
  }

  function render() {
    var rows = state.rows;
    var body = $("cmpBody");
    if (!rows.length) {
      body.innerHTML = '<div class="cmp-loading">这个文件两边都没有内容</div>';
      return;
    }
    var blocks = [];
    if (state.onlyChanges) {
      var keep = {};
      for (var d = 0; d < state.diffIndexes.length; d++) {
        for (var k = state.diffIndexes[d] - CONTEXT; k <= state.diffIndexes[d] + CONTEXT; k++) {
          if (k >= 0 && k < rows.length) { keep[k] = true; }
        }
      }
      var lastKept = -1;
      for (var i = 0; i < rows.length; i++) {
        if (!keep[i]) { continue; }
        if (i > lastKept + 1) {
          blocks.push({ gap: true, from: lastKept + 1, to: i - 1 });
        }
        blocks.push({ index: i });
        lastKept = i;
      }
    } else {
      for (var j = 0; j < rows.length; j++) { blocks.push({ index: j }); }
    }

    var html = "";
    for (var b = 0; b < blocks.length; b++) {
      var block = blocks[b];
      if (block.gap) {
        var hidden = block.to - block.from + 1;
        html += '<div class="cmp-gap">… 省略 ' + hidden + " 行相同内容 …</div>";
      } else {
        html += rowHtml(rows[block.index], block.index);
      }
    }
    body.innerHTML = html;
    highlight();
  }

  function highlight() {
    var body = $("cmpBody");
    var previous = body.querySelector(".cmp-row.current");
    if (previous) { previous.classList.remove("current"); }
    if (state.current < 0) { return; }
    var target = body.querySelector('.cmp-row[data-i="' + state.current + '"]');
    if (!target) { return; }
    target.classList.add("current");
    target.scrollIntoView({ block: "center" });
  }

  function step(delta) {
    if (!state.diffIndexes.length) { return; }
    if (state.current < 0) {
      state.current = delta > 0 ? state.diffIndexes[0] : state.diffIndexes[state.diffIndexes.length - 1];
    } else {
      var pos = state.diffIndexes.indexOf(state.current);
      if (pos < 0) { pos = delta > 0 ? -1 : state.diffIndexes.length; }
      state.current = state.diffIndexes[(pos + delta + state.diffIndexes.length) % state.diffIndexes.length];
    }
    highlight();
  }

  window.openTextDiff = function (index) {
    var DP = window.DP;
    if (!DP) { return; }
    var change = DP.getChange(index);
    var taskId = DP.getTaskId();
    if (!change || !taskId) {
      fail("没有拿到这个任务的差异信息，请重新生成补丁后再试");
      modal().classList.add("show");
      return;
    }

    state.taskId = taskId;
    state.change = change;
    state.rows = [];
    state.diffIndexes = [];
    state.current = -1;
    state.onlyChanges = false;
    state.viewable = false;

    $("cmpBadge").className = "badge MODIFIED";
    $("cmpBadge").textContent = "修改";
    $("cmpTitle").textContent = String(change.path || "").split("/").pop();
    $("cmpPath").textContent = String(change.path || "");
    $("cmpOldMeta").textContent = "";
    $("cmpNewMeta").textContent = "";
    $("cmpStat").textContent = "正在读取…";
    $("cmpOnlyChanges").checked = false;
    $("cmpOnlyChanges").disabled = true;
    $("cmpBody").innerHTML = '<div class="cmp-loading">正在读取两个版本的文件内容…</div>';
    $("cmpTip").textContent = "差异行已标出色块：删除（红）、新增（绿）、修改（黄底 + 行内标红旧内容 / 标绿新内容）";
    modal().classList.add("show");

    var url = "api/patch/tasks/" + encodeURIComponent(taskId)
      + "/text-diff?path=" + encodeURIComponent(change.path);
    fetch(url).then(function (r) { return r.json(); }).then(function (res) {
      if (!res || !res.ok) {
        fail((res && res.message) || "读取失败");
        return;
      }
      var data = res.data || {};
      if (!data.viewable) {
        fail(data.message || "这个文件不支持左右对照");
        return;
      }
      state.viewable = true;
      state.rows = data.rows || [];
      state.diffIndexes = [];
      for (var i = 0; i < state.rows.length; i++) {
        if (state.rows[i].type !== "same") { state.diffIndexes.push(i); }
      }
      var stats = data.stats || {};
      $("cmpOldMeta").textContent = (data.oldLineCount || 0) + " 行 · " + humanSize(data.oldSize);
      $("cmpNewMeta").textContent = (data.newLineCount || 0) + " 行 · " + humanSize(data.newSize);
      $("cmpStat").textContent = "行级差异：新增 " + (stats.added || 0) + " 行 · 删除 " + (stats.removed || 0)
        + " 行 · 修改 " + (stats.modified || 0) + " 行";
      if (state.diffIndexes.length === 0) {
        $("cmpStat").textContent = "两版内容逐行一致（可能是行尾或编码层面的差异）";
      }
      if (data.coarse) {
        $("cmpTip").textContent = "这段差异过大，已按整块替换展示（红=旧版本内容，绿=新版本内容）";
      }
      var big = state.rows.length > BIG_FILE_LINES;
      state.onlyChanges = big;
      $("cmpOnlyChanges").checked = big;
      $("cmpOnlyChanges").disabled = state.rows.length <= 200;
      render();
    }).catch(function (e) {
      fail("读取失败：" + (e && e.message ? e.message : "网络异常"));
    });
  };

  function bind() {
    var target = modal();
    if (!target) { return; }
    $("btnCloseTextDiff").onclick = close;
    $("cmpPrev").onclick = function () { step(-1); };
    $("cmpNext").onclick = function () { step(1); };
    $("cmpOnlyChanges").onchange = function () {
      state.onlyChanges = this.checked;
      render();
    };
    // 和设置弹框一致：点旁边空白不关闭，避免误关
    target.onclick = function (e) {
      if (e.target === this) { e.stopPropagation(); }
    };
    document.addEventListener("keydown", function (e) {
      if (!isOpen()) { return; }
      var tag = e.target && e.target.tagName ? e.target.tagName.toLowerCase() : "";
      if (tag === "input" || tag === "textarea") { return; }
      if (e.key === "Escape") { close(); }
      else if (e.key === "n" || e.key === "N") { step(1); }
      else if (e.key === "p" || e.key === "P") { step(-1); }
    });
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", bind);
  } else {
    bind();
  }
})();
