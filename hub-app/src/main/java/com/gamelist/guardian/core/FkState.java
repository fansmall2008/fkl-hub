package com.gamelist.guardian.core;

import com.gamelist.guardian.i18n.I18n;

import java.util.Locale;

/**
 * FK 主程序状态。
 */
public enum FkState {
    STOPPED,
    STARTING,
    RUNNING,
    STOPPING,
    ERROR;

    public String getLabel() {
        return I18n.t("fkstate." + name().toLowerCase(Locale.ROOT));
    }
}
