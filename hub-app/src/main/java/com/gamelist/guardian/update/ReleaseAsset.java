package com.gamelist.guardian.update;

/** GitHub Release 中的一个发布资产（安装包 / JAR 等）。 */
public record ReleaseAsset(String name, String downloadUrl, long size) {
}
