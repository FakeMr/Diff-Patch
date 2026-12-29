/* 单个文本文件的左右对照：点差异树里的「详情」按钮时，现场向服务端要这一个文件的新旧内容与逐行差异。
   依赖 app.js 暴露的 window.DP（取当前任务的差异条目与 taskId）。
   两列是各自独立的滚动容器：纵向滚动双向同步，横向各滚各的，长行不换行，所以每行高度恒定。 */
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
    viewable: false,
    /** 新增文件只有新版本一侧，用单栏展示 */
    single: false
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

  function showLoading(message) {
    var box = $("cmpLoading");
    box.textContent = message;
    box.classList.remove("hide");
  }

  function hideLoading() { $("cmpLoading").classList.add("hide"); }

  function clearPanes() {
    $("cmpRowsOld").innerHTML = "";
    $("cmpRowsNew").innerHTML = "";
  }

  /** 切换单栏 / 双栏：新增文件只有新版本内容，把「旧版本」整列隐藏，右侧占满宽度 */
  function setSingle(single) {
    state.single = !!single;
    var card = $("cmpCard");
    if (card) { card.classList.toggle("single", state.single); }
    var oldMeta = $("cmpOldMeta");
    if (oldMeta && state.single) { oldMeta.textContent = "旧版本没有这个文件"; }
  }

  function close() {
    modal().classList.remove("show");
    setSingle(false);
    clearPanes();
    hideLoading();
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
    clearPanes();
    $("cmpStat").textContent = "";
    $("cmpOldMeta").textContent = "";
    $("cmpNewMeta").textContent = "";
    $("cmpOnlyChanges").disabled = true;
    showLoading(message);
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

  function cellHtml(side, row, index) {
    var text = side === "old" ? row.oldText : row.newText;
    var no = side === "old" ? row.oldNo : row.newNo;
    var hunk = side === "old" ? row.oldHunk : row.newHunk;
    var markClass = side === "old" ? "del-char" : "add-char";
    var empty = (text === null || text === undefined);
    var cls = "cmp-cell " + side + " " + row.type + (empty ? " cmp-empty" : "");
    var content = empty ? "" : withMarks(text, hunk, markClass);
    return '<div class="' + cls + '" data-i="' + index + '">'
      + '<span class="no">' + ((no === null || no === undefined) ? "" : no) + "</span>"
      + '<span class="code">' + content + "</span></div>";
  }

  function gapHtml(from, to) {
    return '<div class="cmp-gap">… 省略 ' + (to - from + 1) + " 行相同内容 …</div>";
  }  function render() {
    var rows = state.rows;
    if (!rows.length) {
      showLoading("这个文件两边都没有内容");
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
        if (i > lastKept + 1) { blocks.push({ gap: true, from: lastKept + 1, to: i - 1 }); }
        blocks.push({ index: i });
        lastKept = i;
      }
    } else {
      for (var j = 0; j < rows.length; j++) { blocks.push({ index: j }); }
    }

    var oldHtml = "";
    var newHtml = "";
    for (var b = 0; b < blocks.length; b++) {
      var block = blocks[b];
      if (block.gap) {
        // 折叠提示只放在左侧，右侧用同高空白条占位，保证两边行位对齐
        if (!state.single) { oldHtml += gapHtml(block.from, block.to); }
        newHtml += '<div class="cmp-gap"></div>';
      } else {
        if (!state.single) { oldHtml += cellHtml("old", rows[block.index], block.index); }
        newHtml += cellHtml("new", rows[block.index], block.index);
      }
    }
    $("cmpRowsOld").innerHTML = oldHtml;
    $("cmpRowsNew").innerHTML = newHtml;
    $("cmpPaneOld").scrollTop = 0;
    $("cmpPaneNew").scrollTop = 0;
    hideLoading();
    highlight();
  }

  function highlight() {
    var lit = document.querySelectorAll("#cmpRowsOld .cmp-cell.current, #cmpRowsNew .cmp-cell.current");
    for (var i = 0; i < lit.length; i++) { lit[i].classList.remove("current"); }
    if (state.current < 0) { return; }
    var oldCell = $("cmpRowsOld").querySelector('[data-i="' + state.current + '"]');
    var newCell = $("cmpRowsNew").querySelector('[data-i="' + state.current + '"]');
    if (oldCell) { oldCell.classList.add("current"); }
    if (newCell) { newCell.classList.add("current"); }
    // 单栏（新增文件）时以右侧为准
    var pane = state.single ? $("cmpPaneNew") : $("cmpPaneOld");
    var cell = state.single ? newCell : oldCell;
    if (!cell || !pane) { return; }
    var target = Math.max(0, cell.offsetTop - pane.clientHeight / 2 + 10);
    if (Math.abs(pane.scrollTop - target) > 2) { pane.scrollTop = target; }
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
      modal().classList.add("show");
      fail("没有拿到这个任务的差异信息，请重新生成补丁后再试");
      return;
    }

    state.taskId = taskId;
    state.change = change;
    state.rows = [];
    state.diffIndexes = [];
    state.current = -1;
    state.onlyChanges = false;
    state.viewable = false;
    setSingle(false);

    var type = change.type || "MODIFIED";
    $("cmpBadge").className = "badge " + type;
    $("cmpBadge").textContent = type === "ADDED" ? "新增" : (type === "EXCLUDED" ? "已排除" : "修改");
    $("cmpTitle").textContent = String(change.path || "").split("/").pop();
    $("cmpPath").textContent = String(change.path || "");
    $("cmpOldMeta").textContent = "";
    $("cmpNewMeta").textContent = "";
    $("cmpStat").textContent = "正在读取…";
    $("cmpOnlyChanges").checked = false;
    $("cmpOnlyChanges").disabled = true;
    clearPanes();
    showLoading("正在读取两个版本的文件内容…");
    $("cmpTip").textContent = "差异行已标出色块：删除（红）、新增（绿）、修改（黄底 + 行内标红旧内容 / 标绿新内容）；长行不换行，可在每列里左右滚动";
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
      var single = data.mode === "added";
      setSingle(single);
      var stats = data.stats || {};
      $("cmpNewMeta").textContent = (data.newLineCount || 0) + " 行 · " + humanSize(data.newSize);
      if (single) {
        $("cmpOldMeta").textContent = "旧版本没有这个文件";
        $("cmpStat").textContent = "新增文件：" + (data.newLineCount || 0) + " 行全文（全部是新增内容）";
        $("cmpTip").textContent = "这是新版本新增的文件（旧版本里没有），补丁里放的就是这份内容；长行不换行，可在列里左右滚动";
      } else {
        $("cmpOldMeta").textContent = (data.oldLineCount || 0) + " 行 · " + humanSize(data.oldSize);
        $("cmpStat").textContent = "行级差异：新增 " + (stats.added || 0) + " 行 · 删除 " + (stats.removed || 0)
          + " 行 · 修改 " + (stats.modified || 0) + " 行";
        if (state.diffIndexes.length === 0) {
          $("cmpStat").textContent = "两版内容逐行一致（可能是行尾或编码层面的差异）";
        }
      }
      if (data.coarse) {
        $("cmpTip").textContent = "这段差异过大，已按整块替换展示（红=旧版本内容，绿=新版本内容）；长行不换行，可在每列里左右滚动";
      }
      var big = state.rows.length > BIG_FILE_LINES;
      // 新增文件每一行都是差异，「仅显示差异」没有意义，直接禁用
      state.onlyChanges = single ? false : big;
      $("cmpOnlyChanges").checked = state.onlyChanges;
      $("cmpOnlyChanges").disabled = single || state.rows.length <= 200;
      render();
    }).catch(function (e) {
      fail("读取失败：" + (e && e.message ? e.message : "网络异常"));
    });
  };

  /** 左右两列的纵向滚动双向同步：只同步纵向，横向各滚各的 */
  function linkScroll(a, b) {
    a.addEventListener("scroll", function () {
      if (Math.abs(b.scrollTop - a.scrollTop) < 1) { return; }
      b.scrollTop = a.scrollTop;
    }, { passive: true });
  }

  function bind() {
    var target = modal();
    if (!target) { return; }
    $("btnCloseTextDiff").onclick = close;
    $("cmpPrev").onclick = function () { step(-1); };
    $("cmpNext").onclick = function () { step(1); };
    $("cmpOnlyChanges").onchange = function () {
      state.onlyChanges = this.checked;
      state.current = -1;
      render();
    };
    // 和设置弹框一致：点旁边空白不关闭，避免误关
    target.onclick = function (e) {
      if (e.target === this) { e.stopPropagation(); }
    };
    linkScroll($("cmpPaneOld"), $("cmpPaneNew"));
    linkScroll($("cmpPaneNew"), $("cmpPaneOld"));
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
