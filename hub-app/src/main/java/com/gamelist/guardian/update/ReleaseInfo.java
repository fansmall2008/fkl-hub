package com.gamelist.guardian.update;

import java.util.List;

/** GitHub Release 摘要信息。 */
public record ReleaseInfo(String repo, String tagName, String name, String body, String htmlUrl,
                          String publishedAt, boolean prerelease, List<ReleaseAsset> assets) {

    public ReleaseInfo {
        assets = assets == null ? List.of() : List.copyOf(assets);
    }

    /** 规范化后的版本号（去掉 tag 的 v 前缀等）。 */
    public String version() {
        return UpdateVersion.normalize(tagName);
    }
}
