package com.gamelist.guardian.bigscreen;

import com.fkl.hub.agent.config.HubPaths;
import com.gamelist.guardian.Log;
import me.friwi.jcefmaven.CefAppBuilder;
import me.friwi.jcefmaven.EnumProgress;
import me.friwi.jcefmaven.MavenCefAppHandlerAdapter;
import org.cef.CefApp;

import java.io.File;
import java.util.function.BiConsumer;

/**
 * 进程级 JCEF（Chromium）运行时。
 *
 * <p>首次打开大屏/游戏模式窗口时在后台线程初始化，并常驻到进程退出；关闭窗口后再次打开会复用
 * 同一个 {@link CefApp}，避免重复初始化 CEF。首次运行由 jcefmaven 把原生 Chromium 包下载并
 * 解压到 {@code <home>/cache/jcef}。</p>
 */
public final class CefRuntime {

    private static CefApp cefApp;

    private CefRuntime() {
    }

    public static synchronized boolean isReady() {
        return cefApp != null && CefApp.getState() == CefApp.CefAppState.INITIALIZED;
    }

    /**
     * 获取（必要时初始化）进程唯一的 {@link CefApp}。
     *
     * @param progress 可选进度回调（在初始化线程调用，调用方自行切回 EDT）
     */
    public static synchronized CefApp get(HubPaths paths, BiConsumer<EnumProgress, Float> progress) throws Exception {
        if (cefApp != null) {
            return cefApp;
        }
        File installDir = paths.cacheDir().resolve("jcef").toFile();
        CefAppBuilder builder = new CefAppBuilder();
        builder.setInstallDir(installDir);
        if (progress != null) {
            builder.setProgressHandler(progress::accept);
        }
        builder.getCefSettings().windowless_rendering_enabled = false;
        builder.getCefSettings().persist_session_cookies = true;
        builder.addJcefArgs("--autoplay-policy=no-user-gesture-required");
        builder.setAppHandler(new MavenCefAppHandlerAdapter() {
            @Override
            public void stateHasChanged(CefApp.CefAppState state) {
                if (state == CefApp.CefAppState.TERMINATED || state == CefApp.CefAppState.INITIALIZATION_FAILED) {
                    Log.warn("JCEF 状态变化: " + state);
                }
            }
        });
        Log.info("正在初始化 JCEF（安装目录: " + installDir + "）");
        CefApp app = builder.build();
        cefApp = app;
        Log.info("JCEF 初始化完成: " + app.getVersion());
        return app;
    }

    /** 初始化进度对应的可读文案（显示在大屏/游戏模式加载页）。 */
    public static String describe(EnumProgress progress, float value) {
        EnumProgress p = progress == null ? EnumProgress.LOCATING : progress;
        String base;
        switch (p) {
            case DOWNLOADING:
                base = "正在下载 Chromium 组件（仅首次运行需要）";
                break;
            case EXTRACTING:
                base = "正在解压 Chromium 组件";
                break;
            case INSTALL:
                base = "正在安装 Chromium 组件";
                break;
            case INITIALIZING:
                base = "正在启动 Chromium 内核";
                break;
            case INITIALIZED:
                base = "Chromium 内核已就绪";
                break;
            case LOCATING:
            default:
                base = "正在准备 Chromium 组件";
                break;
        }
        if (value >= 0f && value <= 1f) {
            return base + "… " + Math.round(value * 100f) + "%";
        }
        return base + "…";
    }
}
