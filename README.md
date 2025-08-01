# Keycloak头像插件

一个功能完整的Keycloak头像插件，提供用户头像的获取、设置、删除功能，支持多种尺寸输出和OpenID Connect协议映射。该插件使用SPI（Service
Provider Interface）扩展Keycloak的功能，允许通过REST API和OIDC Token管理用户头像。

参考了[thomasdarimont](https://github.com/thomasdarimont/keycloak-avatar-minio-extension)
和[mai1015](https://github.com/mai1015/keycloak-avatar-extension)的代码。

## 运行环境要求

- Keycloak 25.x.x 或更高版本
- Java 21

## 功能特性

### 核心功能

- 🖼️ 用户头像的上传、获取、删除
- 📐 多尺寸头像支持 (xs: 32px, sm: 48px, md: 64px, lg: 128px, xl: 256px, xxl: 512px)
- 🔄 默认头像回退机制
- 🗂️ 可扩展的存储提供者架构（目前仅支持文件系统存储）
- 🎯 图像裁剪和自动调整大小

### OpenID Connect 集成

- 🔗 OIDC协议映射器，将头像信息映射到token中
- 📊 支持 `picture` 和 `picture_set` 声明
- 🎚️ 支持Access Token、ID Token和UserInfo端点
- 📝 用户属性自动同步 (`avatar` 和 `avatarId`)

## 配置

### spi-avatar-provider-config

| 键              | 类型            | 描述               | 默认值         |
|----------------|---------------|------------------|-------------|
| defaultAvatar  | ```string```  | 默认头像的URL（暂不支持更改） | ```/```     |
| alwaysRedirect | ```boolean``` | 是否始终重定向到静态图像URL  | ```false``` |
| defaultSize    | ```string```  | 默认头像大小           | ```lg```    |
| storageService | ```string```  | 存储头像文件的提供程序      | ```file```  |
| maxAge         | ```int```     | 头像缓存的最大存活时间（秒）   | ```1800```  |

### spi-avatar-storage-file

| 键              | 类型           | 描述            | 默认值                                                 |
|----------------|--------------|---------------|-----------------------------------------------------|
| root           | ```string``` | 文件存储根路径       | ```/```                                             |
| route          | ```string``` | 头像文件的URL和路径模板 | ```/{realm}/avatar/{avatar_id}/avatar-{size}.png``` |
| baseurl        | ```string``` | Keycloak基本URL | ```/realms/```                                      |
| default-avatar | ```string``` | 默认头像的路径       | ```/{realm}/avatar/default.png```                   |

## API 端点

### 基本参数

| 参数     | 类型                                                      | 描述   | 默认值                        |
|--------|---------------------------------------------------------|------|----------------------------|
| size   | ```enum<String>("xs", "sm", "md", "lg", "xl", "xxl")``` | 头像大小 | ```{Config.defaultSize}``` |
| format | ```enum<String>("raw", "json")```                       | 响应格式 | ```raw```                  |

### 通过用户ID获取头像

获取指定用户ID的头像。

**请求:**

```
GET /realms/{realm}/avatar/by-userid/{user_id}?size={size}&format={format}
```

**响应 (format=json):**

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

**请求:**

```
GET /realms/{realm}/avatar/by-username/{username}?size={size}&format={format}
```

**响应格式同上。**

### 获取当前登录用户的头像

⚠️ **注意：此API需要用户身份验证。**

**请求:**

```
GET /realms/{realm}/avatar?size={size}&format={format}
```

### 获取默认头像

**请求:**

```
GET /realms/{realm}/avatar/default?size={size}&format={format}
```

### 上传用户头像

#### 通过用户ID上传（需要管理员权限）

**请求:**

```
POST /realms/{realm}/avatar/by-userid/{user_id}
Content-Type: multipart/form-data

image=<图像文件>
crop={"x":0,"y":0,"size":100}  # 可选的裁剪参数
```

**响应:**

```json
{
  "status": 1,
  "avatar": "https://keycloak.example.com/realms/myrealm/avatar/{avatar_id}/avatar-lg.png",
  "avatarId": "{avatar_id}"
}
```

#### 通过用户名上传（需要管理员权限）

**请求:**

```
POST /realms/{realm}/avatar/by-username/{username}
Content-Type: multipart/form-data

image=<图像文件>
crop={"x":0,"y":0,"size":100}  # 可选的裁剪参数
```

#### 当前用户上传头像

**请求:**

```
POST /realms/{realm}/avatar
Content-Type: multipart/form-data

image=<图像文件>
crop={"x":0,"y":0,"size":100}  # 可选的裁剪参数
```

### 删除用户头像

仅支持通过用户ID删除，需要管理员权限。

**请求:**

```
DELETE /realms/{realm}/avatar/by-userid/{user_id}
```

**响应:**

```
HTTP 200 OK
```

### 直接访问头像文件

**请求:**

```
GET /realms/{realm}/avatar/{avatar_id}/avatar-{size}.png
```

**说明：**直接返回头像图像文件，支持HTTP缓存。

## OpenID Connect 协议映射

### AvatarMapper

插件提供了一个OpenID Connect协议映射器，会自动将用户头像信息添加到token中。

#### Token 声明

当用户设置了头像时，token中会包含：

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

当用户未设置头像时，仅包含：

```json
{
  "picture": "realms/myrealm/avatar/default"
}
```

#### 用户属性

插件会在用户属性中设置以下字段：

- `avatarId`: 头像的唯一标识符
- `avatar`: 头像的默认尺寸URL（如果URL过长可能设置为"provided"）

## 安装部署

1. 编译项目：
   ```bash
   mvn clean package
   ```

2. 将生成的JAR文件复制到Keycloak的providers目录：
   ```bash
   cp target/avatar-extension-{version}.jar $KEYCLOAK_HOME/providers/
   ```

3. 重启Keycloak服务

4. 在Keycloak管理控制台中配置SPI提供程序

## 存储提供者

目前支持文件系统存储提供者，头像文件存储在指定的根目录下，按realm和avatarId组织目录结构。

未来可扩展支持其他存储后端（如MinIO、AWS S3等）。