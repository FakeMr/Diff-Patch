// 主题选择存在浏览器本地，下次打开沿用；默认浅色。放在这里是为了避免先白后黑闪一下
  (function () {
    try {
      if (localStorage.getItem("diff-patch-theme") === "dark") {
        document.body.className = "dark";
      }
    } catch (e) { /* 浏览器禁用了本地存储就用默认浅色 */ }
  })();