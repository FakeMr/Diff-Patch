# Diff Patch · 补丁生成工具

用于 Java Web 工程发版：比对新版本 / 旧版本（文件夹或 war 包），按原目录结构把**新增和修改的文件**提取成一个补丁包，
直接覆盖到旧版本部署目录即可发布，不用再一个个找改动过的 class / 配置文件。
先点「文件差异」可以只看差异、在差异树上逐个文件或整个目录排除，确认后再点「生成补丁」落盘；
生成后还可以点右上角「发布补丁」，按补丁里的清单校验通过后直接覆盖到目标部署目录，并列出替换 / 新增 / 删除的文件。

> **Diff Patch** 源码放在 GitHub 上：[FakeMr/Diff-Patch](https://github.com/FakeMr/Diff-Patch)（许可证见 [LICENSE](LICENSE)）。生成的补丁包请先在测试环境验证后再用，作者不承担任何责任。严禁将本工具用于任何违法行为。

![页面预览](docs/preview.png)

## 许可协议 / License

本项目采用 **[MIT License](https://opensource.org/licenses/MIT)**，全文见仓库根目录 [LICENSE](LICENSE)。
这是 OSI 认可的开源许可，**允许商业使用**，只需在分发时保留版权声明与许可声明。

- **可以自由做**：商用（公司内部生产使用、集成进商业产品、收费交付项目、对外提供托管或 SaaS 服务）、修改、再分发、私有化改造，均无需申请、无需付费、无需作者授权。
- **唯一要求**：再分发（含修改后的版本、打包进产品的二进制）时保留原始版权声明和 MIT 许可声明。
- **免责**：软件按「现状」提供，不附带任何担保；生成的补丁包请先在测试环境验证后再发布，作者不承担由此产生的任何责任。

This project is licensed under the **[MIT License](https://opensource.org/licenses/MIT)** — an OSI-approved open source license that **permits commercial use**.
You may use, copy, modify, merge, publish, distribute, sublicense and sell copies of the software, including in commercial products and paid deliverables,
without asking for permission or paying a fee. The only requirement is that the copyright notice and this permission notice are retained in all copies
or substantial portions of the software. The software is provided **"as is", without warranty of any kind**; verify generated patches in a test
environment before release.

## 环境与打包

| 项目 | 版本 |
| --- | --- |
| JDK | 1.8 |
| Spring Boot | 2.7.17（内嵌 Tomcat 9） |
| 构建 | Maven 3.9（自带 mvnw，本机不必装 Maven） |
| 产物 | 可执行 fat jar |

```powershell
.\mvnw.cmd clean package -DskipTests     # 打包
java -jar target\diff-patch.jar          # 启动，浏览器打开 http://localhost:8080/diff-patch/
```

启动后访问 `http://localhost:8080/diff-patch/` 即为工具页面（`src/main/resources/static/index.html`，
样式在 `static/css/app.css`，脚本在 `static/js/` 下）。
`/diff-patch` 来自 `server.servlet.context-path`，端口和 context-path 都可以在 `application.yml` 或启动参数里改；
页面里的接口调用都是相对路径，改 context-path 后页面照常可用。IDEA 里开发可直接运行 `DevLauncher`，启动后会自动打开浏览器。

## 使用流程

1. **新版本**：点「选择文件夹」选已部署目录 / 解压后的工程，或点「选择文件」直接选 `*.war` / `*.zip` / `*.jar`；
   弹出的目录浏览框**默认打开桌面**，左边是快捷位置（桌面 / 下载 / 文档 / 用户目录 / 工具所在目录）和磁盘根，
   双击文件夹进入、点「↑」回上一级，选文件时只列 `war / zip / jar`，也可以直接在底部输入或粘贴完整路径。
   不想点按钮时，也可以**从资源管理器把文件夹 / war / zip / jar 直接拖到地址框里松手**：
   拖的过程中地址框会虚线高亮、页面中间出现「松手即可填入来源路径」的提示层；松手后浏览器能给完整路径就直接填，
   拿不到完整路径时会把拖进来的内容存到本机 `uploads`（只是本机复制，不联网），再把那个路径填进去。
2. **旧版本**：同上。
3. 点「**文件差异**」：只做对比，**不生成任何文件**（不建目录、不写文件、不压 zip），完成后按目录树列出新增 / 修改 / 版本变化 / 已删除清单。
4. 在差异树里**按需排除**：每个文件、每个目录右边都有「排除」，排掉的不会写进补丁（目录是整目录排除，含子目录）；
   排错了点「恢复」就加回去，也可以点「清空排除」一次性还原。统计卡、「会写入补丁 N 个文件」会跟着实时变。
5. 确认后填**输出目录**（留空默认与新版本同目录）和**补丁名称**
   （留空即 `旧版本名称-patch`，文件夹取目录名，war / zip / jar 取去掉后缀的文件名，例如 `order-webapp` → `order-webapp-patch`），
   这两项都有默认值，所以默认收成一行，直接把这次会用到的**名称和目录写在这一行上**（改过的会标「自定义」），
   要改点右边的「展开」，改完再点「收起」。
   再点「**生成补丁**」，这时才扫排除结果、写补丁目录、压 zip，进度显示（扫描 → 比对 → 写入 → 压缩）。
   进度是**页面中央的悬浮卡片 + 半透明遮罩**，跑的时候挡住页面防误操作，结束（成功 / 失败 / 查询异常）后自动收起，
   成功时先把转圈变绿、停在 100% 约 0.7 秒再消失：

   ![进度悬浮层（带遮罩，跑完自动收起）](docs/progress.png)

6. 生成完成后，「生成补丁」按钮下面出现「**下载补丁文件**」（实心蓝的那个，左边带下载图标），点它拿到 zip；
   旁边还有「打开补丁目录 / 打开输出目录」。生成后又改了排除项的，这个按钮会先变灰并提示重新生成，避免下到旧包。
   不想手工拷文件的话，点右上角「**发布补丁**」（会把刚生成的 zip 路径带过去）直接发布到部署目录，见下面「[补丁发布](#补丁发布校验清单后覆盖到部署目录)」一节。

> 「文件差异」和「生成补丁」是两步：先看差异、想清楚哪些不该进补丁（现场改过的配置、临时文件、还没准备好发布的模块），
> 排完再生成。想直接一把出补丁也行 —— 「生成补丁」本身就会先比对再落盘，等价于「不排除、全部写入」。

> 两边**可以是不同形式**：文件夹对 war 包、zip 对文件夹、zip 对 war 都行，压缩包统一先解压成目录再比。
> 唯一的硬性检查是**第一层结构**：两边第一层目录 / 文件一个都对不上时（最常见是文件夹多选了一层目录），
> 提交就会直接终止并说明原因，不会生成任何文件：

![来源检查提示](docs/source-check.png)

产物：

```
<输出目录>
├── order-webapp-patch-<时间戳>\     # 默认命名：旧版本名称-patch；只含新增和修改的文件
│   ├── patch-manifest.txt     # 补丁清单（含删除文件提示）
│   └── WEB-INF/classes/...
└── order-webapp-patch-<时间戳>.zip  # 与目录内容相同的压缩包，可直接下载分发
```

发布方式：页面右上角「发布补丁」进入发布页，选本工具生成的补丁 zip / war / jar 包和目标部署目录，先按 `patch-manifest.txt` 校验，一致后才覆盖发布；不一致会中止并列出差异，不动目标目录。校验时会顺带比对目标目录现状：若补丁内容与目标已完全一致（新增文件已在、修改文件内容一致、版本变化旧 jar 已清、删除项已不存在），提示「无需发布补丁，程序已是最新的」，发布按钮保持置灰、不重复部署；发布完成后提示「补丁发布成功」，并分「替换 / 新增 / 删除」三组列出本次改动的文件。

> 说明：war / zip / jar 比对的是**解压后的内部结构**，因此补丁内路径形如 `WEB-INF/classes/…`、`WEB-INF/lib/…`。
> 两种来源可以任意组合（文件夹 / war / zip / jar 混着比也行），压缩包会先解压再比对；
> 只有两边第一层目录 / 文件完全不相同时才会被拒绝，并给出两边第一层都列了什么的提示。

## 补丁发布（校验清单后覆盖到部署目录）

生成完补丁不用再手工拷贝：点右上角「**发布补丁**」进发布页（`publish.html`）。
生成过补丁后点这个按钮，会带上刚生成的 zip 路径，发布页自动填好补丁文件。

1. **补丁文件**：选本工具生成的补丁 zip / war / jar 包（也可以直接选补丁目录）。
   包外面多套一层文件夹也没关系，会自动进到有 `patch-manifest.txt` 的那一层。
2. **程序路径（部署目录）**：选要发布的旧版本部署目录，例如 `D:\deploy\current\webapp`、解压后的 war 目录。
3. 点「**校验补丁**」：拿清单和补丁包双向核对，任何一条不通过都会**中止发布、不动目标目录**，并分组列出明细：
   - 清单里有、补丁包里找不到的文件；
   - 补丁包里有、清单里没列的文件；
   - 清单记录的大小与补丁包实际大小不一致；
   - 清单里的路径不合法（绝对路径、`..` 想跳出目标目录）。

   校验同时会看目标目录现状：新增 / 修改的文件已在且内容一致（按 SHA-256 比）、版本变化的新 jar 已落地且旧 jar 已清理、删除项已不存在 —— 都满足就直接提示「**无需发布补丁，程序已是最新的**」，发布按钮保持置灰，不会重复部署。
4. 校验通过后「**发布补丁**」才解锁；点它弹一次确认框（写明替换 / 新增 / 删除多少个文件、发到哪个目录），确认后才开始覆盖。
5. 发布完成分「**替换 / 新增 / 删除**」三个页签列出这次动过的文件，另有「原本已不存在」统计（清单要求删、目标里本来就没有的）；
   删掉文件后目标目录里变空的子目录会一并清理，目标根目录保留。

校验通过（清单与补丁包一致，下面逐条列出待写入 / 需删除的文件）：

![补丁发布：校验通过](docs/publish-validate.png)

发布完成（替换 / 新增 / 删除分组，版本变化的新 jar 落地并注明旧 jar 已删除）：

![补丁发布：发布结果](docs/publish-result.png)

> 发布完全依赖补丁里的 `patch-manifest.txt`：设置里「生成 patch-manifest.txt 清单」关掉的话补丁里没有清单，
> 发布页会拒绝发布并提示用本工具重新生成（这一项默认是开着的）。
> 版本变化（jar 升级 / 降级）按「替换」处理：新 jar 复制过去，清单里记的旧 jar 同时从目标目录删掉。

## 只做文件差异 + 在差异树上排除（不生成文件的预览）

「文件差异」只比对、不落盘：不建补丁目录、不写文件、不压 zip，结果卡里「下载补丁文件 / 补丁目录 / 补丁压缩包」这几块直接不出现，
取而代之的是「按当前的排除结果生成补丁」操作区。此时可以慢慢看差异：

- **单个文件排除**：文件行右边的「排除」，这一条就不写进补丁；
- **整个目录排除**：目录行右边的「排除」，该目录（含所有子目录）里的差异**全部**不写进补丁，目录名后面会标「（整目录已排除）」；
  之前在这个目录里单独放回过的文件也会一起排掉（以目录这一下为准）；
- **整个目录恢复**：被排掉的目录行变成「恢复」，点一下把目录下**所有**文件一起带回来 —— 之前单独排除的文件、被「排除配置文件后缀」自动排掉的配置文件都带回来；
- **只放回目录里的某一个文件**：目录整片排掉后，单个文件行右边也是「恢复」，点它只把这一条捞回来
  （这种「目录排除 + 单文件放回」的组合，生成时按「单文件优先」处理）；
- **清空排除**：一键把这次的所有排除项清掉，回到「全部写入」；
- 统计卡里的「已排除手动」、以及按钮旁边的「会写入补丁 N 个文件」，都按当前排除结果实时重算；
  被排掉的行是灰底 + 「已手动排除」小标签，点开浮层能看到「排除状态」，不会和「按后缀自动排除」的灰标签混淆。
- 排除只影响**这次生成**：不发请求、不改设置，关掉页面就没了；点「生成补丁」时才把这份排除清单随请求发给服务端
  （`excludedPaths` / `includedPaths`），服务端照常比对、照常统计，只是不把这些文件拷进补丁目录，
  清单里单列一段「已排除（手动排除，未放入补丁）」。
- **被「排除配置文件后缀」自动排掉的文件也能放回**：这类行右边同样有「恢复」，点一下显示「已放回」，
  这一次就会跟着补丁发布（只影响本次，设置里勾的排除项不动）；放回后还可以点「排除」再排掉。
- 已经生成过补丁、又在树上改了排除项，手里的 zip 就过期了：下载按钮会变灰成「重新生成后可下载」，
  旁边提示「排除结果已改，点上面的「重新生成补丁」后再下载」，重新生成后恢复正常。

![差异预览态：可以先排除再生成补丁](docs/file-diff-mode.png)

## 设置（右上角）

页面右上角的「设置」按钮打开弹框，里面 6 项都可以直接改（保存后即时生效，重启后仍然生效）；
最后还有一个只读展示的「视为文本的文件后缀」清单，值只认 `application.yml`，页面上改不了。
**这 6 项的默认值全部来自 `application.yml`**，代码里没有写死任何默认值；弹框里每项下面都会用小字标出配置文件里的默认值：

- **对比模式**（设置里的第一项，两个卡片式单选框，对应 `diff-patch.picker-mode`，默认值取自配置）：见下方「两种对比模式」。
  默认 `local`（本机对比），运行中也能随时切换；`browser`（服务器对比）下页面的来源按钮会变成「上传文件夹 / 上传文件」。
- **忽略行分隔符差异**（开关，对应 `diff-patch.ignore-line-endings`，默认值取自配置）：开了以后只是换了行尾的文本文件不算修改。
- **生成 patch-manifest.txt 清单**（开关，对应 `diff-patch.manifest-enabled`，默认值取自配置）：关掉后补丁目录里只有文件、没有清单。
- **忽略 .class 的编译差异**（开关，对应 `diff-patch.ignore-class-compile-noise`，默认关闭）：
  开着时，同一份代码只是重新编译了一遍（行号、调试信息、`@lombok.Generated`、常量池顺序、lambda 序号这类变了、代码没改）不算修改；
  真的改了代码（指令、字符串等常量、`@Autowired` 这类反射可见注解、参数名）依旧算修改。详见下方「class 编译差异」。
- **忽略 .class 里字符串拼接的写法差异**（开关，对应 `diff-patch.ignore-concat-compile-noise`，**默认开启**）：
  在上一个开关打开的前提下再加一层。同一句话，旧包编译成 `「日」+「无数据」` 两段拼、新包编译成一整段 `「日无数据」`，
  拼出来的文字一模一样，这种 .class 也算没变；文字本身变了（`日无数据` → `日有数据`）依旧算修改。
- **排除配置文件后缀**（勾选组，候选项来自 `diff-patch.config-extensions`，默认勾选来自 `diff-patch.exclude-config-extensions`，默认一个都不勾）：
  勾上的后缀（`.properties` / `.yml` / `.yaml` / `.conf` / `.ini` / `.cfg`）在两版里内容不同时，
  **照常比对、照常出现在差异树里，但不会写进补丁**，差异树上标成「已排除」（灰标签），清单里单列一段提示。
  原因很实际：`config.properties` / `redis.properties` 这类文件在部署环境里常被现场改过（库地址、密码、日志路径），
  补丁直接覆盖会把生产配置冲掉。真需要它跟着发布，就在设置里取消勾选，或者下次在差异树上点那条的「恢复」（只这一次带上）。
- **视为文本的文件后缀**：弹框里只**只读展示**当前列表，值只认 `application.yml` 的 `diff-patch.text-extensions`（共 56 项），
  页面上不提供修改入口，改 yml 后重启生效；`.class / .jar` 等二进制后缀始终逐字节比。
- 页面保存过的值优先于 `application.yml` 里的默认值，统一持久化在 `~/diff-patch/settings.json`
  （可用 `diff-patch.settings-file` 改路径）；**弹框最下面一行会把这份 json 的实际路径显示出来**，方便备份或手动清理。
- **最大补丁文件数量、视为文本的后缀不在设置弹框里改**，只认 `application.yml`（`diff-patch.default-max-patch-files` 默认 100、
  `diff-patch.text-extensions`），改完重启生效。
  本次要写入补丁的文件数（新增 + 修改，已扣掉排除的）超过该值时**不再生成补丁**，任务以失败结束并提示：
  `本次差异文件 N 个，超过最大补丁文件数量 M 个。如果补丁文件太多建议升级版本，或联系项目作者郏高阳。`
  「文件差异」这一步**不拦超限**（先让你看到全部差异，再自己排除），只有真点「生成补丁」时才拦。
- 页面上的所有提示（保存成功、参数校验、格式不符等）都显示在**页面顶部居中**，不再出现在屏幕底部。
- **弹框点旁边的空白不会关闭**，只能用「×」「取消」「保存」关，避免手一抖点偏丢掉已改的配置。
- 版权说明只出现在**页面最下面一行小字**（设置弹框里不再放这段提示），GitHub 地址是可直接点的链接：
  `Diff Patch 源码放在 GitHub 上：https://github.com/FakeMr/Diff-Patch 。生成的补丁包请先在测试环境验证后再用，作者不承担任何责任。严禁将本工具用于任何违法行为。`
- **全局字体统一成微软雅黑**：`app.css` 里 `--font: "Microsoft YaHei", "微软雅黑", …`，正文、标题、按钮、输入框、代码片段、差异浮层、明细树都用这一套，
  不在局部换成系统默认字体；机器上没有雅黑时按后面几个备选（`PingFang SC`、`Segoe UI`、`sans-serif`）依次退。

## 深色 / 浅色模式

设置按钮左边有一个圆形图标按钮（浅色时显示月亮、深色时显示太阳），点一下就在深色和浅色之间切换。
默认浅色；**选择记在浏览器本地（localStorage 的 `diff-patch-theme`），下次打开还是上次的模式**，不需要额外配置。
整套配色都走 CSS 变量 + `body.dark` 覆盖，卡片、输入框、按钮、表格、树形明细、弹框、提示条都会一起变，不会出现半白半黑。
滚动条也统一收窄成 8px 圆角细条（`app.css` 末尾一段全局 `::-webkit-scrollbar` + `scrollbar-width: thin`，深色下换成暗色滑块），
滚动条不再占掉一大截宽度，深色下也不会突兀地出现一条亮色槽。

浅色（默认）：

![浅色模式](docs/preview.png)

深色：

![深色模式](docs/dark-mode.png)

![设置弹框](docs/settings.png)

页面底部的小字（同样文案）：

![页面底部版权说明](docs/footer.png)

## 两种对比模式（双入口）

工具跑在自己电脑上、和部署在没有桌面的服务器上，拿路径的办法不一样，所以做了两个入口，在**设置 → 对比模式**切换：

| 模式 | 值 | 怎么选来源 | 适用场景 |
| --- | --- | --- | --- |
| 本机对比（默认） | `local` | 点「选择文件夹 / 选择文件」→ 页面里弹出目录浏览框（默认打开桌面）→ 直接拿到真实路径，**文件不上传** | 工具跑在自己电脑上，最省事最快 |
| 服务器对比 | `browser` | 点「上传文件夹 / 上传文件」→ 浏览器选目录或压缩包 → 上传到服务器再比对 | 部署在远端服务器 / 无桌面环境时 |

页面顶部「1. 选择要比对的两个版本」下面会直接写出**当前对比模式**并附一句说明，例如
`当前对比模式：本机对比 —— 直接选本机真实路径，不上传文件（工具跑在自己电脑上时最快）；可在设置里切换`，
切到服务器对比后这行会同步变成服务器对比的说明，不用再去设置里找。

两种模式都支持**把文件夹 / 压缩包从资源管理器直接拖到来源地址框**：拖到框上会虚线高亮，页面中间弹一层
「松手即可填入来源路径」的提示。浏览器（Chromium 内核）出于安全通常不把拖入内容的绝对路径给页面，
这种情况工具会把拖进来的内容落到本机 `uploads` 目录（服务就在自己电脑上，等于本地复制一份，不走外网），
再把那份路径填进来源框；能拿到完整路径的浏览器（部分内核给了 `File.path` 或 `file:///` 文本）则直接填原路径、不做复制。

`browser`（服务器对比）模式下的差异：

- 上传的文件落在 **jar 包所在目录下的 `uploads`**（`java -jar D:\app\diff-patch.jar` 就是 `D:\app\uploads`，
  可用 `diff-patch.upload-dir` 改根目录），按 `<时间戳-uuid>` 分子目录存放，启动时自动清理超过 24 小时的旧目录；
  文件夹上传会按浏览器的相对路径原样还原目录结构。
- 上传时按钮上会显示百分比进度；单个压缩包一次只能传一个。
- 「补丁输出目录」按钮会被禁用（浏览器给不了服务器目录）：留空则由服务端把补丁生成在新版本来源所在目录
  （也就是服务器上的 uploads 里），也可以手填一个服务器上的绝对路径。
- 上传体积上限来自 `spring.servlet.multipart`（默认单文件 4096MB、单请求 8192MB），体积越大耗时越长，按钮上的进度条会实时显示百分比。

> `diff-patch.picker-enabled: false`（不想让页面浏览本机目录时）打开选择框会提示直接手填路径，或切到服务器对比。

服务器对比模式下的界面（来源按钮变成「上传文件夹 / 上传文件」，其余流程一致）：

![服务器对比模式](docs/browser-mode.png)

### 超过上限时的「差异详情」

差异文件数超过上限时，生成会停止且**不会写任何文件**，同时在提示下面出现一个「差异详情」按钮。
点开只做统计展示，不生成补丁：本次需写入补丁的文件数（新增 + 修改）、新增 / 修改 / 删除 / 未变化各多少、
新旧两版文件总数各多少。

![差异详情弹框](docs/summary-detail.png)

## 比对规则

- 以「新版本」为基准遍历文件，相对路径相同且内容一致视为未变化（先比大小，再流式逐字节比，不做全量哈希）。
- **行分隔符不算修改**：文本文件（后缀列表**完整写在 `application.yml` 的 `diff-patch.text-extensions` 里，共 56 项**：
  `html/htm/xhtml/shtml/css/less/scss/js/jsx/ts/tsx/vue/json/map/jsp/jspx/jspf/tag/xml/xsd/dtd/tld/properties/setting/settings/prop/props/preset/env/yml/yaml/txt/md/sql/tpl/tmpl/ftl/vm/java/groovy/csv/ini/conf/cfg/bat/cmd/sh/bash/php/asp/aspx/cshtml/svg/log/inc/dwt`）
  在大小不同时会「忽略 CR 字节」再比一次，只有 CRLF ↔ LF ↔ CR 不同的文件
  视为未变化、**不会进补丁**；未知后缀的文件按内容判断（≤4MB 且两边前 4KB 没有 NUL 字节就当文本），
  而 `.class` / `.jar` / `.dat` / `.bin` / 图片 / 字体等明确二进制后缀始终逐字节比，不会被行尾归一化放过。
  本次忽略了多少个会显示在结果行（「仅行分隔符不同已忽略：N 个」）和 `patch-manifest.txt` 里；这些文件按「未变化」统计。
  不想要这个行为就把 `diff-patch.ignore-line-endings` 设为 `false`。
- 新版本有、旧版本没有 → 新增；两版都有但内容不同 → 修改；旧版本有、新版本没有 → 删除（**只记清单，不进补丁**）。
- 同一目录下同一个 artifact 的旧 jar 换成另一个版本（如 `demo-core-1.0.0.jar` → `demo-core-1.2.0.jar`）→ **版本变化**，
  计入「修改」，补丁里放新 jar，不算新增也不算删除；同时标出方向（**升级 / 降级**，版本号变小也是降级，照样只记一次修改）。
- 后缀在「排除配置文件后缀」里、且内容确实变了的文件 → **已排除**：不给补丁、不计入新增 / 修改，
  统计里单列「已排除配置」，差异树上仍能看到并点开看内容（详见下方「排除配置文件后缀」）。
- 字节不同但**运行时等价**的文件（`.class` 只差调试信息 / 常量池顺序，文本只差行分隔符）→ 按「未变化」算、不进补丁，
  也不算进差异树；为了能核对「为什么少了个文件」，结果区会列出「已忽略 N 个文件」的逐条清单（路径 + 原因 + 新旧大小）。

### jar 包版本变化的识别（升级 / 降级）

打包发版最常见的变化就是 `WEB-INF/lib` 下一批 jar 换了版本号（`spring-core-4.3.29.RELEASE.jar` → `spring-core-5.3.39.jar`）。
如果只按路径比，这种变化会被拆成「旧 jar 删除 + 新 jar 新增」，清单看着像整个依赖树都换了。现在的处理是：

- **判定条件**：同一目录 + 同一 artifact 基名 + 同一分类器，只有版本段不同。版本段从「最后一个以数字开头的 `-` 分段」开始算，
  所以 `spring-expression-4.3.29.RELEASE`（版本 `4.3.29.RELEASE`）、`bcprov-jdk15on-1.69`（版本 `1.69`）都能正确切开。
- **分类结果**：命中就记成 `版本变化（UPGRADED）`，统计上进「修改文件」，另外单列「其中版本变化」；
  补丁里放的是**新版本 jar**，旧 jar 不会进补丁。
- **方向**：把旧 jar 和新 jar 的版本号按分段比大小（数字段按数值、字母段忽略大小写），
  得到 `升级` / `降级` / `版本号未变`。新包里版本号反而变小（比如 `1.3.7` → `1.3.6`）也算一次修改，但方向写「降级」，
  统计行是 `其中版本变化: 1 个（升级 0 / 降级 1）`，不会让人误以为每次都是升版本。
- `sources` / `javadoc` / `tests` / `test-sources` 分类器不跟主包配对，避免把 `xxx-1.0-sources.jar` 当成 `xxx-1.0.jar` 的升级。
- artifact 名不同（`bcprov-jdk15on-1.69` vs `bcprov-jdk15to18-1.87`）不配对，仍按新增 + 删除处理。

用 `tools\build-demo.ps1` 生成的两个演示包（`demo-data\demo-app-v1.war` → `demo-app-v2.war`）实测：`WEB-INF/lib/demo-core-1.0.0.jar`
换成了 `demo-core-1.2.0.jar`，被识别成 **版本变化**（差异树上是紫色标签，行尾直接注明「1.0.0 → 1.2.0 升级」和「原 demo-core-1.0.0.jar」），
统计上进「修改」，同时单列「其中版本变化: 1 个（升级 1 / 降级 0）」；补丁里只放新 jar，旧 jar 不进补丁。
`patch-manifest.txt` 里写作：

```text
[版本变化] WEB-INF/lib/demo-core-1.2.0.jar  (959 bytes)  ← WEB-INF/lib/demo-core-1.0.0.jar (957 bytes)  （1.0.0 → 1.2.0，升级）
```

### 点单个文件看差异详情

在「差异明细」里点任意一个文件行，会贴着这一行浮出一张小卡片，给出这条差异的细节：

- 类型（新增 / 修改 / 版本变化 / 已排除 / 删除）与完整路径；版本变化的还会多出「文件名」「版本号」「方向」和「旧路径」几行；
- **新旧大小对比**，例如 `656 KB → 194 KB（-462 KB，-70.4%）`；
- **新旧 SHA-256 哈希**，以及「哈希是否相同」；
- 「已排除」的会多出一行「原类型」和一句说明（命中哪个排除后缀、因此没进补丁）。

浮层超出窗口时会翻到另一侧；再点同一个文件、点旁边空白、按 Esc 或滚动列表都会收起。

![点文件弹出的差异详情](docs/file-diff-pop.png)

勾了「排除配置文件后缀」后，被排除的文件在浮层里会写清楚原类型与原因 —— 内容变了，但这次发布不会带它：

![已排除的配置文件](docs/config-exclude.png)

深色模式下同样是深色卡片：

![深色模式下的差异详情](docs/file-diff-pop-dark.png)

### 文本文件的内容对照（「详情」按钮）

**新增**和**修改**的文本文件（后缀在设置里的「视为文本的后缀」列表内）会在差异树那一行多出一个「详情」按钮，
点开后**弹出一个大框**（不是新标签页）：

- **修改**的文件：左边旧版本、右边新版本，各自带行号，差异一眼可见；
  - 删除行：旧侧红底；新增行：新侧绿底；修改行：两侧黄底，行内再把变动的片段单独标出来（旧内容标红、新内容标绿）；
  - 顶部给出逐行统计（新增 / 删除 / 修改多少行）和两边的行数与体积；
  - 「仅显示差异（上下 3 行）」开关：大文件（> 2000 行）默认打开，只留差异附近的内容，中间相同部分折叠成一条「省略 N 行」；
  - 「上一个差异 / 下一个差异」按钮（也可按 `n` / `p`）跳转到下一处改动，当前行高亮；
- **新增**的文件：旧版本里没有它，弹框自动切成**单栏**，只显示新版本那一侧、整篇都是绿底，
  「仅显示差异」自动禁用（每行都是新增，没有可折叠的相同内容）；顶部写明「新增文件：N 行全文」；
- 行高恒定：**长行不折行**，超出列宽用横向滚动看（每列各滚各的），所以左右每一行永远等高、简单对齐；
  纵向滚动左右双向同步，行号列固定在左侧不跟着横滚跑掉；
- 按 `×` 或 Esc 关闭，点弹框外的空白不会误关（和设置弹框一致）。

![文本文件左右对照](docs/text-diff-light.png)

新增的文件点「详情」是单栏预览：

![新增文件的内容预览](docs/added-file-diff.png)

深色模式：

![深色模式下的左右对照](docs/text-diff-dark.png)

实现上有几个取舍：

- **比对阶段不碰这些文件**，只在点击「详情」时才去要这一个文件的正文 —— 生成补丁的速度和内存不受影响；
- 任务结束会清理解压出来的临时目录，所以「详情」是回到**原始来源**随机读单个文件（war / zip / jar 直接按中央目录定位条目读，不整体解压），
  不会在磁盘上多留一份副本。来源文件被移走（或服务器模式上传目录超过 24 小时被清理）时会明确提示读不到。
- 单侧超过 2 MB 或 30000 行不做可视化对照；差异块大到 LCS 算不动时，退化成「整块替换」展示（红=旧、绿=新）并在底部说明。

### 排除配置文件后缀（勾上的不放进补丁）

`config.properties` / `config-ds.properties` / `redis.properties` 这类文件，在两版里内容基本都会变（库地址、密码、日志路径、
连接池大小），但它们**通常不能跟着补丁一起覆盖** —— 部署环境里的这些值往往是现场调过的，覆盖过去就把生产配置冲了。

设置里的「排除配置文件后缀」是一个勾选组，候选项来自 `diff-patch.config-extensions`，默认列了 6 个：
`.properties` / `.yml` / `.yaml` / `.conf` / `.ini` / `.cfg`（`.toml`、`.env` 这两个不常见的已去掉，需要的话按下面加回去）。

- 勾上 `.properties` 后，凡是后缀命中的文件**照常比对**（不跳过、不改统计口径），只是命中差异时归为「已排除」：
  - 差异树上是一条灰标签「已排除」，点浮层能看到原类型、大小变化、两版哈希，以及为什么没进补丁；
  - 它**不计入**新增 / 修改（所以不会占「最大补丁文件数量」的名额），补丁目录里没有它；
  - 统计区多出一格「已排除配置」，结果行写「已排除配置文件：N 个（没放进补丁）」；
  - `patch-manifest.txt` 里单列一段，方便发布时逐个环境手工合并：

    ```text
    == 已排除（按后缀跳过，未放入补丁，需人工合并） ==
    [已排除] WEB-INF/classes/config.properties  (758 bytes)  两版内容不同，后缀 .properties
    ```

- **内容没变的文件不受影响**：还是按「未变化」算，不会因为后缀被排除就凭空出现在「已排除」里；
- 旧版本有、新版本已删除的这类文件，也归到「已排除」而不是「删除」，避免误导成要去清理现场配置；
- 单个文件这次要跟着发布：差异树上点它的「恢复」（行上显示「已放回」），本次就写进补丁、计入新增 / 修改，
  「已排除配置」的数字同步减 1；点它所在目录的「恢复」也一样，会把这个目录里被后缀排掉的配置文件一并带回来。
  设置里的勾选不变，下次生成还是按设置排除；
- 默认一个都不勾：不配置就等于没有这个行为，和以前完全一致。

> 想增删候选后缀就改 `application.yml` 的 `diff-patch.config-extensions`（重启生效）；想让某几个默认就勾上，
> 改 `diff-patch.exclude-config-extensions`。真要某个配置文件跟着发布，差异树上点「恢复」即可（只影响这一次），
> 或者去设置里取消勾选。

### class 编译差异（`ignore-class-compile-noise`）

`@lombok.Generated`、行号表这类东西会随编译环境变化，重新编译后字节不同但运行行为一模一样。
打开这个开关后，`.class` 会先按结构规范化再比一次，只有「不影响运行」的差异就按**未变化**处理、不进补丁：

| 会被忽略（不影响运行） | 会照样判定修改（影响运行） |
| --- | --- |
| `LineNumberTable` 行号、`SourceFile` / `SourceDebugExtension` | 任何字节码指令与操作数 |
| `LocalVariableTable` 的 `Start` / `Length` 偏移、`LocalVariableTypeTable` 泛型签名 | 字符串等常量内容（`ldc`、字段常量值） |
| `RuntimeInvisibleAnnotations`（如 `@lombok.Generated`） | `RuntimeVisibleAnnotations`（如 `@Autowired`）及其参数 |
| 常量池条目顺序 / 编号、`StackMapTable` | `MethodParameters`、`LocalVariableTable` 的 `Name` / `Descriptor` / `Slot` |
| 非标准自定义属性 | 类版本、访问标志、字段 / 方法签名、父类与接口 |
| 字段 / 方法在 class 文件里的先后顺序 | 跳转、`switch`、异常表的标签引用关系（控制流） |
| javac 合成方法名里的序号：`lambda$foo$12` ↔ `lambda$foo$0`、`access$000`（含方法调用、`invokedynamic` 引导参数、匿名类的 `OuterClass` 记录） | |
| 只被局部变量表范围引用的标签；合成方法（lambda 体 / 访问桥）内部的局部变量表 | |

> `LocalVariableTable` 的名字不能忽略：没有编译 `-parameters` 的类，Spring 会用局部变量表推断方法参数名（`@RequestParam` / `PathVariable` 绑定、MyBatis 参数名）。合成方法（`lambda$…`）不会被反射读参数名，那里的局部变量表整块忽略。
>
> 判断不只看文件大小：`.class` 字节不同就走结构比对，**哪怕新旧大小完全一样**（lambda 序号只差一位数字时经常这样）。

再上一层的「忽略字符串拼接写法差异」（`ignore-concat-compile-noise`，**默认开启**）会把
`ldc "日"; append(String); ldc "无数据"; append(String)` 折叠成 `ldc "日无数据"; append(String)` 后再比，
所以那种「源码里一句话拆成两段常量写、重新编译后被 javac 折成一段」的 .class 也不会再被当成修改。
折叠只认紧挨着的 `StringBuilder.append(String)`，文案本身真的变了（`日无数据` → `日有数据`）依旧算修改。

实际效果（用 `tools\build-demo.ps1` 生成的演示包实测）：`WEB-INF/classes/com/demo/AppConfig.class` 改了常量值，属于真差异，开关开或关都会进补丁；
如果只是重新编译带来的行号表、`@lombok.Generated` 这类噪声，打开开关后按「未变化」处理，不占补丁名额，
结果行里会显示「仅行分隔符不同已忽略」「忽略 class 编译差异」这样的计数（演示包里这类噪声为 0 个，所以显示 0）。

> 这些「字节不同但运行时等价」的文件不会出现在差异树里，光看树会以为少了一个文件（典型是 `Xxx$1.class` 这种匿名内部类）。
> 所以结果区在统计下面多了一块「已忽略 N 个文件」：默认收成一行，点「展开」就能逐条看到路径、忽略原因和新旧大小，
> 点其中任意一行还会浮出这条的完整解释（具体差在哪、为什么按未变化处理、想让它进补丁要关掉哪个开关），
> 例如 `WEB-INF/classes/…/ReportController$1.class（2197 → 2201 B，class 只差编译信息）`；
> 生成补丁后同一份清单也会写进 `patch-manifest.txt` 的「已忽略（字节不同但运行时等价，未放入补丁）」段。
- 来源结构检查：两边第一层目录 / 文件**完全没有重名**时直接终止（最常见是文件夹多选了一层目录，
  或把两个不相干的工程放在一起比），提示里会把两边的第一层条目都列出来；
  校验在提交阶段就完成（页面即时提示 + 接口返回失败），不会被排进队列后才报错。
  这条检查只读压缩包的条目表，不解压内容，所以提交前的反馈很快。
- 被忽略的路径可配置（`diff-patch.excludes`，Ant 通配）。
- 压缩包条目名按**逐条 UTF-8 → GBK 回退**解码：用 GBK 打包（中文目录名、没打 UTF-8 标志位）的 war / zip / jar
  也能正常解压和读详情，不会出现「提交补丁任务失败: MALFORMED」。中文目录在两侧会解成同一个名字，
  因此旧包是 GBK、新包是 UTF-8 也能正确对齐成「修改」而不是「删除 + 新增」。
- 差异明细按目录做成树：同一个目录下的改动归到该目录节点下，目录行后面标着它下面的差异文件数，
  点目录可以展开 / 收起，页面还提供「展开全部 / 收起全部」，按路径过滤后仍保留层级。
- 每个文件行、每个目录行右边都有「排除 / 恢复」：点一下就把它从这次补丁里去掉（目录是整目录），
  再点就加回来；排除只影响这次生成，不改设置（详见上方「只做文件差异 + 在差异树上排除」）。
- 明细超过 `max-detail-size` 时按「**新增 / 修改优先、删除排最后**」截断：删除项常常成千上万（旧包里残留的
  运行时临时文件），先保修改项，删除项只填剩下的名额；被省掉的删除条数会显示在「已删除」页签下，
  提示条也会写清楚省掉了多少条，完整清单始终在 `patch-manifest.txt` 里。

![差异明细树（每行右侧可排除 / 恢复）](docs/file-tree.png)
- 提示：`WEB-INF/lib` 下的 jar 只要内容有任何变化就会整包进补丁（不做 jar 内 class 级别的细粒度 diff），
  版本号没变按「修改」、版本号变了按「版本变化」（并标出升级还是降级），补丁里都是整包替换。
  若需要「只替换 jar 里变动的 class」，后期可以再扩展一个 jar-in-war 比对模式。

## 可配置项（application.yml）

其中 `ignore-line-endings` / `manifest-enabled` / `ignore-class-compile-noise` / `ignore-concat-compile-noise` / `picker-mode` /
`exclude-config-extensions` 这几项只是**默认值**，页面「设置」里保存过之后以页面保存的值为准
（例如 yml 里把 `.properties` 设成默认勾选，用户在页面上取消勾选并保存后，就以后者为准）；
**`default-max-patch-files`、`config-extensions` 和 `text-extensions` 是例外：页面上没有修改入口（后两项只读展示），永远以 `application.yml` 为准（改完重启生效）**。

```yaml
diff-patch:
  picker-enabled: true      # 是否允许在页面里浏览本机目录；关闭后只能手填路径
  picker-mode: local        # 对比模式默认值：local（本机对比，默认）/ browser（服务器对比）
  upload-dir: ""            # 服务器对比的上传落盘目录，留空 = jar 包所在目录下的 uploads
  manifest-enabled: true    # 是否生成 patch-manifest.txt
  max-detail-size: 5000     # 页面展示差异明细上限（新增 / 修改优先保留，删除项占剩下的名额）
  settings-file: ""         # 页面「设置」的持久化文件，留空 = ~/diff-patch/settings.json
  # 最大补丁文件数量：只能在这里配（页面设置里没有这一项），超限不生成补丁
  default-max-patch-files: 300
  # 比对文本文件时忽略行分隔符差异（CRLF / LF / CR 视为相同）
  ignore-line-endings: true
  # 忽略 .class 的编译噪音（调试信息 / @lombok.Generated / 常量池顺序 / lambda 序号），默认关闭
  ignore-class-compile-noise: false
  # 连字符串拼接写法差异也当噪音（append("A")+append("B") 与 append("AB")），默认开启
  ignore-concat-compile-noise: true
  # 「排除配置文件后缀」在设置弹框里可勾选的候选项（只认这里，可自行增删，重启生效）
  config-extensions: [properties, yml, yaml, conf, ini, cfg]
  # 上面候选项里默认勾选的（默认空 = 一个都不排除，行为与以前一致）
  exclude-config-extensions: []
  # 视为文本的后缀（只认这里，页面「设置」里只读展示、不给改）
  text-extensions:
    [html, htm, xhtml, shtml, css, less, scss, js, jsx, ts, tsx, vue, json, map,
     jsp, jspx, jspf, tag, xml, xsd, dtd, tld, properties, setting, settings, prop,
     props, preset, env, yml, yaml, txt, md, sql, tpl, tmpl, ftl, vm, java,
     groovy, csv, ini, conf, cfg, bat, cmd, sh, bash, php, asp, aspx, cshtml,
     svg, log, inc, dwt]
  excludes:                 # 比对时忽略的路径（Ant 通配）
    - "**/*.iml"
    - "**/.idea/**"
```

## 接口

以下路径都挂在 `server.servlet.context-path`（当前 `/diff-patch`）之下，例如 `http://localhost:8080/diff-patch/api/ping`。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/` | 工具页面 |
| GET | `/api/ping` | 健康检查 |
| GET | `/api/patch/env` | 运行环境（是否允许浏览本机目录、默认输出目录） |
| GET | `/api/path/browse?path=&mode=dir\|file&ext=war` | 页面里的目录浏览（给自绘选择弹框用）：`path` 为空默认桌面，给了文件则打开其所在目录并回填 `picked`；返回当前路径、上级、快捷位置、磁盘根、子目录和匹配后缀的文件 |
| POST | `/api/patch/generate` | 提交任务，body: `{newPath, oldPath, outputDir, patchName, writePatch, excludedPaths, includedPaths}`，返回 `taskId`。`writePatch=false` 表示只做文件差异（不落盘，`outputDir` / `patchName` 可不传）；`excludedPaths` 是页面上手动排除的路径（目录以 `/` 结尾表示整目录），`includedPaths` 是「整目录排除后又单独放回」或「被后缀排除的配置文件这次要带上」的文件 |
| GET | `/api/patch/tasks/{id}` | 任务进度 / 结果（`state`=PENDING/RUNNING/SUCCESS/FAILED、`phase`、`result`；`result` 里有 `preview`（只比对没落盘）/ `addedCount` / `modifiedCount` / `upgradedCount` / `jarUpgradeCount` / `jarDowngradeCount` / `excludedCount` / `manualExcludedCount` / `patchFileCount`（= 新增 + 修改，已扣手动排除）/ `limitExceeded` / `deletedCount` / `unchangedCount` 与 `changes`，每条 `change` 的 `type` 为 `ADDED` / `MODIFIED` / `UPGRADED` / `DELETED` / `EXCLUDED`，并带 `size` / `oldSize` / `newSize` / `hash` / `oldHash` / `newHash` / `oldPath`；版本变化的还有 `oldVersion` / `newVersion` / `versionDirection`=`upgrade`\|`downgrade`\|`change`，已排除的还有 `excludedFrom`=`ADDED`\|`MODIFIED`\|`DELETED` 与 `excludeReason`=`config`\|`manual`） |
| GET | `/api/patch/tasks/{id}/download` | 下载补丁 zip |
| POST | `/api/patch/tasks/{id}/open` | 在资源管理器中打开补丁目录（`target`: `patchDir` / `zip`） |
| GET | `/api/patch/tasks/{id}/text-diff?path=…` | **单个文本文件的内容对照数据**（点差异树里的「详情」时才调用）。`path` 必须在 `changes` 里，`type` 为 `MODIFIED`（左右两栏）、`ADDED`（单栏，`mode=added`）或「已排除」但原本是修改 / 新增的；返回 `viewable`（是否可看）、`message`（不可看的原因）、`mode`（`modified` / `added`）、`oldSize` / `newSize`、`oldLineCount` / `newLineCount`、`rows`（每行 `type`=`same`/`del`/`add`/`mod`、`oldNo` / `newNo`、`oldText` / `newText`、`oldHunk` / `newHunk` 为行内变动区间）、`stats`（`added` / `removed` / `modified`）、`coarse` |
| GET | `/api/settings` | 读取设置（当前值 + 各项的配置默认值：`ignoreLineEndings` / `defaultIgnoreLineEndings` / `manifestEnabled` / `defaultManifestEnabled` / `ignoreClassCompileNoise` / `defaultIgnoreClassCompileNoise` / `ignoreConcatCompileNoise` / `defaultIgnoreConcatCompileNoise` / `pickerMode` / `defaultPickerMode` / `configExtensionCandidates` / `excludedExtensions` / `defaultExcludedExtensions`；只读项 `maxPatchFiles`、`textExtensions` 便于页面展示，改不了） |
| POST | `/api/settings` | 保存设置，body: `{ignoreLineEndings: bool, manifestEnabled: bool, ignoreClassCompileNoise: bool, ignoreConcatCompileNoise: bool, excludedExtensions: ["properties", ...], pickerMode: "local"\|"browser"}`（`excludedExtensions` 传 `[]` 表示全部不排除、不传表示这一项不改，大小写和前导点会自动归一化）；带了 `maxPatchFiles`、`textExtensions` 也会被忽略（只认 yml） |
| POST | `/api/source/upload` | **仅服务器对比（`browser`）模式可用**。multipart：`kind`=`folder`/`archive`、`relativePaths[]`（与文件一一对应的相对路径）、`files[]`，返回 `{path, kind, fileCount, bytes, isDirectory}`，其中 `path` 直接填进新版 / 旧版来源 |
| POST | `/api/publish/validate` | 发布前校验：body `{patchPath, targetPath}`，按补丁内 `patch-manifest.txt` 与包内文件双向核对（清单有包里没有、包里有清单没列、大小不一致都算不一致），返回校验结果和清单条目，不落盘 |
| POST | `/api/publish/deploy` | 发布补丁：先复算校验，不一致直接返回失败并带回不一致清单，不改动目标目录；一致后覆盖 / 新增清单内文件、删除清单标注文件，返回 `added` / `replaced` / `deleted` / `absent` 四组明细和计数 |

## 代码结构

```
src/main/java/net/transino/diffpatch
├── DiffPatchApplication.java          启动类
├── DevLauncher.java                   IDEA 开发用启动类：启动后自动打开浏览器（jar 仍以 DiffPatchApplication 为 Main-Class）
├── config/DiffPatchProperties.java    可配置项
├── config/StartupReporter.java        启动横幅：打印访问地址 + 作者联系方式
├── config/SettingsService.java        页面设置持久化（6 项：对比模式、忽略行分隔符、清单、class 编译差异、拼接写法差异、排除配置文件后缀；默认值取自 application.yml）
├── domain/                            请求、结果、差异记录、差异统计、任务状态
├── service
│   ├── PatchGenerator.java            核心：扫描 → 比对 → jar 版本变化配对 → 排除配置文件后缀 → 手动排除 → 算新旧哈希 → （writePatch 时）写入补丁目录 → 打 zip + 清单
│   ├── PatchTaskService.java          异步任务、进度、临时目录清理
│   ├── PatchLimitExceededException.java 超过最大补丁文件数量（携带差异统计）
│   ├── DesktopService.java            默认起始目录（桌面 / 下载 / 文档）、打开资源管理器
│   ├── UploadStorageService.java      browser 模式：上传落盘、还原目录结构、启动清理 24h 前的临时目录
│   ├── ClassFileNoiseComparator.java  .class 编译噪音比对（ASM 规范化）
│   ├── SourceFileReader.java         按需读单个文件：文件夹直接读、war / zip / jar 用 ZipFile 随机取条目
│   ├── TextDiffService.java          文本内容对照：修改文件左右两栏（行级 LCS + 修改行配对 + 行内变动区间），新增文件单栏全文
│   ├── PatchPublishService.java      补丁发布：清单解析与双向校验、覆盖 / 新增 / 删除部署、发布明细分组
│   └── source/
│       ├── SourceResolver.java        来源解析入口
│       ├── SourceExtractor.java       扩展点：新增格式实现该接口即可
│       ├── FolderSourceExtractor.java 文件夹来源
│       └── ZipArchiveSourceExtractor.java  war / zip / jar 来源
└── web/ 页面接口（PatchController、PublishController、PathBrowseController、SettingsController、SourceUploadController、TextDiffController、ApiResponse）

src/main/resources
├── application.yml                    全部默认值与人话配置
├── static/index.html                  页面骨架（只留结构，不含样式和逻辑，约 230 行）
├── static/publish.html                补丁发布页骨架
├── static/css
│   ├── app.css                        主页面 + 设置 / 差异详情弹框、深色模式覆盖（约 360 行）
│   ├── compare.css                    文本左右对照弹框（含差异树「详情」按钮）
│   └── publish.css                    发布页：校验结果、不一致分组、发布明细行
└── static/js
    ├── theme.js                       深色 / 浅色主题初始化（在 <body> 里同步执行，避免先白后黑闪一下）
    ├── app.js                         页面全部逻辑：选路径、上传、轮询进度、树形明细、设置弹框、主题切换
    ├── compare.js                     点「详情」时的左右对照弹框：按需取数、渲染两列行、仅显示差异、跳转差异
    └── publish.js                     发布页：清单校验、发布部署、替换 / 新增 / 删除明细与页签切换
```

页面是纯静态资源，改主页面样式跟 `css/app.css`、改对照弹框样式跟 `css/compare.css`、改发布页样式跟 `css/publish.css`，
改逻辑跟 `js/app.js`、`js/compare.js`、`js/publish.js`，
`index.html` 里只有两个 `<link>` 和三个 `<script>` 引用，jar 里也按 `static/css`、`static/js` 目录打包。

**扩展新格式**：实现 `SourceExtractor`（`supports` + `extract` + `typeName`）并注册成 Spring Bean，
`SourceResolver` 会自动识别；页面上的「选择文件」按钮目前把 `ext` 传成 `war,zip,jar`（后端支持逗号分隔的多个后缀），
想再放开别的后缀改这一处即可，无需改后端逻辑。

## 本地演示数据（可选）

仓库里不带任何真实业务包。想要一组可复现的新旧两端 war 包，跑一次：

```powershell
pwsh -File tools\build-demo.ps1
```

脚本用本机 JDK 现编现打包，在 `demo-data\` 生成纯虚构内容的小包（该目录已在 `.gitignore` 里，不会入库）：

| 包 | 用途 |
| --- | --- |
| `demo-app-v1.war` / `demo-app-v2.war` | 常规对比：新增 2、修改 7（其中版本变化 1，`demo-core` 1.0.0 → 1.2.0 升级）、删除 1、未变化 3；设置里勾上 `.properties` 时变成新增 2、修改 6、已排除 1、删除 1、未变化 3；再在差异树里排除 `js/` 目录（并把 `js/utils.js` 单独放回）→ 生成补丁只写 7 个文件，`js/app.js` 与 `app.properties` 都不在补丁里；若再把 `app.properties` 点「恢复」，本次写 8 个文件（`app.js` 仍排除） |
| `demo-bulk-v1.war` / `demo-bulk-v2.war` | 25 个差异文件，用来试差异树、路径过滤、展开 / 收起 |
| `demo-bulk320-v1.war` / `demo-bulk320-v2.war` | 320 个差异文件，超过上限（默认 300）时触发「差异详情」 |

## 测试

```powershell
.\mvnw.cmd test
```

- `DiffPatchApplicationTests`：上下文、`/api/ping`、页面在 context-path 下可访问（地址按 `server.servlet.context-path` 拼）
- `SettingsServiceTest`：各项默认值取自配置（用例里把最大补丁数量改成 `5` 验证），页面保存的开关能落盘；最大补丁数量、视为文本的后缀只跟配置走，settings.json 里不会出现它们；
  「排除配置文件后缀」候选项只认 yml、默认不排除，保存时大小写 / 前导点 / 逗号混写都能归一化，空列表表示全部不排除，无后缀的文件不会被误判
- `UploadStorageServiceTest`：文件夹上传按浏览器相对路径还原结构时**不会把根目录名重复嵌套**、单文件回退到 `upload` 目录、相对路径里的 `..` 和盘符被清洗、压缩包名保留且落在临时根目录内
- `PatchGeneratorTest`：
  - 文件夹对文件夹：新增 / 修改 / 删除判定、补丁目录内容、zip 条目与清单
  - war 对 war：压缩包对压缩包的正常比对
  - war 对文件夹：顶层结构一致时正常比对（混合格式不再被拒绝）
  - zip 对 war：两个不同后缀的压缩包同样按解压后的内容比，jar 版本变化照常识别
  - 第一层目录 / 文件完全不同：应抛异常并说明两边第一层分别是什么，不生成任何产物
  - 差异文件数超过「最大补丁文件数量」：生成补丁时应拒绝、零产物，并返回差异统计（供「差异详情」展示）
  - 明细超过 `max-detail-size`：新增 / 修改全部保留，删除项只填空余名额，并给出被省掉的删除条数
  - 输出目录留空：默认落在新版本来源的同级目录
  - 只有行分隔符不同的文本文件：不算修改、不进补丁，并计入「行分隔符已忽略」计数；仅差一个字节的 `.class` 仍算修改
  - jar 版本变化：版本号变大记「升级」、变小记「降级」（`1.3.7` → `1.3.6`），都算一次修改，清单里带上方向与版本号
  - 勾了「排除配置文件后缀」：命中的修改文件不进补丁、不计入新增 / 修改，统计进「已排除」并在清单里单列；内容没变的同类文件仍是「未变化」
  - 只做文件差异（`writePatch=false`）：返回结果带 `preview`，`patchDir` / `zipFile` 为空，输出目录里一个文件都不产生
  - 手动排除：`excludedPaths`（单文件 + 整目录）命中的条目标成 `EXCLUDED` + `excludeReason=manual`，不拷进补丁；
    `includedPaths` 能把「整目录排除」里的单个文件放回
  - 被「排除配置文件后缀」排掉的文件，用 `includedPaths` 放回后恢复成原来的修改 / 新增，正常写进补丁，`excludedCount` 同步减少
  - 超过「最大补丁文件数量」：预览阶段不拦（只把 `limitExceeded` 置 true 让人先排除），只有 `writePatch=true` 时才抛异常
- `ZipArchiveTest`：UTF-8 包正常读；GBK 打包（条目名不是 UTF-8、无 UTF-8 标志）的包能列出条目名、能解压出中文目录、能按路径读单个文件；条目不存在时给「压缩包里没有这个文件」
- `PatchPublishServiceTest`：清单一致时正确归类新增 / 替换 / 删除（版本变化 jar 归入替换并清掉旧 jar）；
  包里多出清单没列的文件、清单列了包里缺的文件、没有清单、清单里的路径想跳出目标目录（`..`）这几种不一致情况都拒绝发布，目标目录保持不动；
  目标已经和补丁内容一致（含旧 jar 已清、删除项已不存在）时识别为「已是最新」，重复发布不改动任何文件
