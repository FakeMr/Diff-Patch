(function () {
  var PHASE_LABEL = {
    PENDING: "排队中",
    SCAN: "扫描文件",
    COMPARE: "比对文件内容",
    HASH: "计算文件哈希",
    COPY: "写入差异文件",
    ZIP: "压缩补丁包",
    DONE: "已完成",
    FAILED: "失败"
  };

  var TYPE_LABEL = { ADDED: "新增", MODIFIED: "修改", UPGRADED: "版本变化", DELETED: "删除", EXCLUDED: "已排除" };

  /** 版本变化方向的中文说明 */
  var VERSION_DIR_LABEL = { upgrade: "升级", downgrade: "降级", change: "版本号未变" };

  var state = { taskId: null, timer: null, result: null, tab: "changed", env: {}, settings: null,
    limitSummary: null, outputTouched: false, pickerUnavailable: false, popItems: [], popIndex: -1, popKind: "",
    // 页面上手动排除的路径：目录以 / 结尾；reIncluded 是「整目录排除后又单独恢复」的文件（优先级更高）
    excluded: [], reIncluded: [], busy: false,
    // 生成补丁后又在树上改了排除项 → 手里那份补丁就过期了，下载按钮先灰掉
    productStale: false,
    // 目录的展开 / 收起状态（按目录相对路径记），刷新列表时照原样还原，别让用户折好的目录又弹开
    collapsed: {}, progressTimer: null,
    // 「已忽略」清单（class 只差编译信息 / 只差行分隔符）的展开状态，重跑比对后保留用户的选择
    ignoredExpanded: false,
    // 「补丁名称 / 输出目录」默认收成一行（都有默认值），展开状态同样保留
    optsExpanded: false };
  var $ = function (id) { return document.getElementById(id); };

  function toast(message, isError) {
    var el = $("toast");
    el.textContent = message || "";
    el.className = "toast show" + (isError ? " err" : "");
    clearTimeout(el._t);
    el._t = setTimeout(function () { el.className = "toast"; }, 4000);
  }

  function showError(message) {
    var box = $("errBox");
    if (!message) { box.className = "err-box"; box.textContent = ""; return; }
    box.className = "err-box show";
    box.textContent = message;
  }

  function humanSize(bytes) {
    if (bytes === null || bytes === undefined || isNaN(bytes)) { return "-"; }
    var units = ["B", "KB", "MB", "GB", "TB"];
    var value = Number(bytes), index = 0;
    while (value >= 1024 && index < units.length - 1) { value = value / 1024; index++; }
    return value.toFixed(index === 0 ? 0 : (value >= 100 ? 0 : 1)) + " " + units[index];
  }

  function num(value) { return (value === null || value === undefined) ? 0 : Number(value); }

  // 补丁名默认值预览：旧版本目录名 / war 文件名（去掉后缀）+ -patch
  function updateNamePlaceholder() {
    var oldPath = ($("oldPath").value || "").trim();
    if (!oldPath) {
      $("patchName").placeholder = "留空即 patch（默认取旧版本名称）";
    } else {
      var name = oldPath.replace(/\\/g, "/").split("/").pop() || "";
      if (/\.(war|zip|jar)$/i.test(name)) { name = name.replace(/\.(war|zip|jar)$/i, ""); }
      $("patchName").placeholder = "留空即 " + (name ? name + "-patch" : "patch");
    }
    updateOptsSummary();
  }

  // 补丁名称的默认值：取自 placeholder 里的「留空即 xxx」（与后端规则一致）
  function defaultPatchName() {
    var text = ($("patchName").placeholder || "").replace(/^留空即 /, "").replace(/（.*$/, "");
    return text.trim() || "patch";
  }

  // 折叠状态下把「实际会用到的名称和目录」直接写在这一行上，不用展开也知道结果
  function updateOptsSummary() {
    var el = $("patchOptsSummary");
    if (!el) { return; }
    var customName = ($("patchName").value || "").trim();
    var customDir = ($("outputDir").value || "").trim();
    var name = customName || defaultPatchName();
    var dir;
    if (isBrowserMode()) {
      dir = customDir || "服务器上上传文件所在目录";
    } else if (state.outputTouched && customDir) {
      dir = customDir;
    } else {
      // 没被用户改过就读新版本路径自己算，和 updateOutputDefault 的规则保持一致
      var newPath = ($("newPath").value || "").trim();
      dir = newPath ? (parentDirOf(newPath) || "").replace(/\//g, "\\") : "";
      if (!dir) { dir = "选完新版本自动填"; }
    }
    var custom = !!customName || (state.outputTouched && !!customDir);
    var text = (custom ? "自定义：" : "默认：") + name + "　→　" + dir;
    el.textContent = text;
    el.title = "补丁名称：" + name + "\n输出目录：" + dir + "\n（留空项按默认值，点「展开」可以改）";
    el.className = "opts-val" + (custom ? " custom" : "");
  }

  function setOptsExpanded(expanded) {
    state.optsExpanded = !!expanded;
    if (!$("patchOptsBox")) { return; }
    $("patchOptsBox").className = "opts-box" + (state.optsExpanded ? " expanded" : "");
    $("btnToggleOpts").textContent = state.optsExpanded ? "收起" : "展开";
    updateOptsSummary();
    if (state.optsExpanded) {
      // 展开后光标直接落到能改的输入框上（名称有值就落到目录）
      var focusId = ($("patchName").value || "").trim() ? "outputDir" : "patchName";
      try { $(focusId).focus(); $(focusId).select(); } catch (e) { /* 不强制 */ }
    }
  }

  // ---------------- 对比模式（本机对比 / 服务器对比）
  function currentPickerMode() {
    return (state.settings && state.settings.pickerMode) || "local";
  }

  function isBrowserMode() { return currentPickerMode() === "browser"; }

  // 设置里的「对比模式」是单选框
  function setPickerModeRadio(value) {
    var nodes = document.getElementsByName("pickerMode");
    for (var i = 0; i < nodes.length; i++) {
      nodes[i].checked = (nodes[i].value === value);
    }
  }

  function getPickerModeRadio() {
    var nodes = document.getElementsByName("pickerMode");
    for (var i = 0; i < nodes.length; i++) {
      if (nodes[i].checked) { return nodes[i].value; }
    }
    return "local";
  }

  // 按当前模式调整按钮文案与提示
  function applyPickerMode() {
    var browser = isBrowserMode();
    $("btnNewDir").textContent = browser ? "上传文件夹" : "选择文件夹";
    $("btnNewWar").textContent = browser ? "上传文件" : "选择文件";
    $("btnOldDir").textContent = browser ? "上传文件夹" : "选择文件夹";
    $("btnOldWar").textContent = browser ? "上传文件" : "选择文件";
    $("btnOutDir").textContent = "选择目录";
    $("btnOutDir").disabled = browser || state.pickerUnavailable === true;
    $("outputDir").placeholder = browser
      ? "留空则输出到服务器上上传文件所在目录，也可手填服务器上的绝对路径"
      : "留空默认与新版本同目录，例如 D:\\release\\patches";
    $("pickerModeHint").innerHTML = browser
      ? "当前对比模式：<b>服务器对比</b> —— 在浏览器里选文件夹或压缩包，上传到服务器（jar 所在目录下的 uploads）再比对；可在设置里切换"
      : "当前对比模式：<b>本机对比</b> —— 直接选本机真实路径，不上传文件（工具跑在自己电脑上时最快）；可在设置里切换";
    updateOptsSummary();
  }

  // 浏览器上传：把选中的文件夹 / 压缩包传到服务端，拿到临时目录路径
  function uploadSelection(kind, targetId, btn) {
    var input = kind === "folder" ? $("pickFolder") : $("pickArchive");
    var files = Array.prototype.slice.call(input.files || []);
    if (!files.length) { return; }
    var raw = btn.textContent;
    btn.disabled = true;
    btn.textContent = "上传中 0%";

    var form = new FormData();
    form.append("kind", kind);
    var bytes = 0;
    files.forEach(function (file) {
      var relative = file.webkitRelativePath || file.name;
      bytes += file.size;
      form.append("relativePaths", relative);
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
      $(targetId).value = res.data.path;
      updateNamePlaceholder();
      if (targetId === "outputDir") { state.outputTouched = true; updateOptsSummary(); }
      if (targetId === "newPath") { updateOutputDefault(); }
      toast("已上传 " + res.data.fileCount + " 个文件（" + humanSize(res.data.bytes) + "），路径已填入");
    };
    xhr.onerror = function () {
      btn.disabled = false;
      btn.textContent = raw;
      toast("上传失败：网络或服务端异常", true);
    };
    xhr.send(form);
  }

  // 统一的「选来源」入口：按模式走系统对话框或浏览器上传
  function chooseSource(kind, ext, inputId, btn, title) {
    if (!isBrowserMode()) {
      openPathPicker(kind === "dir" ? "dir" : "file", ext, inputId, title);
      return;
    }
    if (kind !== "dir") {
      // 压缩包：单文件选择
      $("pickArchive").onchange = function () { uploadSelection("archive", inputId, btn); };
      $("pickArchive").value = "";
      $("pickArchive").click();
      return;
    }
    $("pickFolder").onchange = function () { uploadSelection("folder", inputId, btn); };
    $("pickFolder").value = "";
    $("pickFolder").click();
  }

  // ---------------- 路径选择（页面自绘的浏览弹框，替代原来那个 Swing 系统对话框）
  var picker = { mode: "dir", ext: "", inputId: "", current: "", parent: null };

  function openPathPicker(mode, ext, inputId, title) {
    picker.mode = mode === "file" ? "file" : "dir";
    picker.ext = ext || "";
    picker.inputId = inputId;
    $("pathModalTitle").textContent = title
      || (picker.mode === "file" ? "选择文件" : "选择文件夹");
    $("pathOk").textContent = picker.mode === "file" ? "确定" : "选择此文件夹";
    // 输入框里已有路径就从它开始（文件会打开所在目录并选中），否则默认桌面
    var start = ($(inputId).value || "").trim();
    $("pathChosen").value = start;
    $("pathModal").className = "modal show";
    loadPathDir(start);
  }

  function closePathPicker() {
    $("pathModal").className = "modal";
  }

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
        + '<span class="meta">' + humanSize(file.size || 0) + (file.modified ? " · " + escapeHtml(file.modified) : "") + "</span></div>");
    });
    if (!rows.length) {
      rows.push('<div class="path-empty">' + (picker.mode === "file"
        ? "这个目录里没有匹配的文件（" + (picker.ext ? "只看 " + escapeHtml(picker.ext.split(",").map(function (e) { return "." + e; }).join(" / ")) : "不限后缀") + "）"
        : "这个目录下没有子文件夹") + "</div>");
    }
    if (data.truncated) {
      rows.push('<div class="path-empty">目录条目太多，只显示前 ' + (data.dirs || []).length + (data.files || []).length + " 项，可以直接在下面输入完整路径</div>");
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
      // 选文件夹时，进到哪一层就默认选这一层（点某个子文件夹再改成那个）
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
    var path = row.getAttribute("data-path");
    $("pathChosen").value = path;
    markPathRow(path);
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
    var inputId = picker.inputId;
    $(inputId).value = chosen;
    updateNamePlaceholder();
    if (inputId === "outputDir") { state.outputTouched = true; updateOptsSummary(); }
    if (inputId === "newPath") { updateOutputDefault(); }
    closePathPicker();
  }

  function bindPathPicker() {
    if (!$("pathModal")) { return; }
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
  }

  // ---------------- 拖拽：把文件夹 / war / zip 包直接拖进「新版来源」「旧版来源」
  var ARCHIVE_RE = /\.(war|zip|jar)$/i;

  function fillSourcePath(inputId, path) {
    $(inputId).value = path;
    updateNamePlaceholder();
    if (inputId === "newPath") { updateOutputDefault(); }
  }

  // 浏览器愿意给绝对路径的几种情况：非标准 File.path，或 dataTransfer 里的 file:/// 文本
  function droppedFilePath(dt) {
    if (!dt) { return ""; }
    var files = Array.prototype.slice.call(dt.files || []);
    if (files.length === 1 && typeof files[0].path === "string" && files[0].path) { return files[0].path; }
    var keys = ["text/uri-list", "text/plain", "text/html"];
    for (var i = 0; i < keys.length; i++) {
      var raw = "";
      try { raw = dt.getData(keys[i]) || ""; } catch (e) { raw = ""; }
      if (!raw) { continue; }
      var hit = /file:\/\/\/([A-Za-z]:[\\/][^"'>\r\n]+)/.exec(raw);
      if (hit) {
        var p = hit[1];
        try { p = decodeURIComponent(p); } catch (e2) { /* 保持原样 */ }
        return p.replace(/\//g, "\\").replace(/\\+$/, "");
      }
    }
    return "";
  }

  // 拖入的目录 / 文件逐层展开成「文件 + 相对路径」（浏览器只给内容，不给绝对路径）
  function collectDroppedEntries(dt, files) {
    var items = Array.prototype.slice.call((dt && dt.items) || []);
    var entries = [];
    items.forEach(function (item) {
      if (item.kind !== "file" || !item.webkitGetAsEntry) { return; }
      var entry = item.webkitGetAsEntry();
      if (entry) { entries.push(entry); }
    });
    if (!entries.length) {
      return Promise.resolve(files.map(function (f) { return { file: f, relative: f.name }; }));
    }
    var collected = [];
    function walk(entry, prefix) {
      return new Promise(function (resolve) {
        if (entry.isFile) {
          entry.file(function (f) {
            collected.push({ file: f, relative: prefix + f.name });
            resolve();
          }, function () { resolve(); });
          return;
        }
        var reader = entry.createReader();
        var children = [];
        function readMore() {
          reader.readEntries(function (batch) {
            if (!batch || !batch.length) {
              Promise.all(children.map(function (child) { return walk(child, prefix + entry.name + "/"); }))
                .then(resolve);
              return;
            }
            children = children.concat(Array.prototype.slice.call(batch));
            readMore();
          }, function () { resolve(); });
        }
        readMore();
      });
    }
    return Promise.all(entries.map(function (e) { return walk(e, ""); })).then(function () { return collected; });
  }

  // 浏览器拿不到绝对路径时的兜底：把拖入的内容存到本机服务（同「服务器对比」的上传，但服务就在本机），
  // 再把落盘路径填进来源框；只是本机复制，不走网络外传。
  function uploadDropped(targetId, container, dt, files) {
    var status = container.querySelector(".drop-status");
    function say(text) {
      if (!status) { return; }
      status.textContent = text;
      status.className = "drop-status show";
    }
    function clear() {
      if (!status) { return; }
      status.textContent = "";
      status.className = "drop-status";
    }
    say("读取拖入内容…");
    collectDroppedEntries(dt, files).then(function (items) {
      if (!items.length) { clear(); toast("没有读到拖入的文件", true); return; }
      var singleFile = items.length === 1 && items[0].relative.indexOf("/") < 0;
      if (singleFile && !ARCHIVE_RE.test(items[0].relative)) {
        clear();
        toast("只支持文件夹或 war / zip / jar 包，单个普通文件读不到完整路径", true);
        return;
      }
      var kind = (items.length === 1 && ARCHIVE_RE.test(items[0].relative)) ? "archive" : "folder";
      var form = new FormData();
      form.append("kind", kind);
      items.forEach(function (item) {
        form.append("relativePaths", item.relative);
        form.append("files", item.file, item.relative.replace(/^.*\//, ""));
      });
      var xhr = new XMLHttpRequest();
      xhr.open("POST", "api/source/upload?drop=true");
      xhr.upload.onprogress = function (e) {
        if (e.lengthComputable) { say("本地登记中 " + Math.round(e.loaded / e.total * 100) + "%"); }
      };
      xhr.onload = function () {
        clear();
        var res = null;
        try { res = JSON.parse(xhr.responseText); } catch (e) { res = null; }
        if (!res || !res.ok) {
          toast((res && res.message) || ("登记失败，HTTP " + xhr.status), true);
          return;
        }
        fillSourcePath(targetId, res.data.path);
        toast("已把 " + res.data.fileCount + " 个文件存到本机 uploads（" + humanSize(res.data.bytes) + "），路径已填入");
      };
      xhr.onerror = function () { clear(); toast("本地登记失败：网络或服务端异常", true); };
      xhr.send(form);
      say("本地登记中 0%");
    });
  }

  function bindDropZone(container, inputId) {
    if (!container) { return; }
    var status = document.createElement("span");
    status.className = "drop-status";
    container.appendChild(status);

    function hasFiles(e) {
      var types = Array.prototype.slice.call((e.dataTransfer && e.dataTransfer.types) || []);
      return types.indexOf("Files") >= 0;
    }

    container.addEventListener("dragover", function (e) {
      if (!hasFiles(e)) { return; }
      e.preventDefault();
      e.dataTransfer.dropEffect = "copy";
      container.classList.add("drop-active");
    });
    container.addEventListener("dragleave", function (e) {
      if (e.relatedTarget && container.contains(e.relatedTarget)) { return; }
      container.classList.remove("drop-active");
    });
    container.addEventListener("drop", function (e) {
      var dt = e.dataTransfer;
      var files = Array.prototype.slice.call((dt && dt.files) || []);
      var fileItems = Array.prototype.slice.call((dt && dt.items) || []).filter(function (it) {
        return it.kind === "file";
      });
      // 拖 folder 时 files 可能是空的，只有 items 里的 entry，所以这里两者都认
      if (!files.length && !fileItems.length) { return; }
      e.preventDefault();
      e.stopPropagation();
      container.classList.remove("drop-active");
      hideDropOverlay();
      var direct = droppedFilePath(dt);
      if (direct) {
        fillSourcePath(inputId, direct);
        toast("已填入：" + direct);
        return;
      }
      uploadDropped(inputId, container, dt, files);
    });
  }

  function showDropOverlay() {
    if ($("dropOverlay")) { $("dropOverlay").className = "drop-overlay show"; }
  }

  function hideDropOverlay() {
    if ($("dropOverlay")) { $("dropOverlay").className = "drop-overlay"; }
  }

  // 拖到输入框以外松手时，阻止浏览器直接打开文件把页面顶掉；同时给个提示层
  function bindWindowDropGuard() {
    ["dragenter", "dragover"].forEach(function (type) {
      window.addEventListener(type, function (e) {
        var types = Array.prototype.slice.call((e.dataTransfer && e.dataTransfer.types) || []);
        if (types.indexOf("Files") < 0) { return; }
        e.preventDefault();
        if (e.dataTransfer) { e.dataTransfer.dropEffect = "copy"; }
        showDropOverlay();
      });
    });
    window.addEventListener("dragleave", function (e) {
      if (!e.relatedTarget) { hideDropOverlay(); }
    });
    window.addEventListener("drop", function (e) {
      if (e.dataTransfer && (e.dataTransfer.files || []).length) { e.preventDefault(); }
      hideDropOverlay();
      Array.prototype.forEach.call(document.querySelectorAll(".path-line"), function (line) {
        line.classList.remove("drop-active");
      });
    });
  }

  // 输出目录默认与新版本同目录（新版本是文件夹则取它的上级目录）
  function parentDirOf(path) {
    var normalized = path.replace(/\\/g, "/").replace(/\/+$/, "");
    var index = normalized.lastIndexOf("/");
    if (index <= 1) { return ""; }
    return normalized.substring(0, index);
  }

  function updateOutputDefault() {
    // 浏览器上传模式下来源是服务端临时目录，不自动填这个临时路径，留空由服务端决定
    if (!isBrowserMode() && !state.outputTouched) {
      var newPath = ($("newPath").value || "").trim();
      var dir = newPath ? parentDirOf(newPath) : "";
      $("outputDir").value = dir ? dir.replace(/\//g, "\\") : "";
    }
    updateOptsSummary();
  }

  // ---------------- 提交任务（文件差异 / 生成补丁 共用）
  function readSources() {
    var newPath = $("newPath").value.trim();
    var oldPath = $("oldPath").value.trim();
    if (!newPath) { toast("请选择或填写新版本地址", true); return null; }
    if (!oldPath) { toast("请选择或填写旧版本地址", true); return null; }
    return { newPath: newPath, oldPath: oldPath };
  }

  function startTask(payload, preview) {
    if (state.busy) { return; }
    showError("");
    $("detailLine").className = "detail-line";
    state.limitSummary = null;
    $("resultCard").className = "card result-card";
    showProgress();
    state.busy = true;
    $("btnGenerate").disabled = true;
    if ($("btnMakePatch")) { $("btnMakePatch").disabled = true; }
    setProgress("PENDING", 0, 0, preview ? "正在提交差异比对任务" : "正在提交生成补丁任务");

    fetch("api/patch/generate", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(payload)
    }).then(function (r) { return r.json(); }).then(function (res) {
      if (!res.ok) { throw new Error(res.message || "提交失败"); }
      state.taskId = res.data.taskId;
      poll(preview);
    }).catch(function (e) {
      state.busy = false;
      $("btnGenerate").disabled = false;
      if ($("btnMakePatch")) { $("btnMakePatch").disabled = false; }
      hideProgress();
      showError((preview ? "文件差异失败：" : "生成失败：") + e.message);
      toast(e.message, true);
    });
  }

  /** 第一步：只比差异，不生成任何文件 */
  function compareOnly() {
    var sources = readSources();
    if (!sources) { return; }
    startTask({ newPath: sources.newPath, oldPath: sources.oldPath, writePatch: false }, true);
  }

  /** 第二步：按当前的排除结果生成补丁 */
  function makePatch() {
    var sources = readSources();
    if (!sources) { return; }
    var outputDir = ($("outputDir").value || "").trim();
    if (!outputDir && !isBrowserMode()) {
      updateOutputDefault();
      outputDir = ($("outputDir").value || "").trim();
    }
    if (!outputDir && !isBrowserMode()) {
      // 输出目录是必填：收起状态下取不到就自动展开，并把光标放上去
      setOptsExpanded(true);
      toast("请选择或填写输出目录", true);
      return;
    }
    var patchable = collectPatchable().length;
    if (!patchable) { toast("当前没有要写入补丁的文件（都排除了）", true); return; }
    startTask({
      newPath: sources.newPath,
      oldPath: sources.oldPath,
      outputDir: outputDir,
      patchName: ($("patchName").value || "").trim(),
      writePatch: true,
      excludedPaths: state.excluded.slice(),
      includedPaths: state.reIncluded.slice()
    }, false);
  }

  // 进度层：悬浮在页面中央 + 遮罩挡住操作，任务结束（成功 / 失败 / 异常）后收起
  function showProgress() {
    $("progressOverlay").className = "progress-overlay show";
    $("progressCard").className = "progress-card";
  }

  function hideProgress() {
    clearTimeout(state.progressTimer);
    $("progressOverlay").className = "progress-overlay";
  }

  function finishProgress(delay) {
    if (!state.busy) {
      $("progressCard").className = "progress-card done";
      clearTimeout(state.progressTimer);
      state.progressTimer = setTimeout(hideProgress, delay === undefined ? 720 : delay);
    }
  }

  function setProgress(phase, current, total, message) {
    $("pPhase").textContent = PHASE_LABEL[phase] || phase;
    var pct = 0;
    if (total > 0) { pct = Math.min(100, Math.round(current * 100 / total)); }
    $("pPct").textContent = pct + "%";
    var bar = $("pBar");
    bar.className = "bar" + (total > 0 ? "" : " indeterminate");
    bar.firstElementChild.style.width = (total > 0 ? pct : 35) + "%";
    $("pMsg").textContent = message || "";
  }

  /** 生成结果区（下载 / 打开目录 / 路径）只在真生成过补丁后出现；排除改动后就置为「过期」，免得下载到旧包 */
  function refreshProductArea() {
    var result = state.result;
    var hasProduct = !!result && !result.preview && !!result.patchDir;
    var stale = hasProduct && !!state.productStale;
    $("resultActions").className = (hasProduct ? "actions" : "actions hidden") + (stale ? " stale" : "");
    $("boxPatchDir").className = hasProduct ? "pathbox" : "pathbox hidden";
    $("boxZip").className = hasProduct ? "pathbox" : "pathbox hidden";
    $("btnDownload").href = hasProduct && !stale
      ? "api/patch/tasks/" + state.taskId + "/download" : "#";
    $("btnDownloadLabel").textContent = stale ? "重新生成后可下载" : "下载补丁文件";
  }

  function poll(preview) {
    clearInterval(state.timer);
    state.timer = setInterval(function () {
      fetch("api/patch/tasks/" + state.taskId)
        .then(function (r) { return r.json(); })
        .then(function (res) {
          if (!res.ok) { throw new Error(res.message || "任务查询失败"); }
          var task = res.data;
          setProgress(task.phase, num(task.current), num(task.total), task.message);
          if (task.state === "SUCCESS") {
            stopPolling();
            state.busy = false;
            setProgress("DONE", num(task.total), num(task.total), preview ? "文件差异比对完成" : "补丁生成完成");
            renderResult(task.result);
            $("btnGenerate").disabled = false;
            toast(preview ? "文件差异比对完成（还没生成补丁）" : "补丁生成完成");
            finishProgress();
          } else if (task.state === "FAILED") {
            stopPolling();
            state.busy = false;
            $("btnGenerate").disabled = false;
            if ($("btnMakePatch")) { $("btnMakePatch").disabled = false; }
            hideProgress();
            showError(task.error || task.message || "失败");
            if (task.summary) {
              state.limitSummary = task.summary;
              $("detailLine").className = "detail-line show";
            } else {
              state.limitSummary = null;
              $("detailLine").className = "detail-line";
            }
            toast(task.error || "失败", true);
          }
        }).catch(function (e) {
          stopPolling();
          state.busy = false;
          $("btnGenerate").disabled = false;
          if ($("btnMakePatch")) { $("btnMakePatch").disabled = false; }
          hideProgress();
          showError("查询任务失败：" + e.message);
        });
    }, 600);
  }

  function stopPolling() {
    clearInterval(state.timer);
    state.timer = null;
  }

  // ---------------- 结果渲染
  /**
   * 「已忽略」清单：字节不同但运行时等价的文件（class 只差编译信息 / 只差行分隔符）。
   * 这些文件不进差异树、也不进补丁，容易被当成「少了一个文件」，所以按条列出来，
   * 标明忽略原因和新旧大小，一眼能对上。
   */
  function renderIgnoredFiles(result) {
    var list = (result && result.ignoredFiles) || [];
    var box = $("ignoredBox");
    if (!box) { return; }
    if (!list.length) {
      box.className = "ignored-box";
      $("ignoredList").innerHTML = "";
      return;
    }
    var classCount = 0;
    var eolCount = 0;
    list.forEach(function (file) {
      if (file.classNoise) { classCount++; } else if (file.lineEnding) { eolCount++; }
    });
    var kinds = [];
    if (classCount > 0) { kinds.push("class 只差编译信息 " + classCount + " 个"); }
    if (eolCount > 0) { kinds.push("只差行分隔符 " + eolCount + " 个"); }
    $("ignoredTitle").textContent = "已忽略 " + list.length + " 个文件"
      + (kinds.length ? "（" + kinds.join(" + ") + "）" : "");
    $("ignoredList").innerHTML = list.map(function (file, idx) {
      var tag = file.classNoise ? "class" : (file.lineEnding ? "行分隔符" : "忽略");
      return '<div class="ignored-item" data-i="' + idx + '" title="点开看忽略原因">'
        + '<span class="reason">' + escapeHtml(tag) + "</span>"
        + '<span class="path">' + escapeHtml(file.path) + "</span>"
        + '<span class="size">' + num(file.oldSize) + " → " + num(file.newSize) + " B</span>"
        + '<span class="more">原因</span></div>';
    }).join("");
    $("btnToggleIgnored").textContent = state.ignoredExpanded ? "收起" : "展开";
    box.className = "ignored-box show" + (state.ignoredExpanded ? " expanded" : "");
  }

  function renderResult(result) {
    if (!result) { return; }
    state.result = result;
    $("detailLine").className = "detail-line";
    state.limitSummary = null;
    // 新的一次比对：目录展开状态重新来过（默认全展开）
    state.collapsed = {};
    $("resultCard").className = "card result-card show";
    $("resultTitle").textContent = result.preview ? "差异结果（还没生成补丁）" : "差异结果";
    $("sAdded").textContent = num(result.addedCount);
    $("sModified").textContent = num(result.modifiedCount);
    $("sDeleted").textContent = num(result.deletedCount);
    if ($("sUpgraded")) { $("sUpgraded").textContent = num(result.upgradedCount); }
    if ($("sExcluded")) { $("sExcluded").textContent = num(result.excludedCount); }
    if ($("sManualExcluded")) { $("sManualExcluded").textContent = num(result.manualExcludedCount); }
    $("sUnchanged").textContent = num(result.unchangedCount);
    $("sSize").textContent = result.preview ? "—" : humanSize(result.zipBytes);
    renderIgnoredFiles(result);
    updateOptsSummary();

    // 补丁产物只在「生成补丁」之后才有；文件差异阶段隐藏这些块，改展示「生成补丁」操作区
    var hasProduct = !result.preview && !!result.patchDir;
    state.productStale = false;
    $("makePatchBox").className = "make-patch" + (hasProduct ? "" : " pending");
    $("btnMakePatch").textContent = hasProduct ? "重新生成补丁" : "生成补丁";
    $("rPatchDir").textContent = result.patchDir || "-";
    $("rZip").textContent = result.zipFile || "-";
    var publishLink = $("btnPublish");
    if (publishLink) {
      publishLink.href = result.zipFile
        ? "publish.html?patch=" + encodeURIComponent(result.zipFile)
        : "publish.html";
    }
    refreshProductArea();

    // 服务端已按当前排除项生成过补丁时，把界面的排除状态同步成服务端那套（差异树里就是一条条「已排除」）
    if (!result.preview) {
      state.excluded = [];
      state.reIncluded = [];
      (result.changes || []).forEach(function (change) {
        if (change.type === "EXCLUDED" && change.excludeReason === "manual") {
          state.excluded.push(change.path);
        }
      });
    }

    $("resultSub").textContent = "新版本：" + (result.newSourceType || "")
      + "　旧版本：" + (result.oldSourceType || "")
      + "　耗时：" + (num(result.durationMs) / 1000).toFixed(1) + "s"
      + (hasProduct ? "　写入：" + humanSize(result.copiedBytes) : "")
      + (num(result.upgradedCount) > 0
        ? "　jar 版本变化：" + num(result.upgradedCount) + " 个（计入修改，其中升级 "
          + num(result.jarUpgradeCount) + " / 降级 " + num(result.jarDowngradeCount) + "）" : "")
      + (num(result.excludedCount) > 0
        ? "　已排除配置文件：" + num(result.excludedCount) + " 个（没放进补丁）" : "")
      + (num(result.manualExcludedCount) > 0
        ? "　手动排除：" + num(result.manualExcludedCount) + " 个" : "")
      + (num(result.lineEndingIgnoredCount) > 0
        ? "　仅行分隔符不同已忽略：" + num(result.lineEndingIgnoredCount) + " 个" : "")
      + (num(result.classNoiseIgnoredCount) > 0
        ? "　class 编译差异已忽略：" + num(result.classNoiseIgnoredCount) + " 个" : "");

    $("filter").value = "";
    refreshStats();
    renderList();
    if (result.limitExceeded) {
      toast("差异文件 " + num(result.patchFileCount) + " 个，超过最大补丁文件数量上限；"
        + "可以先在差异树里排除一些文件 / 目录，再点「生成补丁」", true);
    }
    if (result.detailTruncated) {
      var omitted = num(result.detailDeletedOmitted);
      toast(omitted > 0
        ? "差异过多：新增 / 修改全部展示，删除项只展示了一部分（省掉 " + omitted + " 条），完整清单见 patch-manifest.txt"
        : "差异过多，页面只展示前 " + result.changes.length + " 条，完整清单见 patch-manifest.txt", true);
    }
    $("resultCard").scrollIntoView({ behavior: "smooth", block: "start" });
  }

  // ---------------- 手动排除 / 恢复（只在页面上生效，真正写补丁时才发给服务端）
  function normalizePathText(path) {
    return String(path || "").replace(/\\/g, "/").replace(/^\.\//, "");
  }

  /** 这个路径是否被手动排除：目录前缀命中，或者单独排除了这个文件；reIncluded 里的文件优先恢复 */
  function isUserExcluded(path) {
    var value = normalizePathText(path);
    if (state.reIncluded.indexOf(value) >= 0) { return false; }
    for (var i = 0; i < state.excluded.length; i++) {
      var item = state.excluded[i];
      if (item.charAt(item.length - 1) === "/") {
        if (value.indexOf(item) === 0) { return true; }
      } else if (item === value) {
        return true;
      }
    }
    return false;
  }

  /** 这个目录是否被整目录排除（目录行上的按钮用） */
  function isDirExcluded(dirPath) {
    return state.excluded.indexOf(normalizePathText(dirPath) + "/") >= 0;
  }

  /** 这条差异在页面上算不算「已排除」 */
  function effectiveExcluded(change) {
    return rowType(change) === "EXCLUDED";
  }

  /** 当前会写进补丁的条目：按页面当前的状态算（新增 + 修改 + 版本变化，没被排掉、或者已被放回） */
  function collectPatchable() {
    var result = state.result;
    if (!result) { return []; }
    return (result.changes || []).filter(function (change) {
      var type = rowType(change);
      return type === "ADDED" || type === "MODIFIED" || type === "UPGRADED";
    });
  }

  /** 统计卡、页签计数、「生成补丁」提示都按「排除后的结果」实时刷新 */
  function refreshStats() {
    var result = state.result;
    if (!result) { return; }
    var changes = result.changes || [];
    var added = 0, modified = 0, manual = 0, config = 0;
    changes.forEach(function (change) {
      var type = rowType(change);
      if (type === "ADDED") {
        added++;
      } else if (type === "MODIFIED" || type === "UPGRADED") {
        modified++;
      } else if (type === "EXCLUDED") {
        if (change.type === "EXCLUDED" && change.excludeReason !== "manual") {
          config++;
        } else {
          manual++;
        }
      }
    });
    // 明细可能被截断：没返回的部分按服务端统计算，这里就不覆盖数字了
    var truncated = !!result.detailTruncated;
    if (!truncated) {
      $("sAdded").textContent = added;
      $("sModified").textContent = modified;
      if ($("sExcluded")) { $("sExcluded").textContent = config; }
      if ($("sManualExcluded")) { $("sManualExcluded").textContent = manual; }
    }
    $("tabCountChanged").textContent = "(" + (added + modified + manual + config) + ")";
    $("tabCountDeleted").textContent = "(" + num(result.deletedCount) + ")";
    var patchable = collectPatchable().length;
    $("makePatchTip").textContent = patchable
      ? "会写入补丁 " + patchable + " 个文件（新增 + 修改，已扣掉排除的、加上放回的）"
      : "当前所有差异都被排除了，没有文件会写进补丁";
    $("btnMakePatch").disabled = !patchable || state.busy;
  }

  /** 把这一行放回补丁：手动排掉的从排除名单里去掉；被后缀排除的记进「放回名单」 */
  function restoreRow(change) {
    var path = normalizePathText(change.path);
    var idx = state.excluded.indexOf(path);
    if (idx >= 0) { state.excluded.splice(idx, 1); }
    var coveredByDir = state.excluded.some(function (item) {
      return item.charAt(item.length - 1) === "/" && path.indexOf(item) === 0;
    });
    // 被后缀排除的、或者上面整目录被排掉的：都靠「放回名单」单独捞出来
    if ((change.type === "EXCLUDED" || coveredByDir) && state.reIncluded.indexOf(path) < 0) {
      state.reIncluded.push(path);
    }
    afterExclusionChanged();
  }

  /** 把这一行从补丁里去掉：被后缀排除又放回来的，只是取消「放回」；其它情况记一条手动排除 */
  function excludeRow(change) {
    var path = normalizePathText(change.path);
    var idx = state.reIncluded.indexOf(path);
    if (change.type === "EXCLUDED") {
      if (idx >= 0) { state.reIncluded.splice(idx, 1); }
      afterExclusionChanged();
      return;
    }
    if (idx >= 0) { state.reIncluded.splice(idx, 1); }
    if (state.excluded.indexOf(path) < 0) { state.excluded.push(path); }
    afterExclusionChanged();
  }

  /** 路径是否在某个「目录前缀」下面（prefix 以 / 结尾） */
  function isUnderPrefix(path, prefix) {
    return path !== prefix && path.indexOf(prefix) === 0;
  }

  /** 整个目录排除：目录下所有文件都排掉，包括之前单独恢复过的 */
  function excludeDir(dirPath) {
    var prefix = normalizePathText(dirPath) + "/";
    // 先清掉目录内部那些零散的排除 / 放回记录，统一由这一条前缀管，避免状态互相打架
    state.excluded = state.excluded.filter(function (item) {
      return item !== prefix && !isUnderPrefix(item, prefix);
    });
    state.excluded.push(prefix);
    state.reIncluded = state.reIncluded.filter(function (item) {
      return !isUnderPrefix(item, prefix);
    });
    afterExclusionChanged();
  }

  /** 整个目录恢复：目录下所有文件都加回来，包括之前单独排除的、以及被后缀排除的配置文件 */
  function restoreDir(dirPath) {
    var prefix = normalizePathText(dirPath) + "/";
    // 前缀自己（"js/"）也要去掉，isUnderPrefix 只判「下面」的条目
    state.excluded = state.excluded.filter(function (item) {
      return item !== prefix && !isUnderPrefix(item, prefix);
    });
    state.reIncluded = state.reIncluded.filter(function (item) {
      return !isUnderPrefix(item, prefix);
    });
    // 后缀排除是服务端规则，想在这次带上只能靠「放回名单」一个个捞：把目录内命中的都捞出来
    var changes = (state.result && state.result.changes) || [];
    changes.forEach(function (change) {
      if (change.type !== "EXCLUDED") { return; }
      var path = normalizePathText(change.path || "");
      if (!isUnderPrefix(path, prefix)) { return; }
      if (state.reIncluded.indexOf(path) < 0) { state.reIncluded.push(path); }
    });
    afterExclusionChanged();
  }

  function clearExclusions() {
    state.excluded = [];
    state.reIncluded = [];
    afterExclusionChanged();
  }

  function afterExclusionChanged() {
    hideDiffPop();
    // 已经生成过补丁、又改了排除项：手里那份 zip 就过期了，提示重新生成，别让人下载旧的
    if (state.result && !state.result.preview && state.result.patchDir) {
      state.productStale = true;
    }
    refreshProductArea();
    refreshStats();
    renderList();
  }

  // 把差异列表按相对路径聚成目录树：{ name, path, dirs: {}, files: [], count }
  function buildTree(items) {
    var root = { name: "", path: "", dirs: {}, files: [], count: 0 };
    items.forEach(function (change, index) {
      var parts = String(change.path || "").split("/").filter(function (part) { return part !== ""; });
      var node = root;
      node.count++;
      for (var i = 0; i < parts.length - 1; i++) {
        var name = parts[i];
        if (!node.dirs[name]) {
          node.dirs[name] = { name: name, path: parts.slice(0, i + 1).join("/"), dirs: {}, files: [], count: 0 };
        }
        node = node.dirs[name];
        node.count++;
      }
      node.files.push({ name: parts.length ? parts[parts.length - 1] : change.path, change: change, index: index });
    });
    return root;
  }

  /** 后缀在「视为文本」列表里才给「详情」（jar / class / 图片等二进制不显示） */
  function isTextPath(name) {
    var dot = name.lastIndexOf(".");
    if (dot <= 0) { return false; }
    var ext = name.substring(dot + 1).toLowerCase();
    var texts = (state.settings && state.settings.textExtensions) || [];
    return texts.indexOf(ext) >= 0;
  }

  /** 哪些差异条目能点「详情」看内容：新增、修改，以及被排除掉但内容确实变了的 */
  function detailable(change) {
    var type = rowType(change);
    if (type === "ADDED" || type === "MODIFIED") { return true; }
    if (change.type === "EXCLUDED") { return change.excludedFrom === "ADDED" || change.excludedFrom === "MODIFIED"; }
    return false;
  }

  /** 当前是否按「放回名单」恢复了这个文件（整目录排除后单独放回，或后缀排除后想跟着发布） */
  function isRestored(path) {
    return state.reIncluded.indexOf(normalizePathText(path)) >= 0;
  }

  /**
   * 这一行现在到底算哪一类：
   * 被手动排除 / 被后缀排除的，看页面当前选择 —— 排着就是 EXCLUDED，放回来了就当它原本的类型（新增 / 修改 / 版本变化）。
   */
  function rowType(change) {
    if (change.type === "EXCLUDED") {
      var origin = change.excludedFrom || "MODIFIED";
      if (change.excludeReason === "manual") {
        return isUserExcluded(change.path) ? "EXCLUDED" : origin;
      }
      return isRestored(change.path) ? origin : "EXCLUDED";
    }
    // 页面刚排掉的（还没重新比对，服务端类型仍是新增 / 修改）也要当「已排除」看
    if ((change.type === "ADDED" || change.type === "MODIFIED" || change.type === "UPGRADED")
      && isUserExcluded(change.path)) {
      return "EXCLUDED";
    }
    return change.type;
  }

  function renderTreeNode(node, depth) {
    var indent = ' style="padding-left:' + (depth * 16 + 12) + 'px"';
    var html = "";
    Object.keys(node.dirs).sort(function (a, b) { return a.localeCompare(b, "zh"); }).forEach(function (name) {
      var child = node.dirs[name];
      var dirExcluded = isDirExcluded(child.path);
      var dirCollapsed = !!state.collapsed[child.path];
      html += '<div class="tree-dir' + (dirExcluded ? " excluded" : "") + (dirCollapsed ? " collapsed" : "")
        + '" data-dir="' + escapeHtml(child.path) + '"' + indent + '>'
        + '<span class="arrow">▼</span>'
        + '<span class="dir-name">' + escapeHtml(child.name) + '</span>'
        + '<span class="cnt">' + child.count + " 个文件" + (dirExcluded ? "（整目录已排除）" : "") + "</span>"
        + '<button class="mini ' + (dirExcluded ? "restore-btn" : "exclude-btn") + ' dir-btn" type="button"'
        + ' data-dir="' + escapeHtml(child.path) + '" title="'
        + (dirExcluded ? "把这个目录（含子目录）重新加入补丁" : "整个目录（含子目录）不写进补丁")
        + '">' + (dirExcluded ? "恢复" : "排除") + "</button></div>"
        + '<div class="tree-children' + (dirCollapsed ? " collapsed" : "") + '">' + renderTreeNode(child, depth + 1) + "</div>";
    });
    node.files.sort(function (a, b) { return a.name.localeCompare(b.name, "zh"); }).forEach(function (item) {
      var change = item.change;
      var type = rowType(change);
      var label = TYPE_LABEL[type] || type;
      // 这一行现在是不是「被排着」：手动排掉的、按后缀排掉的（没放回）
      var rowExcluded = type === "EXCLUDED";
      var manualExcluded = rowExcluded && (change.type !== "EXCLUDED" || change.excludeReason === "manual");
      var size = (type === "DELETED" || (change.type === "EXCLUDED" && change.excludedFrom === "DELETED"))
        ? humanSize(change.oldSize) : humanSize(change.newSize);
      var oldTag = (type === "UPGRADED" && change.oldPath)
        ? '<span class="old-jar">原 ' + escapeHtml(change.oldPath.split("/").pop()) + "</span>" : "";
      // 版本变化：把方向（升级 / 降级）直接写在行上，不用点开就能看出来
      var versionTag = (type === "UPGRADED" && change.oldVersion && change.newVersion)
        ? '<span class="old-jar">' + escapeHtml(change.oldVersion + " → " + change.newVersion)
          + " " + (VERSION_DIR_LABEL[change.versionDirection] || "") + "</span>" : "";
      var detailBtn = (detailable(change) && isTextPath(item.name))
        ? '<button class="mini detail-btn" type="button" data-i="' + item.index
          + '" title="' + (type === "ADDED" ? "查看新增文件的内容（旧版本没有它）" : "左右对照查看这个文本文件改了哪些行")
          + '">详情</button>' : "";
      // 排除 / 恢复按钮：会进补丁的三类，以及「按后缀排除、想这次跟着发布」的配置文件
      var toggleBtn = "";
      var originType = change.type === "EXCLUDED" ? (change.excludedFrom || "MODIFIED") : change.type;
      var canToggle = originType === "ADDED" || originType === "MODIFIED" || originType === "UPGRADED";
      if (canToggle && rowExcluded) {
        toggleBtn = '<button class="mini restore-btn" type="button" data-i="' + item.index
          + '" title="' + (manualExcluded ? "重新加入补丁" : "这次发布要带上这个文件（覆盖被后缀排除的设置）")
          + '">恢复</button>';
      } else if (canToggle) {
        toggleBtn = '<button class="mini exclude-btn" type="button" data-i="' + item.index
          + '" title="这个文件不写进补丁">排除</button>';
      }
      var manualTag = manualExcluded ? '<span class="old-jar manual">已手动排除</span>'
        : (rowExcluded ? "" : (change.type === "EXCLUDED" ? '<span class="old-jar manual">已放回</span>' : ""));
      html += '<div class="tree-file' + (rowExcluded ? " excluded" : "")
        + '" data-i="' + item.index + '"' + indent + '>'
        + '<span class="badge ' + type + '">' + label + "</span>"
        + '<span class="name">' + escapeHtml(item.name) + "</span>" + oldTag + versionTag + manualTag + toggleBtn + detailBtn
        + '<span class="num">' + size + "</span></div>";
    });
    return html;
  }

  function renderList() {
    var result = state.result;
    var container = $("filelist");
    if (!result) { container.innerHTML = '<div class="empty">暂无数据</div>'; return; }
    var filter = $("filter").value.trim().toLowerCase();
    var items = (result.changes || []).filter(function (change) {
      if (state.tab === "changed" && change.type === "DELETED") { return false; }
      if (state.tab === "deleted" && change.type !== "DELETED") { return false; }
      if (filter && change.path.toLowerCase().indexOf(filter) === -1) { return false; }
      return true;
    });

    if (!items.length) {
      container.innerHTML = '<div class="empty">' + (state.tab === "deleted" ? "没有文件被删除" : "没有差异文件") + "</div>";
      return;
    }

    var limit = 1000;
    var shown = items.slice(0, limit);
    state.popItems = shown;
    hideDiffPop();
    var tree = buildTree(shown);
    var more = items.length > limit
      ? '<div class="empty">仅展示前 ' + limit + " 条，共 " + items.length + " 条</div>" : "";
    var omitted = num(result.detailDeletedOmitted);
    if (state.tab === "deleted" && omitted > 0) {
      more += '<div class="empty">删除项共 ' + num(result.deletedCount) + " 条，明细只返回了 "
        + (num(result.deletedCount) - omitted) + " 条（其余 " + omitted
        + " 条未返回，完整清单见 patch-manifest.txt）</div>";
    }

    // 重排列表前后把滚动位置还原，点排除 / 恢复时视野不跳
    var keepScroll = container.scrollTop;
    container.innerHTML = '<div class="tree"><div class="tree-head"><span>目录 / 文件（点击目录可展开收起）</span>'
      + "<span>大小</span></div>" + renderTreeNode(tree, 0) + "</div>" + more;
    container.scrollTop = keepScroll;
  }

  // ---------------- 单个文件的差异信息浮层（点击文件树里的某一行）
  function jarVersionOf(name) {
    var stem = String(name || "").replace(/\.jar$/i, "");
    var parts = stem.split("-");
    for (var i = parts.length - 1; i >= 1; i--) {
      if (/^[0-9]/.test(parts[i])) { return parts.slice(i).join("-"); }
    }
    return "";
  }

  function sizeCompareText(change, excludedNow) {
    if (change.type === "ADDED") { return "新增 " + humanSize(change.newSize); }
    if (change.type === "DELETED") { return "删除前 " + humanSize(change.oldSize); }
    if (change.type === "EXCLUDED") {
      if (change.excludedFrom === "DELETED") { return "新版本已删除（旧版 " + humanSize(change.oldSize) + "）"; }
      if (change.excludedFrom === "ADDED") {
        return "新版本新增 " + humanSize(change.newSize) + (excludedNow ? "（没放进补丁）" : "");
      }
    }
    var oldSize = num(change.oldSize), newSize = num(change.newSize), delta = newSize - oldSize;
    var sign = delta > 0 ? "+" : (delta < 0 ? "-" : "");
    var pct = oldSize > 0
      ? "，" + (delta > 0 ? "+" : "") + (delta * 100 / oldSize).toFixed(1) + "%" : "";
    return humanSize(oldSize) + " → " + humanSize(newSize)
      + "（" + sign + humanSize(Math.abs(delta)) + pct + "）"
      + (excludedNow ? "　没放进补丁" : "");
  }

  function diffRow(key, value, mono) {
    return '<div class="diff-row"><span class="k">' + key + '</span><span class="v'
      + (mono ? " mono" : "") + '">' + escapeHtml(value) + "</span></div>";
  }

  function hintOf(type) {
    if (type === "ADDED") { return "新版本新增的文件，补丁里会包含它。"; }
    if (type === "DELETED") { return "新版本已删除的文件：只在清单里列出，补丁不会把它从旧版本删掉，需要人工确认是否清理。"; }
    if (type === "UPGRADED") { return "同一目录下同一 artifact 的 jar 被新版本文件取代，按「修改」处理：补丁里放的是新文件，不算新增也不算删除。括号里的版本号能看出是升级还是降级。"; }
    if (type === "EXCLUDED") { return "命中你在「设置」里勾选的排除配置文件后缀：内容照样比对、照样统计，但不会写进补丁（这些文件在部署环境里常被现场改过，直接覆盖会冲掉生产配置）。确需它跟着发布，就去设置里取消这个后缀。"; }
    return "两版内容不同，按修改处理：补丁里放的是新版本文件。";
  }

  function showDiffPop(index, anchor) {
    var change = state.popItems[index];
    if (!change) { return; }
    var pop = $("diffPop");
    if (state.popIndex === index && pop.classList.contains("show")) {
      hideDiffPop();
      return;
    }
    state.popIndex = index;
    state.popKind = "change";
    var type = rowType(change);
    $("diffPopBadge").className = "badge " + type;
    $("diffPopBadge").textContent = TYPE_LABEL[type] || type;
    $("diffPopTitle").textContent = String(change.path || "").split("/").pop();

    var rows = [];
    if (type === "UPGRADED") {
      var from = String(change.oldPath || "").split("/").pop();
      var to = String(change.path || "").split("/").pop();
      rows.push(diffRow("文件名", from + "  →  " + to));
      var vFrom = change.oldVersion || jarVersionOf(from);
      var vTo = change.newVersion || jarVersionOf(to);
      if (vFrom || vTo) { rows.push(diffRow("版本号", vFrom + "  →  " + vTo)); }
      rows.push(diffRow("方向", VERSION_DIR_LABEL[change.versionDirection || ""] || "无法比较"));
    }
    rows.push(diffRow("路径", change.path));
    if (type === "UPGRADED" && change.oldPath) { rows.push(diffRow("旧路径", change.oldPath)); }
    var manualExcluded = change.type === "EXCLUDED"
      ? change.excludeReason === "manual"
      : (type === "EXCLUDED");
    // 「有没有被排掉」按页面当前的选择算，不按上一次生成补丁时的结果，免得树和浮层显示不一致
    var excludedNow = type === "EXCLUDED";
    if (change.type === "EXCLUDED") {
      var fromLabel = TYPE_LABEL[change.excludedFrom] || "变化";
      if (manualExcluded) {
        rows.push(diffRow("原类型", fromLabel));
        rows.push(diffRow("排除状态", excludedNow
          ? "在差异树里手动排除，不会写进补丁（点「恢复」可加回）"
          : "没有被排除，会写进补丁"));
      } else {
        rows.push(diffRow("原类型", fromLabel + "（命中排除后缀 ."
          + String(change.path || "").split(".").pop() + "，" + (excludedNow ? "未放进补丁" : "这次已放回补丁") + "）"));
        rows.push(diffRow("排除状态", excludedNow
          ? "按「排除配置文件后缀」自动排除，点「恢复」可以这次单独带上它"
          : "已被页面放回，这次会写进补丁（设置里的勾选不受影响）"));
      }
    }
    if (change.type !== "EXCLUDED" && excludedNow) {
      rows.push(diffRow("原类型", TYPE_LABEL[change.type] || change.type));
      rows.push(diffRow("排除状态", "在差异树里手动排除，不会写进补丁（点「恢复」可加回）"));
    }
    rows.push(diffRow("大小", sizeCompareText(change, excludedNow)));
    rows.push(diffRow(type === "ADDED" ? "旧 SHA-256" : "旧 SHA-256",
      change.oldHash || "—", true));
    rows.push(diffRow("新 SHA-256", change.newHash || "—", true));
    if (change.oldHash && change.newHash) {
      rows.push(diffRow("哈希是否相同", change.oldHash === change.newHash ? "相同" : "不同"));
    }
    var note = (change.type !== "EXCLUDED" && type === "EXCLUDED")
      ? "这次在差异树里手动排除了它，不会写进补丁；点「恢复」可以加回来。"
      : hintOf(type);
    if (manualExcluded && excludedNow && change.type === "EXCLUDED") {
      note += " 当前这条已在差异树里排除，不会写进补丁。";
    }
    rows.push('<p class="diff-note">' + escapeHtml(note) + "</p>");
    $("diffPopBody").innerHTML = rows.join("");

    pop.classList.add("show");
    positionPop(pop, anchor);
  }

  /** 浮层贴着触发的那一行显示：下方放不下就翻到上方，左右不越界 */
  function positionPop(pop, anchor) {
    var rect = anchor.getBoundingClientRect();
    var popRect = pop.getBoundingClientRect();
    var left = rect.left;
    if (left + popRect.width > window.innerWidth - 12) { left = window.innerWidth - popRect.width - 12; }
    if (left < 12) { left = 12; }
    var top = rect.bottom + 8;
    if (top + popRect.height > window.innerHeight - 12) {
      top = Math.max(12, rect.top - popRect.height - 8);
    }
    pop.style.left = left + "px";
    pop.style.top = top + "px";
  }

  /** 被忽略文件为什么没进补丁：点清单里的那一行时给完整解释，并说清想要它进补丁怎么操作 */
  function ignoredReasonNote(file) {
    if (file && file.classNoise) {
      return "两版这个 .class 字节不同，但差别只在编译期信息（行号表、常量池顺序、@lombok.Generated 这类），"
        + "反编译出来的字节码、注解、方法签名完全一致，跑起来行为一样，所以按「未变化」处理，不进差异树也不写进补丁。"
        + "如果确实要让新版本这个 class 覆盖旧版本（比如想让异常堆栈里的行号和调试信息跟新包一致），"
        + "去「设置」里关掉「忽略 .class 的编译差异（代码没改、只是重新编译过）」再重新比对，"
        + "它就会作为「修改」出现在差异树里，可以正常排除 / 生成补丁。";
    }
    if (file && file.lineEnding) {
      return "两版这个文件内容完全一样，只有行分隔符不同（CRLF / LF），覆盖不覆盖对运行没有影响，所以按「未变化」处理、不进补丁。"
        + "如果确实要把它写进补丁，去「设置」里关掉「忽略行分隔符差异（CRLF / LF 视为相同）」再重新比对即可。";
    }
    return "两版字节不同但运行时等价，所以按「未变化」处理，不进补丁。";
  }

  function showIgnoredPop(index, anchor) {
    var files = (state.result && state.result.ignoredFiles) || [];
    var file = files[index];
    if (!file) { return; }
    var pop = $("diffPop");
    if (state.popKind === "ignored" && state.popIndex === index && pop.classList.contains("show")) {
      hideDiffPop();
      return;
    }
    state.popKind = "ignored";
    state.popIndex = index;
    $("diffPopBadge").className = "badge EXCLUDED";
    $("diffPopBadge").textContent = "已忽略";
    $("diffPopTitle").textContent = String(file.path || "").split("/").pop();

    var delta = num(file.newSize) - num(file.oldSize);
    var rows = [];
    rows.push(diffRow("路径", file.path));
    rows.push(diffRow("忽略原因", file.reasonText || "运行时等价"));
    rows.push(diffRow("大小", num(file.oldSize) + " B  →  " + num(file.newSize) + " B"
      + "（" + (delta === 0 ? "大小相同" : (delta > 0 ? "+" : "−") + Math.abs(delta) + " B") + "）"));
    rows.push(diffRow("处理方式", "按「未变化」统计：不进差异树，也不写进补丁"));
    rows.push('<p class="diff-note">' + escapeHtml(ignoredReasonNote(file)) + "</p>");
    $("diffPopBody").innerHTML = rows.join("");

    pop.classList.add("show");
    positionPop(pop, anchor);
  }

  function hideDiffPop() {
    var pop = $("diffPop");
    if (pop) { pop.classList.remove("show"); }
    state.popIndex = -1;
    state.popKind = "";
  }

  function setAllCollapsed(collapsed) {
    Array.prototype.forEach.call($("filelist").querySelectorAll(".tree-dir"), function (dir) {
      var children = dir.nextElementSibling;
      dir.classList.toggle("collapsed", collapsed);
      if (children) { children.classList.toggle("collapsed", collapsed); }
      state.collapsed[dir.getAttribute("data-dir")] = collapsed;
    });
  }

  function escapeHtml(text) {
    return String(text).replace(/[&<>"']/g, function (ch) {
      return { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[ch];
    });
  }

  // ---------------- 设置弹框（最大补丁文件数量、文本后缀不走页面设置，只认 application.yml）
  function openSettings() {
    var settings = state.settings || {};
    $("ignoreEol").checked = !!settings.ignoreLineEndings;
    $("eolTip").textContent = "application.yml 默认：" + (settings.defaultIgnoreLineEndings ? "开启" : "关闭")
      + "；开启后只是换了行尾的文本文件不算修改、不会进补丁";
    $("manifestOn").checked = !!settings.manifestEnabled;
    $("manifestTip").textContent = "application.yml 默认：" + (settings.defaultManifestEnabled ? "开启" : "关闭")
      + "；清单里会列出新增 / 修改 / 删除的文件";
    $("ignoreClassNoise").checked = !!settings.ignoreClassCompileNoise;
    $("classNoiseTip").textContent = "application.yml 默认："
      + (settings.defaultIgnoreClassCompileNoise ? "开启" : "关闭")
      + "。开启后：同一份代码只是重新编译了一遍，代码本身没改（行号、调试信息、lambda 顺序这类变了），就不算修改、不会进补丁。"
      + "真的改了代码（多一句逻辑、改一个字符串）照样算修改。";
    $("ignoreConcatNoise").checked = !!settings.ignoreConcatCompileNoise;
    $("concatNoiseTip").textContent = "application.yml 默认："
      + (settings.defaultIgnoreConcatCompileNoise ? "开启" : "关闭")
      + "。开启后：同一句话，旧包编译成「日」+「无数据」两段拼，新包编译成一整段「日无数据」，"
      + "拼出来的文字一模一样，就不算修改；文字本身变了（如「日无数据」改成「日有数据」）照样算修改。"
      + "这一项要先把上面「忽略 .class 的编译差异」打开才生效。";
    renderExcludeExtGroup(settings);
    setPickerModeRadio(settings.pickerMode || "local");
    $("pickerModeTip").textContent = "application.yml 默认：" + (settings.defaultPickerMode === "browser"
      ? "服务器对比" : "本机对比")
      + "；本机对比直接选本机真实路径（不上传、最快）；服务器对比是页面把文件夹 / 压缩包上传到服务器（jar 所在目录下的 uploads）后比对，上传目录启动时会清理超过 24 小时的内容";
    var texts = settings.textExtensions || [];
    $("textExtTip").innerHTML = texts.length
      ? "当前列表来自 application.yml（共 " + texts.length + " 项）：" + escapeHtml(texts.join("、"))
        + "。改 application.yml 的 <code>diff-patch.text-extensions</code> 后重启生效；.class / .jar 等二进制始终逐字节比"
      : "application.yml 里没有配置文本后缀，未列出的文件按内容判断（前 4KB 无 NUL 字节当作文本）";
    renderSettingsFileTip();
    $("settingsErr").className = "err-box";
    $("settingsErr").textContent = "";
    $("settingsModal").className = "modal show";
  }

  function closeSettings() {
    $("settingsModal").className = "modal";
  }

  // 「排除配置文件后缀」勾选组：候选项来自 application.yml 的 diff-patch.config-extensions
  function renderExcludeExtGroup(settings) {
    var group = $("excludeExtGroup");
    if (!group) { return; }
    var candidates = settings.configExtensionCandidates || [];
    var selected = settings.excludedExtensions || [];
    group.innerHTML = "";
    candidates.forEach(function (ext) {
      var checked = selected.indexOf(ext) >= 0 ? " checked" : "";
      group.insertAdjacentHTML("beforeend",
        '<label class="ext-item"><input type="checkbox" value="' + escapeHtml(ext) + '"' + checked + ">."
          + escapeHtml(ext) + "</label>");
    });
    var tip = $("excludeExtTip");
    if (tip) {
      tip.innerHTML = selected.length
        ? "已勾选 <b>" + escapeHtml(selected.map(function (e) { return "." + e; }).join("、")) + "</b>："
          + "这些文件在两版里内容不同，但不会写进补丁，只在清单里单列「已排除」提示，需要你按各环境手工合并。"
        : "默认一个都没勾：所有差异文件都会正常进补丁。"
          + "如果旧包部署环境里 <code>config.properties</code> / <code>redis.properties</code> 这类文件被现场改过（库地址、密码、日志路径），"
          + "建议勾上对应后缀，避免补丁覆盖时把生产配置冲掉。";
    }
  }

  function pickedExcludeExtensions() {
    var group = $("excludeExtGroup");
    if (!group) { return []; }
    return Array.prototype.map.call(group.querySelectorAll('input[type="checkbox"]:checked'),
      function (box) { return box.value; });
  }

  // 设置弹框最下面一行：告诉用户这些配置存在哪个 json 文件里
  function renderSettingsFileTip() {
    var file = (state.settings && state.settings.settingsFile) || "";
    $("settingsFileTip").innerHTML = file
      ? "页面配置保存在 " + "<code>" + escapeHtml(file) + "</code>"
        + "（对比模式、忽略行分隔符、清单、忽略 class 编译差异、拼接写法差异、排除配置文件后缀；最大补丁文件数量与文本后缀只认 application.yml）"
      : "页面配置保存在服务端的 settings.json，路径由 application.yml 的 <code>diff-patch.settings-file</code> 决定";
  }

  // ---------------- 深色 / 浅色主题（存在浏览器本地，下次打开沿用；默认浅色）
  function applyTheme(mode) {
    var dark = mode === "dark";
    document.body.classList.toggle("dark", dark);
    if ($("btnTheme")) {
      $("btnTheme").title = dark ? "切换到浅色模式" : "切换到深色模式";
    }
    try { localStorage.setItem("diff-patch-theme", dark ? "dark" : "light"); } catch (e) { /* 忽略 */ }
  }

  function saveSettings() {
    var btn = $("btnSaveSettings");
    btn.disabled = true;
    fetch("api/settings", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        ignoreLineEndings: $("ignoreEol").checked,
        manifestEnabled: $("manifestOn").checked,
        ignoreClassCompileNoise: $("ignoreClassNoise").checked,
        ignoreConcatCompileNoise: $("ignoreConcatNoise").checked,
        excludedExtensions: pickedExcludeExtensions(),
        pickerMode: getPickerModeRadio()
      })
    }).then(function (r) { return r.json(); }).then(function (res) {
      btn.disabled = false;
      if (!res.ok) {
        $("settingsErr").className = "err-box show";
        $("settingsErr").textContent = res.message || "保存失败";
        return;
      }
      state.settings = state.settings || {};
      state.settings.ignoreLineEndings = res.data.ignoreLineEndings;
      state.settings.manifestEnabled = res.data.manifestEnabled;
      state.settings.ignoreClassCompileNoise = res.data.ignoreClassCompileNoise;
      state.settings.ignoreConcatCompileNoise = res.data.ignoreConcatCompileNoise;
      if (res.data.pickerMode) { state.settings.pickerMode = res.data.pickerMode; }
      if (res.data.excludedExtensions) { state.settings.excludedExtensions = res.data.excludedExtensions; }
      applyPickerMode();
      state.settings.textExtensions = res.data.textExtensions;
      closeSettings();
      toast("设置已保存");
    }).catch(function (e) {
      btn.disabled = false;
      $("settingsErr").className = "err-box show";
      $("settingsErr").textContent = "保存失败：" + e.message;
    });
  }

  // ---------------- 差异详情（超限时的统计弹框）
  function showDiffDetail() {
    var summary = state.limitSummary;
    if (!summary) { toast("没有可展示的差异统计", true); return; }
    $("summarySub").textContent = "本次未生成补丁：需写入补丁的文件 " + num(summary.patchFileCount)
      + " 个（新增 " + num(summary.addedCount) + " + 修改 " + num(summary.modifiedCount)
      + (num(summary.upgradedCount) > 0 ? "，其中 jar 版本升级 " + num(summary.upgradedCount) + " 个" : "")
      + "）";
    var tiles = [
      { k: "新增文件", v: num(summary.addedCount), cls: "add" },
      { k: "修改文件", v: num(summary.modifiedCount), cls: "mod" },
      { k: "其中版本升级", v: num(summary.upgradedCount), cls: "up" },
      { k: "删除文件", v: num(summary.deletedCount), cls: "del" },
      { k: "未变化", v: num(summary.unchangedCount), cls: "" },
      { k: "新版本文件总数", v: num(summary.newFileCount), cls: "" },
      { k: "旧版本文件总数", v: num(summary.oldFileCount), cls: "" }
    ];
    $("summaryStats").innerHTML = tiles.map(function (tile) {
      return '<div class="stat ' + tile.cls + '"><div class="k">' + tile.k + '</div><div class="v">'
        + tile.v + "</div></div>";
    }).join("");
    $("summaryModal").className = "modal show";
  }

  function closeSummary() {
    $("summaryModal").className = "modal";
  }

  // ---------------- 打开目录
  function openTask(target) {    if (!state.taskId) { toast("还没有可打开的补丁", true); return; }
    fetch("api/patch/tasks/" + state.taskId + "/open", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ target: target })
    }).then(function (r) { return r.json(); }).then(function (res) {
      if (!res.ok) { toast(res.message || "打开失败", true); }
    }).catch(function (e) { toast("打开失败：" + e.message, true); });
  }

  // ---------------- 初始化
  function init() {
    $("btnNewDir").onclick = function () { chooseSource("dir", "", "newPath", this, "选择新版本文件夹"); };
    $("btnNewWar").onclick = function () { chooseSource("file", "war,zip,jar", "newPath", this, "选择新版本文件（war / zip / jar）"); };
    $("btnOldDir").onclick = function () { chooseSource("dir", "", "oldPath", this, "选择旧版本文件夹"); };
    $("btnOldWar").onclick = function () { chooseSource("file", "war,zip,jar", "oldPath", this, "选择旧版本文件（war / zip / jar）"); };
    $("btnOutDir").onclick = function () { openPathPicker("dir", "", "outputDir", "选择补丁输出目录"); };
    bindPathPicker();
    bindDropZone($("newPathLine"), "newPath");
    bindDropZone($("oldPathLine"), "oldPath");
    bindWindowDropGuard();
    $("btnGenerate").onclick = compareOnly;
    $("btnMakePatch").onclick = makePatch;
    $("btnResetExclude").onclick = function () {
      if (!state.excluded.length && !state.reIncluded.length) { toast("当前没有排除项"); return; }
      clearExclusions();
      toast("已清空排除项");
    };
    $("btnOpenDir").onclick = function () { openTask("patchDir"); };
    $("btnOpenOut").onclick = function () { openTask("zip"); };
    $("filter").oninput = renderList;
    $("btnExpandAll").onclick = function () { setAllCollapsed(false); };
    $("btnCollapseAll").onclick = function () { setAllCollapsed(true); };
    // 「已忽略」清单展开 / 收起：只切换这一块，不重渲染差异树
    $("btnToggleIgnored").onclick = function () {
      state.ignoredExpanded = !state.ignoredExpanded;
      var box = $("ignoredBox");
      box.className = "ignored-box show" + (state.ignoredExpanded ? " expanded" : "");
      $("btnToggleIgnored").textContent = state.ignoredExpanded ? "收起" : "展开";
    };
    // 「补丁名称 / 输出目录」默认收起：都有默认值，点「展开」才改
    $("btnToggleOpts").onclick = function () { setOptsExpanded(!state.optsExpanded); };
    // 已忽略清单：点任意一行看这条为什么被忽略（浮层贴着这一行显示）
    $("ignoredList").addEventListener("click", function (e) {
      if (!e.target || !e.target.closest) { return; }
      var row = e.target.closest(".ignored-item");
      if (!row) { return; }
      showIgnoredPop(Number(row.getAttribute("data-i")), row);
    });
    // 点击文件行 → 浮出这条差异的详细信息；点击目录行 → 展开 / 收起
    $("filelist").addEventListener("click", function (e) {
      if (!e.target || !e.target.closest) { return; }
      // 「详情」按钮：打开左右对照弹框，不触发下面那条差异浮层
      var detailBtn = e.target.closest(".detail-btn");
      if (detailBtn) {
        e.stopPropagation();
        hideDiffPop();
        var detailIndex = Number(detailBtn.getAttribute("data-i"));
        if (!isNaN(detailIndex) && window.openTextDiff) { window.openTextDiff(detailIndex); }
        return;
      }
      // 「排除 / 恢复」按钮（文件行、目录行都有）：只切换排除状态，不展开目录、不弹差异浮层
      var toggleBtn = e.target.closest(".exclude-btn") || e.target.closest(".restore-btn");
      if (toggleBtn) {
        e.stopPropagation();
        var dirPath = toggleBtn.getAttribute("data-dir");
        if (dirPath !== null) {
          if (toggleBtn.classList.contains("restore-btn")) { restoreDir(dirPath); } else { excludeDir(dirPath); }
          return;
        }
        var toggleIndex = Number(toggleBtn.getAttribute("data-i"));
        var change = state.popItems[toggleIndex];
        if (!change) { return; }
        if (toggleBtn.classList.contains("restore-btn")) { restoreRow(change); } else { excludeRow(change); }
        return;
      }
      var fileRow = e.target.closest(".tree-file");
      if (fileRow) {
        var index = Number(fileRow.getAttribute("data-i"));
        if (!isNaN(index)) { showDiffPop(index, fileRow); }
        return;
      }
      var dir = e.target.closest(".tree-dir");
      if (!dir) { return; }
      var children = dir.nextElementSibling;
      dir.classList.toggle("collapsed");
      if (children && children.classList.contains("tree-children")) {
        children.classList.toggle("collapsed");
      }
      // 记住这次的展开 / 收起，后面点排除、恢复重排列表时照原样还原
      state.collapsed[dir.getAttribute("data-dir")] = dir.classList.contains("collapsed");
    });
    // 点空白、按 Esc、滚动页面都关掉浮层
    document.addEventListener("click", function (e) {
      if (!e.target || !e.target.closest) { return; }
      if (e.target.closest(".diff-pop") || e.target.closest(".tree-file") || e.target.closest(".ignored-item")) { return; }
      hideDiffPop();
    });
    document.addEventListener("keydown", function (e) {
      if (e.key === "Escape") { hideDiffPop(); }
    });
    window.addEventListener("scroll", hideDiffPop, true);
    $("diffPopClose").onclick = hideDiffPop;
    $("oldPath").oninput = updateNamePlaceholder;
    updateNamePlaceholder();

    $("btnSettings").onclick = openSettings;
    $("btnTheme").title = document.body.classList.contains("dark") ? "切换到浅色模式" : "切换到深色模式";
    $("btnTheme").onclick = function () {
      applyTheme(document.body.classList.contains("dark") ? "light" : "dark");
    };
    $("btnDiffDetail").onclick = showDiffDetail;
    $("btnCloseSummary").onclick = closeSummary;
    $("btnCloseSummary2").onclick = closeSummary;
    $("summaryModal").onclick = function (e) {
      if (e.target === this) { closeSummary(); }
    };
    $("newPath").oninput = updateOutputDefault;
    $("outputDir").oninput = function () { state.outputTouched = true; updateOptsSummary(); };
    $("patchName").oninput = updateOptsSummary;
    $("btnCloseSettings").onclick = closeSettings;
    $("btnCancelSettings").onclick = closeSettings;
    $("btnSaveSettings").onclick = saveSettings;
    // 设置弹框只允许用 × / 取消 / 保存关闭，点旁边空白不关，避免误操作丢配置
    $("settingsModal").onclick = function (e) {
      if (e.target === this) { e.stopPropagation(); }
    };
    document.addEventListener("keydown", function (e) {
      if (e.key === "Escape") { closeSettings(); closeSummary(); }
    });

    Array.prototype.forEach.call(document.querySelectorAll(".tab"), function (tab) {
      tab.onclick = function () {
        Array.prototype.forEach.call(document.querySelectorAll(".tab"), function (t) {
          t.className = "tab";
        });
        tab.className = "tab active";
        state.tab = tab.getAttribute("data-tab");
        renderList();
      };
    });

    fetch("api/patch/env").then(function (r) { return r.json(); }).then(function (res) {
      if (!res.ok) { return; }
      state.env = res.data || {};
      state.pickerUnavailable = state.env.pickerAvailable === false;
      if (state.pickerUnavailable && !isBrowserMode()) {
        ["btnNewDir", "btnNewWar", "btnOldDir", "btnOldWar", "btnOutDir"].forEach(function (id) {
          $(id).disabled = true;
        });
        toast("当前环境不允许浏览本机目录（diff-patch.picker-enabled=false），请直接填写路径，或在设置里切成「服务器对比」", true);
      }
      applyPickerMode();
    }).catch(function () { /* 忽略 */ });

    fetch("api/settings").then(function (r) { return r.json(); }).then(function (res) {
      if (res && res.ok) { state.settings = res.data; }
      renderSettingsFileTip();
      applyPickerMode();
    }).catch(function () { /* 忽略 */ });
  }

  init();

  // 给 compare.js（单个文本文件的左右对照）用的最小接口
  window.DP = {
    getChange: function (index) { return state.popItems[index] || null; },
    getTaskId: function () { return state.taskId; }
  };
})();