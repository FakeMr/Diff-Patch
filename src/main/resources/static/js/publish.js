(function () {
  "use strict";

  var state = {
    settings: {},
    env: {},
    busy: false,
    report: null,
    activeGroup: "replaced",
    validatedOk: false,
    upToDate: false
  };

  // 内部确认弹框的回调：点「确认发布」后执行
  var confirmOnOk = null;

  // 页面自绘路径浏览弹框的当前状态（本机模式用）
  var picker = { mode: "dir", ext: "", inputId: "", current: "", parent: null };

  function $(id) { return document.getElementById(id); }

  function escapeHtml(text) {
    return String(text == null ? "" : text).replace(/[&<>"']/g, function (ch) {
      return { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[ch];
    });
  }

  function num(value) { return (value === null || value === undefined) ? 0 : Number(value); }

  function humanSize(bytes) {
    if (bytes === null || bytes === undefined || isNaN(bytes)) { return "-"; }
    var units = ["B", "KB", "MB", "GB", "TB"];
    var value = Number(bytes), index = 0;
    while (value >= 1024 && index < units.length - 1) { value = value / 1024; index++; }
    return value.toFixed(index === 0 ? 0 : (value >= 100 ? 0 : 1)) + " " + units[index];
  }

  function toast(message, isError) {
    var el = $("toast");
    el.textContent = message || "";
    el.className = "toast show" + (isError ? " err" : "");
    clearTimeout(el._t);
    el._t = setTimeout(function () { el.className = "toast"; }, 4000);
  }

  function showErr(message) {
    var box = $("errBox");
    if (!message) { box.className = "err-box"; box.textContent = ""; return; }
    box.className = "err-box show";
    box.textContent = message;
  }

  function isBrowserMode() { return (state.settings.pickerMode || "local") === "browser"; }

  // ---------------- 初始化：设置 / 环境 / 预填补丁路径

  function init() {
    bindEvents();
    loadEnv();
    prefillFromQuery();
    $("btnTheme").title = document.body.classList.contains("dark") ? "切换到浅色模式" : "切换到深色模式";
  }

  function loadEnv() {
    fetch("api/settings").then(function (r) { return r.json(); }).then(function (res) {
      if (res && res.ok) { state.settings = res.data || {}; }
      applyPickerMode();
    }).catch(function () { applyPickerMode(); });

    fetch("api/patch/env").then(function (r) { return r.json(); }).then(function (res) {
      if (res && res.ok) { state.env = res.data || {}; }
    }).catch(function () { /* 环境信息读不到不影响主流程 */ });
  }

  function prefillFromQuery() {
    var query = new URLSearchParams(window.location.search);
    var patch = query.get("patch");
    if (patch) { $("patchPath").value = patch; }
  }

  function applyPickerMode() {
    var browser = isBrowserMode();
    var pickerUnavailable = state.env.pickerAvailable === false;
    $("btnTargetDir").disabled = browser || pickerUnavailable;
    $("btnPatchFile").textContent = browser ? "上传文件" : "选择文件";
    $("pickerModeHint").innerHTML = browser
      ? "当前为<b>服务器对比</b>模式：补丁压缩包在浏览器里上传；目标部署目录需手填服务器上的绝对路径。模式在主页「设置」里切换。"
      : "当前为<b>本机对比</b>模式：直接选本机真实路径，不上传文件。";
  }

  // ---------------- 本机模式：页面自绘的路径浏览弹框

  function openPathPicker(mode, ext, inputId, title) {
    picker.mode = mode === "file" ? "file" : "dir";
    picker.ext = ext || "";
    picker.inputId = inputId;
    $("pathModalTitle").textContent = title || (picker.mode === "file" ? "选择文件" : "选择文件夹");
    $("pathOk").textContent = picker.mode === "file" ? "确定" : "选择此文件夹";
    var start = ($(inputId).value || "").trim();
    $("pathChosen").value = start;
    $("pathModal").className = "modal show";
    loadPathDir(start);
  }

  function closePathPicker() { $("pathModal").className = "modal"; }

  function loadPathDir(path) {
    var url = "api/path/browse?mode=" + encodeURIComponent(picker.mode)
      + (picker.ext ? "&ext=" + encodeURIComponent(picker.ext) : "")
      + "&path=" + encodeURIComponent(path || "");
    $("pathList").innerHTML = '<div class="path-empty">正在读取目录…</div>';
    fetch(url).then(function (r) { return r.json(); }).then(function (res) {
      if (!res.ok || !res.data) {
        $("pathList").innerHTML = '<div class="path-empty">' + escapeHtml(res.message || "读取目录失败") + "</div>";
        return;
      }
      renderPathDir(res.data);
    }).catch(function (e) {
      $("pathList").innerHTML = '<div class="path-empty">读取目录失败：' + escapeHtml(e.message) + "</div>";
    });
  }

  function samePath(a, b) {
    if (!a || !b) { return false; }
    return a.replace(/[\\/]+$/, "").toLowerCase() === b.replace(/[\\/]+$/, "").toLowerCase();
  }

  function renderPathSide(container, items, current) {
    if (!items || !items.length) { container.innerHTML = ""; return; }
    container.innerHTML = items.map(function (item) {
      var active = samePath(item.path, current) ? " active" : "";
      return '<button type="button" class="path-side-item' + active + '" data-path="'
        + escapeHtml(item.path) + '" title="' + escapeHtml(item.path) + '">' + escapeHtml(item.label) + "</button>";
    }).join("");
  }

  function renderPathDir(data) {
    picker.current = data.path;
    picker.parent = data.parent || null;
    $("pathCrumb").textContent = data.path;
    $("pathCrumb").title = data.path;
    $("pathUp").disabled = !picker.parent;
    renderPathSide($("pathShortcuts"), data.shortcuts, data.path);
    renderPathSide($("pathRoots"), data.roots, data.path);

    var rows = [];
    (data.dirs || []).forEach(function (dir) {
      rows.push('<div class="path-row" data-path="' + escapeHtml(dir.path) + '" data-dir="1">'
        + '<span class="ico">📁</span><span class="nm">' + escapeHtml(dir.name) + "</span></div>");
    });
    (data.files || []).forEach(function (file) {
      rows.push('<div class="path-row" data-path="' + escapeHtml(file.path) + '" data-dir="0">'
        + '<span class="ico">📄</span><span class="nm">' + escapeHtml(file.name) + "</span>"
        + '<span class="meta">' + humanSize(file.size || 0) + "</span></div>");
    });
    if (!rows.length) {
      rows.push('<div class="path-empty">' + (picker.mode === "file" ? "这个目录里没有匹配的文件" : "这个目录下没有子文件夹") + "</div>");
    }
    $("pathList").innerHTML = rows.join("");
    $("pathList").scrollTop = 0;

    if (picker.mode === "file") {
      var chosen = $("pathChosen").value.trim();
      if (data.picked) { chosen = data.picked; }
      if (chosen && chosen.indexOf(data.path) === 0) {
        $("pathChosen").value = chosen;
        markPathRow(chosen);
      }
    } else {
      $("pathChosen").value = data.path;
    }
  }

  function markPathRow(path) {
    Array.prototype.forEach.call($("pathList").querySelectorAll(".path-row"), function (row) {
      row.classList.toggle("sel", samePath(row.getAttribute("data-path"), path));
    });
  }

  function pickPathRow(row) {
    if (!row) { return; }
    $("pathChosen").value = row.getAttribute("data-path");
    markPathRow(row.getAttribute("data-path"));
  }

  function confirmPathPicker() {
    var chosen = $("pathChosen").value.trim();
    if (!chosen) {
      toast(picker.mode === "file" ? "请选择一个文件" : "请选择一个文件夹", true);
      return;
    }
    if (picker.mode === "file" && picker.ext) {
      var exts = picker.ext.toLowerCase().split(/[,\s]+/).filter(Boolean);
      var lower = chosen.toLowerCase();
      var matched = exts.some(function (ext) {
        return lower.endsWith("." + (ext.charAt(0) === "." ? ext.substring(1) : ext));
      });
      if (!matched) {
        toast("只支持 " + exts.map(function (e) { return "." + (e.charAt(0) === "." ? e.substring(1) : e); }).join(" / ") + " 文件", true);
        return;
      }
    }
    $(picker.inputId).value = chosen;
    setDeployEnabled(false);
    closePathPicker();
  }

  // ---------------- 浏览器模式：上传补丁压缩包到服务端临时目录

  function uploadArchive(btn) {
    var input = $("pickArchive");
    var files = Array.prototype.slice.call(input.files || []);
    if (!files.length) { return; }
    var raw = btn.textContent;
    btn.disabled = true;
    btn.textContent = "上传中 0%";

    var form = new FormData();
    form.append("kind", "archive");
    files.forEach(function (file) {
      form.append("relativePaths", file.name);
      form.append("files", file, file.name);
    });

    var xhr = new XMLHttpRequest();
    xhr.open("POST", "api/source/upload");
    xhr.upload.onprogress = function (e) {
      if (e.lengthComputable) {
        btn.textContent = "上传中 " + Math.round(e.loaded / e.total * 100) + "%";
      }
    };
    xhr.onload = function () {
      btn.disabled = false;
      btn.textContent = raw;
      var res = null;
      try { res = JSON.parse(xhr.responseText); } catch (e) { res = null; }
      if (!res || !res.ok) {
        toast((res && res.message) || ("上传失败，HTTP " + xhr.status), true);
        return;
      }
      $("patchPath").value = res.data.path;
      setDeployEnabled(false);
      toast("已上传 " + res.data.fileCount + " 个文件（" + humanSize(res.data.bytes) + "），路径已填入");
    };
    xhr.onerror = function () {
      btn.disabled = false;
      btn.textContent = raw;
      toast("上传失败：网络或服务端异常", true);
    };
    xhr.send(form);
  }

  // ---------------- 校验 / 发布

  function collectRequest() {
    var patchPath = $("patchPath").value.trim();
    var targetPath = $("targetPath").value.trim();
    if (!patchPath) { showErr("请先选择补丁文件"); return null; }
    if (!targetPath) { showErr("请先选择程序路径（要发布到的部署目录）"); return null; }
    showErr("");
    return { patchPath: patchPath, targetPath: targetPath };
  }

  function postPublish(url, body) {
    return fetch(url, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body)
    }).then(function (r) { return r.json(); });
  }

  function setBusy(busy) {
    state.busy = busy;
    $("btnValidate").disabled = busy;
    $("btnDeploy").disabled = busy || !state.validatedOk;
  }

  function setDeployEnabled(ok) {
    state.validatedOk = !!ok;
    state.upToDate = false;
    $("btnDeploy").disabled = !state.validatedOk;
    $("deployTip").textContent = state.validatedOk
      ? "校验通过，可以发布。改了补丁或程序路径后需要重新校验。"
      : "先点「校验补丁」，清单与补丁包一致后，「发布补丁」按钮才会解锁。";
  }

  function setUpToDate() {
    state.validatedOk = false;
    state.upToDate = true;
    $("btnDeploy").disabled = true;
    $("deployTip").textContent = "程序已是最新的，无需重复发布补丁。";
  }

  function validate() {
    var body = collectRequest();
    if (!body) { return; }
    $("resultCard").style.display = "none";
    setBusy(true);
    postPublish("api/publish/validate", body).then(function (res) {
      setBusy(false);
      if (!res || res.ok === false) {
        setDeployEnabled(false);
        showErr((res && res.message) || "校验请求失败");
        return;
      }
      state.report = res.data;
      renderValidation(state.report);
      if (state.report.upToDate) {
        setUpToDate();
        toast("无需发布补丁，程序已是最新的");
      } else {
        setDeployEnabled(!!state.report.ok);
      }
    }).catch(function (e) {
      setBusy(false);
      setDeployEnabled(false);
      showErr("校验失败：" + e.message);
    });
  }

  function deploy() {
    var body = collectRequest();
    if (!body) { return; }
    if (!state.validatedOk) {
      toast("请先校验补丁，校验通过后才能发布", true);
      return;
    }
    openConfirm(
      "确认把补丁发布到目标目录？<br>目标目录：" + escapeHtml(body.targetPath)
        + "<br>发布将覆盖同名文件、新增清单内文件，并删除清单内文件。请先确认目标是测试环境。",
      function () { doDeploy(body); });
  }

  function doDeploy(body) {
    $("resultCard").style.display = "none";
    setBusy(true);
    postPublish("api/publish/deploy", body).then(function (res) {
      setBusy(false);
      if (!res) { showErr("发布请求失败"); return; }
      var report = res.data;
      if (res.ok === false || !report || !report.ok) {
        // 清单不一致：不发布，弹出不一致明细
        state.report = report;
        if (report) { renderValidation(report); }
        setDeployEnabled(false);
        showErr((res && res.message) || "校验未通过，已中止发布，没有改动目标目录");
        return;
      }
      state.report = report;
      renderResult(report);
      toast(report.upToDate ? "无需发布补丁，程序已是最新的" : "补丁发布成功");
    }).catch(function (e) {
      setBusy(false);
      showErr("发布失败：" + e.message);
    });
  }

  // ---------------- 内部确认弹框（替代浏览器原生 confirm）

  function openConfirm(html, onOk) {
    $("confirmText").innerHTML = html;
    confirmOnOk = onOk;
    $("confirmModal").className = "modal show";
  }

  function closeConfirm() {
    $("confirmModal").className = "modal";
    confirmOnOk = null;
  }

  // ---------------- 结果渲染

  var TYPE_LABEL = { ADDED: "新增", MODIFIED: "修改", UPGRADED: "版本变化", DELETED: "删除" };

  function typeLabel(type) { return TYPE_LABEL[type] || type; }

  function entryRow(entry, group) {
    var badgeType = entry.type || "MODIFIED";
    var meta = group === "deleted" ? humanSize(entry.newSize) : humanSize(entry.newSize);
    var note = entry.note ? '<div class="note">' + escapeHtml(entry.note) + "</div>" : "";
    var oldPath = entry.oldPath ? '<div class="note">旧文件：' + escapeHtml(entry.oldPath) + "</div>" : "";
    return '<div class="entry-row">'
      + '<span class="badge ' + escapeHtml(badgeType) + '">' + escapeHtml(typeLabel(badgeType)) + "</span>"
      + '<div class="main"><div class="path">' + escapeHtml(entry.path) + "</div>" + oldPath + note + "</div>"
      + '<div class="meta">' + meta + "</div>"
      + "</div>";
  }

  function emptyRow(text) {
    return '<div class="empty">' + escapeHtml(text) + "</div>";
  }

  function renderValidation(report) {
    $("resultCard").style.display = "none";
    var card = $("validateCard");
    card.style.display = "";

    var summary = $("validateSummary");
    var ok = !!report.ok;
    var latest = !!report.upToDate;
    var title = latest ? "程序已是最新" : (ok ? "校验通过" : "校验未通过，已中止发布");
    summary.innerHTML = '<div class="summary-box ' + (ok ? "ok" : "fail") + '">'
      + '<div><div class="sum-title">' + escapeHtml(title) + "</div>"
      + '<div class="sum-sub">' + escapeHtml(report.message || "") + "</div></div>"
      + "</div>";

    var mismatch = $("mismatchBox");
    var groups = [
      { title: "清单里有、补丁包里找不到的文件", items: report.missingInPackage },
      { title: "补丁包里有、清单里没列的文件", items: report.extraInPackage },
      { title: "清单大小与补丁包实际大小不一致", items: report.sizeMismatch },
      { title: "清单里的路径不合法（绝对路径或想跳出目标目录）", items: report.invalidPaths }
    ];
    var html = "";
    groups.forEach(function (g) {
      if (!g.items || !g.items.length) { return; }
      html += '<div class="mismatch-group"><div class="mg-title">' + escapeHtml(g.title) + "（" + g.items.length + "）</div><ul>"
        + g.items.map(function (item) { return "<li>" + escapeHtml(item) + "</li>"; }).join("")
        + "</ul></div>";
    });
    mismatch.innerHTML = html;

    var list = $("manifestList");
    if (latest) {
      // 程序已是最新：没有待写入 / 待删除的条目，下面的清单列表不再展示
      list.style.display = "none";
      list.innerHTML = "";
      return;
    }
    list.style.display = "";
    var sections = [];
    if (report.patchable && report.patchable.length) {
      sections.push('<div class="tree-head">待写入补丁（新增 / 修改 / 版本变化） · ' + report.patchable.length + " 个</div>"
        + report.patchable.map(function (e) { return entryRow(e, "patchable"); }).join(""));
    }
    if (report.deletedEntries && report.deletedEntries.length) {
      sections.push('<div class="tree-head">需从目标目录删除 · ' + report.deletedEntries.length + " 个</div>"
        + report.deletedEntries.map(function (e) { return entryRow(e, "deleted"); }).join(""));
    }
    list.innerHTML = sections.length ? sections.join("") : emptyRow("清单里没有条目");
  }

  function renderResult(report) {
    $("validateCard").style.display = "none";
    var card = $("resultCard");
    // .result-card 在 app.css 里默认 display:none，这里要显示得用 block（置空会被那条样式吃掉）
    card.style.display = "block";

    $("rAdded").textContent = num(report.addedCount);
    $("rReplaced").textContent = num(report.replacedCount);
    $("rDeleted").textContent = num(report.deletedCount);
    $("rAbsent").textContent = num(report.absentCount);
    $("cntReplaced").textContent = "(" + num(report.replacedCount) + ")";
    $("cntAdded").textContent = "(" + num(report.addedCount) + ")";
    $("cntDeleted").textContent = "(" + num(report.deletedCount) + ")";

    state.activeGroup = "replaced";
    Array.prototype.forEach.call($("resultTabs").querySelectorAll(".tab"), function (tab) {
      tab.classList.toggle("active", tab.getAttribute("data-group") === state.activeGroup);
    });
    renderDeployList();
  }

  function deployGroup(group) {
    var report = state.report || {};
    if (group === "added") { return report.added || []; }
    if (group === "deleted") { return report.deleted || []; }
    return report.replaced || [];
  }

  function renderDeployList() {
    var entries = deployGroup(state.activeGroup);
    var box = $("deployList");
    if (!entries.length) {
      box.innerHTML = emptyRow(state.activeGroup === "added" ? "本次没有新增文件"
        : state.activeGroup === "deleted" ? "本次没有删除文件" : "本次没有替换文件");
      return;
    }
    box.innerHTML = entries.map(function (e) { return entryRow(e, state.activeGroup); }).join("");
  }

  // ---------------- 事件绑定

  function bindEvents() {
    $("btnPatchFile").onclick = function () {
      if (isBrowserMode()) {
        $("pickArchive").onchange = function () { uploadArchive($("btnPatchFile")); };
        $("pickArchive").value = "";
        $("pickArchive").click();
        return;
      }
      openPathPicker("file", "zip,war,jar", "patchPath", "选择补丁压缩包");
    };
    $("btnTargetDir").onclick = function () {
      if (isBrowserMode()) { toast("服务器模式下请直接粘贴部署目录的服务端路径", true); return; }
      openPathPicker("dir", "", "targetPath", "选择目标部署目录");
    };

    $("btnValidate").onclick = validate;
    $("btnDeploy").onclick = deploy;

    // 补丁路径 / 程序路径一改，上次校验结果就作废，发布按钮重新置灰
    $("patchPath").addEventListener("input", function () { setDeployEnabled(false); });
    $("targetPath").addEventListener("input", function () { setDeployEnabled(false); });

    // 内部确认弹框
    $("btnConfirmClose").onclick = closeConfirm;
    $("btnConfirmCancel").onclick = closeConfirm;
    $("btnConfirmOk").onclick = function () {
      var fn = confirmOnOk;
      closeConfirm();
      if (fn) { fn(); }
    };

    $("resultTabs").onclick = function (e) {
      var tab = e.target && e.target.closest ? e.target.closest(".tab") : null;
      if (!tab) { return; }
      state.activeGroup = tab.getAttribute("data-group");
      Array.prototype.forEach.call($("resultTabs").querySelectorAll(".tab"), function (node) {
        node.classList.toggle("active", node === tab);
      });
      renderDeployList();
    };

    $("pathModalClose").onclick = closePathPicker;
    $("pathCancel").onclick = closePathPicker;
    $("pathOk").onclick = confirmPathPicker;
    $("pathUp").onclick = function () { if (picker.parent) { loadPathDir(picker.parent); } };
    $("pathChosen").onkeydown = function (e) { if (e.key === "Enter") { confirmPathPicker(); } };
    $("pathList").onclick = function (e) {
      var row = e.target && e.target.closest ? e.target.closest(".path-row") : null;
      pickPathRow(row);
    };
    $("pathList").ondblclick = function (e) {
      var row = e.target && e.target.closest ? e.target.closest(".path-row") : null;
      if (!row || row.getAttribute("data-dir") !== "1") { return; }
      loadPathDir(row.getAttribute("data-path"));
    };
    [$("pathShortcuts"), $("pathRoots")].forEach(function (box) {
      box.onclick = function (e) {
        var item = e.target && e.target.closest ? e.target.closest(".path-side-item") : null;
        if (!item) { return; }
        loadPathDir(item.getAttribute("data-path"));
      };
    });

    $("btnTheme").onclick = function () {
      var dark = !document.body.classList.contains("dark");
      document.body.classList.toggle("dark", dark);
      $("btnTheme").title = dark ? "切换到浅色模式" : "切换到深色模式";
      try { localStorage.setItem("diff-patch-theme", dark ? "dark" : "light"); } catch (e) { /* 忽略 */ }
    };
  }

  init();
})();
