# 第三方组件声明（Third-Party Notices）

本项目自身代码基于 MIT License 发布（见 [LICENSE](LICENSE)）。以下为随仓库/安装包分发的第三方内容：

## cacert.pem — Mozilla CA 根证书包

- **文件位置**：`app/src/main/assets/cacert.pem`
- **用途**：内置受信任根证书，用于在 Android 4.4 等老系统上完成 HTTPS 请求（证书校验）及网页证书更新；运行时释放到应用私有目录后作为信任库使用。
- **来源**：[curl.se CA Extract](https://curl.se/docs/caextract.html)（由 Mozilla 根证书程序 `certdata.txt` 导出，文件头注有导出日期与 SHA-256）
- **许可**：Mozilla Public License 2.0 (MPL-2.0) / 证书数据本身属于公共信任材料
  - MPL-2.0 全文：https://www.mozilla.org/MPL/2.0/
- **说明**：文件内容未经修改，仅随应用打包；证书的版权归各证书颁发机构（CA）所有。
