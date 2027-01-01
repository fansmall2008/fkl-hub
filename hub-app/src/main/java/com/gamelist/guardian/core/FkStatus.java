package com.gamelist.guardian.core;

/**
 * FK 主程序状态快照（不可变），供界面与托盘读取。
 */
public final class FkStatus {

    public final FkState state;
    /** 进程 PID；0 表示无 */
    public final long pid;
    /** 端口；0 表示未知 */
    public final int port;
    /** 启动时间（epoch millis）；0 表示未知 */
    public final long startedAt;
    /** 探活是否正常 */
    public final boolean healthy;
    /** 是否为接管的外部实例（不是本守护启动的子进程） */
    public final boolean adopted;
    /** 描述信息，例如「运行中」「FK 异常退出（退出码 1）」 */
    public final String message;
    /** 最近一次退出码（若有） */
    public final Integer lastExitCode;

    public FkStatus(FkState state, long pid, int port, long startedAt,
                    boolean healthy, boolean adopted, String message, Integer lastExitCode) {
        this.state = state;
        this.pid = pid;
        this.port = port;
        this.startedAt = startedAt;
        this.healthy = healthy;
        this.adopted = adopted;
        this.message = message;
        this.lastExitCode = lastExitCode;
    }

    public static FkStatus stopped(String message) {
        return new FkStatus(FkState.STOPPED, 0, 0, 0, false, false, message, null);
    }

    public boolean hasProcess() {
        return pid > 0;
    }

    @Override
    public String toString() {
        return "FkStatus{state=" + state + ", pid=" + pid + ", port=" + port + ", healthy=" + healthy
                + ", adopted=" + adopted + ", message='" + message + "'}";
    }
}
