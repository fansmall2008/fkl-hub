package com.gamelist.guardian.core;

/**
 * FK 主程序状态。
 */
public enum FkState {
    STOPPED("未运行"),
    STARTING("启动中"),
    RUNNING("运行中"),
    STOPPING("停止中"),
    ERROR("异常");

    private final String label;

    FkState(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
