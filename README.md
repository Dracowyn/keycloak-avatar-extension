# Keycloak头像插件

一个 Keycloak 头像扩展，提供头像上传、获取、删除、多尺寸输出，以及 OIDC `picture` / `picture_set` 映射能力。插件通过 SPI 扩展
Keycloak，可通过 REST API 和 Token Claim 使用头像信息。

参考了 [thomasdarimont](https://github.com/thomasdarimont/keycloak-avatar-minio-extension)
和 [mai1015](https://github.com/mai1015/keycloak-avatar-extension) 的实现思路。

## 运行环境

- Java 21
- Keycloak 26.x（当前基于 26.8.2 构建）

> `org.keycloak.*` 依赖均为 `provided` scope，由宿主 Keycloak 运行时提供。请确保部署的 Keycloak 版本不低于构建所用版本（当前 26.8.2）。

## 1.6.0 更新说明

- **不兼容**：当前用户上传 `POST /realms/{realm}/avatar` 只认白名单客户端签发的令牌（按令牌 `azp` 精确匹配）。白名单由新配置项 `spi-avatar-provider-config-allowed-write-clients` 控制，默认只有 Keycloak 自带账户中心 `account-console`；其他客户端的令牌返回 403。用自建前端或其他客户端上传的部署，升级前须把该客户端加入白名单。管理员接口与读取接口不变。
- 起因：只认 Bearer 时，同一 realm 里任何客户端为用户签的令牌都能替用户改头像。没有改用 audience 或角色校验，因为默认配置下新建客户端的令牌同样带 `aud=account` 和 `manage-account`（Keycloak 26.8.2 实测）。
- 构建基线升级至 Keycloak 26.8.2（上游安全补丁版本），Java 要求仍为 21。
- 从 1.5.x 升级不新增数据库 changeset 或存储布局变更。

## 1.5.1 更新说明

- 构建基线升级至 Keycloak 26.8.1，Java 要求仍为 21；升级部署时同步更新宿主 Keycloak。
- 更新 JUnit、H2、Jersey、Compiler 和 Surefire，并补齐独立 Hibernate 测试的 Byte Buddy 依赖；测试依赖不打入插件 JAR。
- 保留 `JpaEntityProvider.getEntities()` 的实现和编译警告：Keycloak 26.8.1 将其标记为待移除，但仍声明为必须实现的抽象方法，没有替代接口。生产运行时忽略此方法；provider 仍负责提供 Liquibase changelog。本版未抑制警告，也不宣称已移除弃用 API。
- 从 1.5.0 升级不新增数据库 changeset 或存储布局变更；从旧版本升级仍需停止全部节点并遵循下方迁移说明。

## 功能特性

- 用户头像上传、获取、删除
- 多尺寸头像输出：`xs=32`、`sm=48`、`md=64`、`lg=128`、`xl=256`、`xxl=512`
- 默认头像回退
- 可扩展存储 SPI，当前内置文件系统存储
- OIDC `picture` 和 `picture_set` claim 映射
- 自动同步用户属性：`avatarId`、`avatar`
- 不可变头像版本：失败上传和数据库回滚不覆盖旧头像；并发替换使用数据库乐观锁
- 用户/realm 删除后清理头像；启动时迁移旧布局并回收超过 24 小时的无引用版本

## 配置

### `spi-avatar-provider-config`

| 键                | 类型        | 说明                                              | 默认值     |
|------------------|-----------|-------------------------------------------------|---------|
| `defaultAvatar`  | `string`  | 当开启重定向模式且存储提供者没有返回地址时使用的后备地址                    | `/`     |
| `alwaysRedirect` | `boolean` | 获取图片时是否始终返回重定向，而不是直接输出二进制图片                     | `false` |
| `defaultSize`    | `string`  | 默认头像尺寸，允许值：`xs` `sm` `md` `lg` `xl` `xxl`       | `lg`    |
| `publicBaseUrl`  | `string`  | 可选。用于覆盖 REST JSON 和 OIDC 里生成出来的完整地址前缀，例如 CDN 域名 | 未设置     |
| `storageService` | `string`  | 头像存储提供者 ID                                      | `file`  |
| `maxAge`         | `int`     | 图片响应的缓存时间，单位秒                                   | `1800`  |
| `maxUploadBytes` | `int` | 单张上传文件的字节上限 | `5242880`（5 MiB） |
| `maxImagePixels` | `long` | 解码前检查的总像素上限；单边同时不得超过 8192 | `16777216` |
| `maxConcurrentUploads` | `int` | 每个 Keycloak JVM 同时处理的头像上传数，超出立即返回 429 | `2` |
| `allowedWriteClients` | `string` | 允许为当前用户上传头像的签发客户端（令牌 `azp`），逗号分隔、精确匹配、区分大小写，不支持通配符。只约束当前用户上传，不影响管理员接口。写成 `,` 表示全部拒绝（等号后留空会被 Keycloak 当作未配置，回到默认值） | `account-console` |

说明：

- `allowedWriteClients` 的完整键名是 `spi-avatar-provider-config-allowed-write-clients`。用自建前端或其他客户端调用当前用户上传时，要把该客户端的 clientId 加进来，否则返回 403。
- `publicBaseUrl` 适合放 CDN 域名、网关域名或反向代理后的统一公网入口，例如 `https://cdn.example.com`。
- 如果设置了 `publicBaseUrl`，REST、OIDC 以及 `alwaysRedirect=true` 时的重定向地址都会优先使用它。
- 兼容别名：`cdnUrl`。
- 非法 `defaultSize`、非正上传限制、负 `maxAge` 会阻止配置初始化。查询尺寸忽略大小写和首尾空格，未知尺寸回退到 `defaultSize`。
- 上传限制针对图片文件，不替代 Keycloak/反向代理的整个 multipart 请求大小限制。请同时配置入口请求体限制，避免表单解析阶段占用过多内存或临时磁盘。

### `spi-avatar-storage-file`

| 键                | 类型       | 说明                          | 默认值                                             |
|------------------|----------|-----------------------------|-------------------------------------------------|
| `root`           | `string` | 文件存储根目录                     | `storage`                                       |
| `route`          | `string` | **仅用于旧数据迁移**的磁盘路径模板，不再控制新文件或公网 URL | `/{realm}/avatar/{avatar_id}/avatar-{size}.png` |
| `baseurl`        | `string` | 对外访问头像时使用的 URL 前缀，不影响磁盘存储位置 | `/realms/`                                      |
| `default-avatar` | `string` | 默认头像路径模板                    | `/{realm}/avatar/default.png`                   |

说明：

- 新用户头像写入 `root/.avatar-versions/{realmId}/avatar/{avatarId}/avatar-{size}.png`。`realmId` 不随 realm 改名变化；每次成功上传的 `avatarId` 是新的 UUID 版本。
- 公网地址固定为 `baseurl/{realmName}/avatar/{avatarId}/avatar-{size}.png`，realm 名进行 URL 编码。磁盘布局与公开路由分离。
- 默认图片仍从 `root + default-avatar` 读取，支持 `{realm}`、`{size}`；默认公网地址为 `/realms/{realm}/avatar/default.png?size=lg`。realm 改名不会影响用户头像，但使用 `{realm}` 的管理员默认图片需要自行调整目录。
- `.avatar-versions` 是保留命名空间，旧 `route` 和默认图片模板不得指向其中；文件路径不得越过 root，也不得使用 root 或其下的符号链接。
- `publicBaseUrl`（别名 `cdnUrl`）统一覆盖 REST JSON、OIDC、重定向及历史后备 URL 的公网前缀。

## API

### 通用查询参数

| 参数       | 类型                              | 说明                            | 默认值                |
|----------|---------------------------------|-------------------------------|--------------------|
| `size`   | `enum(xs, sm, md, lg, xl, xxl)` | 头像尺寸；非法值会回退到 `defaultSize`    | 配置中的 `defaultSize` |
| `format` | `enum(raw, json)`               | `raw` 返回图片或重定向；`json` 返回 JSON | `raw`              |

### 通过用户 ID 获取头像

```http
GET /realms/{realm}/avatar/by-userid/{user_id}?size={size}&format={format}
```

`format=json` 时响应示例：

```json
{
  "status": 1,
  "avatar": "https://keycloak.example.com/realms/myrealm/avatar/{avatar_id}/avatar-lg.png",
  "avatar_tpl": "https://keycloak.example.com/realms/myrealm/avatar/{avatar_id}/avatar-%s.png",
  "provided_size": {
    "xs": 32,
    "sm": 48,
    "md": 64,
    "lg": 128,
    "xl": 256,
    "xxl": 512
  }
}
```

### 通过用户名获取头像

```http
GET /realms/{realm}/avatar/by-username/{username}?size={size}&format={format}
```

### 获取当前登录用户头像

```http
GET /realms/{realm}/avatar?size={size}&format={format}
```

行为说明：

- 已登录时返回当前用户头像。
- 未登录且 `format=json` 时返回 `403 Forbidden`。
- 未登录且 `format=raw` 时回退到默认头像。
- 此入口所有响应（包括默认头像、错误和重定向）均使用 `Cache-Control: private, no-store, no-cache`，避免切换账号后复用头像。

### 获取默认头像

```http
GET /realms/{realm}/avatar/default?size={size}&format={format}
```

行为说明：

- `format=json` 返回默认头像端点的完整 URL，不探测磁盘文件是否存在。
- `format=raw` 返回默认头像图片；`alwaysRedirect=true` 时重定向到 `/default.png`，本地图片缺失时使用配置的 `defaultAvatar`。
- `/default.png` 是直接内容端点，不会再按 `alwaysRedirect` 重定向到自身；缺失图片的后备 URL 不允许指回本 realm 的 `/default` 或 `/default.png`。
- 默认图片使用内容摘要 ETag，等长图片在同一秒内更新也能正确失效。

### 上传头像

写操作（上传、删除）仅支持 Bearer token 认证，不接受身份 Cookie，以防止 CSRF 攻击。

图片只解码一次，裁剪后生成六个 PNG 尺寸。新版本全部写完才更新数据库指针；数据库提交后清理旧版本，回滚时清理新版本。稳定读取请使用 `/by-userid/{user_id}`，不要把某次上传返回的版本 URL 当作永久不变的用户标识。并发更新冲突返回 409，客户端应重新读取后再决定是否重试。

#### 通过用户 ID 上传

需要 Bearer token，且需要管理员可管理用户权限。

```http
POST /realms/{realm}/avatar/by-userid/{user_id}
Content-Type: multipart/form-data
```

表单字段：

- `image`: 必填，图片文件
- `crop`: 可选，支持两种格式
  `{"x":0,"y":0,"size":100}`
  `0,0,100`

成功响应：

```json
{
  "status": 1,
  "avatar": "https://keycloak.example.com/realms/myrealm/avatar/{avatar_id}/avatar-lg.png",
  "avatarId": "{avatar_id}"
}
```

#### 通过用户名上传

需要 Bearer token，且需要管理员可管理用户权限。

```http
POST /realms/{realm}/avatar/by-username/{username}
Content-Type: multipart/form-data
```

表单字段与按用户 ID 上传一致。

#### 当前用户上传

需要提供有效的 Bearer token（不接受身份 Cookie），且令牌必须由 `allowedWriteClients` 中的客户端签发（默认只有 `account-console`）。同一 realm 里其他客户端为该用户签的令牌一律返回 403，响应与未登录相同。这里不用 audience 或角色校验，因为默认配置下新建客户端的令牌同样带 `aud=account` 和 `manage-account`，区分不了客户端。

```http
POST /realms/{realm}/avatar
Content-Type: multipart/form-data
```

表单字段与按用户 ID 上传一致。

### 删除头像

仅支持通过用户 ID 删除，需要 Bearer token，且需要管理员可管理用户权限。

```http
DELETE /realms/{realm}/avatar/by-userid/{user_id}
```

成功时：

```http
HTTP/1.1 200 OK
```

删除行为：

- 在事务中删除 `USER_AVATAR` 记录并清除用户属性 `avatar`、`avatarId`
- 提交成功后删除各尺寸文件；回滚不会提前删除当前头像
- 内容端点只允许读取数据库当前引用的版本；替换、删除或未提交的版本返回 404
- 提交后文件清理失败会记录日志，不改变已提交的数据库结果；现存 realm 下超过 24 小时的孤立版本会在后续启动时尝试回收

### 直接访问头像文件

```http
GET /realms/{realm}/avatar/{avatar_id}/avatar-{size}.png
```

说明：

- 返回 PNG 图片
- 支持 `ETag` 和 `Last-Modified`
- 响应缓存时间受 `spi-avatar-provider-config.maxAge` 控制
- `If-None-Match` 优先于 `If-Modified-Since`；头像版本与尺寸共同构成 ETag。
- 日期条件缓存仅用于不可变的 avatarId URL。按用户 ID、用户名或当前用户读取时，只用 ETag 判定 304，避免同一秒内替换头像后误复用旧内容。
- 此端点按记录中的存储提供者读取，不随默认存储切换而误路由。提供者不可用时返回 503，避免向自己的后备 URL 循环重定向；按用户读取的 JSON 和 OIDC 仍可提供经过公网转换的后备地址。
- 已被浏览器/CDN 缓存的公开图片可能保留到 `maxAge` 到期。删除并不撤销已下载内容；需要即时缓存撤销的部署应设置 `maxAge=0` 并配置 CDN 清除。

## 错误响应

JSON 模式下，接口会返回真实 HTTP 状态码，而不是固定 `200`。

常见状态码：

- `400 Bad Request`：缺少 `image`、上传内容不是有效图片、`crop` 参数非法
- `403 Forbidden`：未认证或权限不足
- `404 Not Found`：用户、头像或默认头像不存在
- `409 Conflict`：头像在当前事务期间被其他请求修改
- `413 Payload Too Large`：上传字节数、单边尺寸或总像素超限
- `429 Too Many Requests`：当前 JVM 的图像处理并发已满
- `503 Service Unavailable`：直接内容端点所需的存储提供者不可用
- `500 Internal Server Error`：存储或服务内部错误

JSON 错误响应示例：

```json
{
  "status": 404,
  "error": "resource not found",
  "errormsg": "avatarNotFound"
}
```

## OpenID Connect 协议映射

### `AvatarMapper`

插件提供 OIDC Protocol Mapper，会把头像信息写入 `picture`，并在有多尺寸可用时写入 `picture_set`。

#### 用户已设置头像

示例：

```json
{
  "picture": "https://keycloak.example.com/realms/myrealm/avatar/{avatar_id}/avatar-lg.png",
  "picture_set": {
    "32px": "https://keycloak.example.com/realms/myrealm/avatar/{avatar_id}/avatar-xs.png",
    "48px": "https://keycloak.example.com/realms/myrealm/avatar/{avatar_id}/avatar-sm.png",
    "64px": "https://keycloak.example.com/realms/myrealm/avatar/{avatar_id}/avatar-md.png",
    "128px": "https://keycloak.example.com/realms/myrealm/avatar/{avatar_id}/avatar-lg.png",
    "256px": "https://keycloak.example.com/realms/myrealm/avatar/{avatar_id}/avatar-xl.png",
    "512px": "https://keycloak.example.com/realms/myrealm/avatar/{avatar_id}/avatar-xxl.png"
  }
}
```

说明：

- `picture` 使用默认尺寸对应的头像 URL。
- `picture_set` 从已提交的头像元数据构造六种尺寸，不读取图片或探测文件存在性；存储提供者缺失时只输出后备 `picture`。
- 如果设置了 `publicBaseUrl`，则 `picture` 和 `picture_set` 里的完整 URL 会优先使用该前缀。

#### 用户未设置头像

未上传头像时，`picture` 指向默认头像端点，例如：

```json
{
  "picture": "https://keycloak.example.com/realms/myrealm/avatar/default.png?size=lg"
}
```

Mapper 不执行文件 I/O。没有配置本地默认图片时，该 URL 可能返回 404，或在重定向模式下使用 `defaultAvatar`。部署时应提供默认资产或明确配置后备地址。

#### 用户属性

上传成功后会同步：

- `avatarId`: 当前头像内容版本，而非固定用户标识
- `avatar`: 默认尺寸头像 URL；如果过长无法写入用户属性，则写入 `"provided"`

`USER_AVATAR` 是唯一权威数据源；用户属性只是投影，删除/修改属性不会改变 REST 和 OIDC 的真实头像选择。

## 安装部署

1. 构建项目

```bash
mvn clean package
```

2. 复制产物到 Keycloak `providers` 目录

```bash
cp target/avatar-extension-{version}.jar $KEYCLOAK_HOME/providers/
```

3. 配置可写、持久化的头像 root，移除旧版 provider JAR，再重启 Keycloak。使用优化启动的部署需重新执行 `kc.sh build`。

### 从 1.4.x 升级到 1.5.0

1. 停止所有旧版本节点，备份数据库和完整头像 root。**不支持新旧插件混跑的滚动升级**：旧版会原地覆盖稳定路径，也不认识新的数据库版本字段。
2. 保留旧 `root`、`route` 和相关存储提供者配置。安装新 JAR；Liquibase 增加 realm 归属和乐观锁版本字段，并将用户 ID 容量扩至 255 字符。
3. 启动时对旧记录进行 realm 归属确认，将旧尺寸复制到独立的 `.avatar-versions` 命名空间，数据库提交后才移除旧源文件。旧 avatarId 暂时保留，默认公开 URL 可继续使用；下一次上传才生成新 UUID。
4. 确认启动日志无未解决迁移警告，抽查旧头像、OIDC、上传与删除，再开放流量。自定义旧公网路由需要切换到新规范路由；`route` 只负责旧文件定位。

迁移可重试：数据库回滚时保留旧源和复制结果；已存在且内容相同的目标会复用，内容冲突或存储提供者缺失会阻止迁移启动。暂时不可用的联合用户、无法唯一识别 realm 的记录会保留并记录警告，不猜测删除；恢复用户提供者后重启重试。在归属恢复前对应旧头像不会作为有效版本服务，且该存储的孤儿回收会跳过。

回退旧版本必须同时恢复数据库和文件备份，不能仅替换 JAR。

### 文件系统与部署要求

- root 必须可写且持久化；容器中不要依赖默认相对目录或临时容器层。应显式挂载存储目录并赋予 Keycloak 运行用户权限。
- **单节点部署**：本机持久目录或容器绑定挂载即可，不需要共享文件系统、对象存储或额外协调服务。升级时停止该实例，备份数据库与头像目录，替换 JAR 后重启并验证迁移。
- 文件系统需支持同目录硬链接：文件先写入临时文件，再以不覆盖已有目标的硬链接原子发布。不支持时上传安全失败，不降级为原地覆盖。
- root 及其上级目录必须由可信本地用户管理；路径校验不能抵御恶意本地进程同时替换目录的竞争。
- **仅在扩展到多节点时**：所有节点必须共享同一持久卷及相同配置，或自行实现共享对象存储后端。只共享数据库、各节点保留本地头像文件不可用。
- 用户/realm 删除监听自动注册，不需要启用额外 Event Listener。数据库提交后尝试清理文件；存储离线、进程崩溃等情况下可能遗留字节。启动回收仅覆盖现存 realm 的旧孤立版本；已删除 realm 的残留目录需运维清理。
- 崩溃产生的无引用新版本在启动时按 24 小时保护期回收；不要配置超过该保护期的上传事务。此机制不是后台定时任务，长期不重启的节点需安排维护。

### 验证

`mvn test` 包含真实文件系统及 Hibernate/H2 事务回归，覆盖替换失败、回滚、并发版本冲突、迁移、用户/realm 删除、缓存和图像限制。它不替代目标数据库、共享文件系统和多节点环境的部署验证。

依赖更新已在 Java 21 / Keycloak 26.8.1 上完成隔离实例验证：启动与建表、Bearer 上传、六种 PNG 尺寸读取、OIDC `picture` / `picture_set`、同 realm 管理员替换与删除，以及提交后的旧文件清理。全部 83 项测试通过。测试使用 JUnit 6.1.3、H2 2.5.252、Jersey 3.1.12 和 Byte Buddy 1.18.16；Byte Buddy 显式补齐独立 Hibernate 测试所需的字节码运行时，Jersey 保持与宿主 Jakarta REST 3.1 兼容。这些测试依赖均不打入插件 JAR。

## 兼容性说明

- 当前版本的 JSON 错误响应使用真实 HTTP 状态码。
- 当前版本的 REST JSON 响应中的 `avatar` / `avatar_tpl` / 默认头像地址使用完整 URL。
- 默认图片规范 URL 为 `/realms/{realm}/avatar/default.png?size={size}`，默认图片是否存在由内容端点处理，不在 token 签发阶段探测。
- 如果设置了 `publicBaseUrl`，REST 和 OIDC 返回的完整地址会优先使用该前缀；`cdnUrl` 可作为兼容别名。
- 自 `1.4.0` 起，`alwaysRedirect=true` 模式下的重定向 `Location` 也会应用 `publicBaseUrl` 前缀（此前仅 REST JSON 和 OIDC 生效）。若此前依赖重定向使用 Keycloak 自身请求域名，请留意该变化。
- `crop` 目前同时兼容 JSON 格式和逗号分隔格式。

## 存储提供者

当前仅内置文件系统存储。1.5.0 的存储 SPI 是不兼容切换：删除了图像处理抽象基类及返回 JAX-RS Resource 的接口，外部存储实现需要重新编译和适配。

实现 `AvatarStorageProvider` 时：

- 使用 `AvatarLocation` 中的稳定 realmId 和不可变 avatarId 作为键；realmName 仅用于公网 URL。
- 写入不得覆盖已有内容，调用方拥有输入流；读取返回的流由调用方关闭。
- URL 构造不得探测文件/远端对象存在性；默认回退、裁剪和事务由业务层处理。
- 删除必须幂等且尝试所有尺寸；实现旧数据迁移、提交后旧文件清理及带保护期的孤儿回收。
- 保留工厂注册方式：`META-INF/services/cn.isekai.keycloak.avatar.storage.AvatarStorageProviderFactory`，通过 `storageService` 选择。
