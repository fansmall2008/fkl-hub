package com.gamelist.guardian.update;

/** 更新检测/下载过程中可预期的失败（网络不可达、API 限流、响应异常等）。 */
public class UpdateException extends Exception {

    public UpdateException(String message) {
        super(message);
    }

    public UpdateException(String message, Throwable cause) {
        super(message, cause);
    }
}
